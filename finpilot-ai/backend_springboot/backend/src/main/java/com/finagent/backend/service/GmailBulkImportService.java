package com.finagent.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.finagent.backend.client.RuleOnlyAiClient;
import com.finagent.backend.dto.response.GmailBulkImportResponse;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.GmailMessageListResponse;
import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.dto.response.TransactionCandidateResponse;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;


@Service
@RequiredArgsConstructor
@Slf4j
public class GmailBulkImportService {

    private final GmailService gmailService;

    private final RuleOnlyAiClient ruleOnlyAiClient;

    private final TransactionCandidateMapper transactionCandidateMapper;

    private final PendingTransactionService pendingTransactionService;

    private final ObjectMapper objectMapper;
    private final SmartTransactionImportService smartImportService;
    private final InvestmentNoticeService investmentNotices;
    private final InvestmentDetailService investmentDetails;
    private final BankAlertVerificationService bankVerifier;
    private final GmailFailureTracker failures;


    // 1. Processing stages

    private enum ProcessingStage {

        DUPLICATE_CHECK,

        GMAIL_FETCH,

        EMAIL_VALIDATION,

        PYTHON_EXTRACTION,

        NORMALIZATION,

        DATABASE_SAVE
    }


    // 2. Existing bulk import endpoint

    public GmailBulkImportResponse importTransactions(

            String accessToken,

            String ownerKey,

            int limit,

            String pageToken) {

        return importQuery(

                accessToken,

                ownerKey,

                limit,

                pageToken,

                GmailTransactionFilter.initialQuery(), false
        );
    }


    // 3. Import from a fixed timestamp

    public GmailBulkImportResponse importSince(

            String accessToken,

            String ownerKey,

            int limit,

            String pageToken,

            Instant after) {

        return importQuery(

                accessToken,

                ownerKey,

                limit,

                pageToken,

                GmailTransactionFilter.querySince(after), false
        );
    }


    /** One page of a month the user asked for. The incremental checkpoint does not move. */
    public GmailBulkImportResponse importMonth(String accessToken, String ownerKey, YearMonth month, String pageToken) {
        return importQuery(accessToken, ownerKey, 20, pageToken, GmailTransactionFilter.queryMonth(month), false);
    }


    // 4. Import specific Gmail message IDs

    public GmailBulkImportResponse importMessageIds(

            String accessToken,

            String ownerKey,

            List<String> messageIds) {

        return importIds(

                accessToken,

                ownerKey,

                messageIds,

                null,

                null, false
        );
    }


    // Recovery scan does not move the incremental checkpoint and never posts
    // financial records automatically. Existing message IDs remain deduplicated.
    public GmailBulkImportResponse findMissedForReview(String accessToken, String ownerKey,
                                                       int limit, String pageToken, boolean axisOnly) {
        String query = GmailTransactionFilter.initialQuery();
        if (axisOnly) query += " from:alerts@axis.bank.in subject:spent";
        return importQuery(accessToken, ownerKey, limit, pageToken, query, true);
    }

    // 5. Retrieve Gmail candidates

    private GmailBulkImportResponse importQuery(

            String accessToken,

            String ownerKey,

            int limit,

            String pageToken,

            String query, boolean reviewOnly) {


        GmailMessageListResponse page;

        try {

            page = gmailService.getMessages(

                    accessToken,

                    limit,

                    query,

                    pageToken
            );


        } catch (RestClientResponseException ex) {

            log.warn(

                    "GMAIL_LIST_FAILED: httpStatus={}, exception={}",

                    ex.getStatusCode().value(),

                    ex.getClass().getSimpleName()
            );

            throw ex;


        } catch (RestClientException ex) {

            log.warn(

                    "GMAIL_LIST_FAILED: exception={}, cause={}",

                    ex.getClass().getSimpleName(),

                    rootCauseType(ex)
            );

            throw ex;
        }


        if (page == null) {

            throw new RestClientException(
                    "Empty Gmail response"
            );
        }


        List<GmailMessageListResponse.GmailMessage> messages =

                page.messages() == null

                        ? List.of()

                        : page.messages();


        List<String> messageIds = messages.stream()

                .map(message ->
                        message == null
                                ? null
                                : message.id()
                )

                .toList();


        return importIds(

                accessToken,

                ownerKey,

                messageIds,

                page.nextPageToken(),

                page.resultSizeEstimate(), reviewOnly
        );
    }


    // 6. Process each message independently

    private GmailBulkImportResponse importIds(

            String accessToken,

            String ownerKey,

            List<String> messageIds,

            String nextPageToken,

            Long resultSizeEstimate, boolean reviewOnly) {


        List<GmailBulkImportResponse.Item> items =

                new ArrayList<>();


        Set<String> seenMessageIds = new HashSet<>();

        int imported = 0;
        int autoApproved = 0;

        int duplicates = 0;

        int unsupported = 0;

        int failed = 0;


        for (String messageId : messageIds) {


            GmailBulkImportResponse.Item item = processMessage(

                    accessToken,

                    ownerKey,

                    messageId,

                    seenMessageIds, reviewOnly
            );


            // One email that can never be processed must not block every later one.
            // An explicit recovery scan still reports the real failure.
            if (!reviewOnly && "FAILED".equals(item.status())
                    && failures.shouldSkip(ownerKey, messageId, item.reason())) {
                log.warn("GMAIL_MESSAGE_SKIPPED: reason={}", item.reason());
                item = unsupported(messageId, "Skipped after repeated failures");
            }

            items.add(item);


            switch (item.status()) {

                case "REVIEW_REQUIRED" -> imported++;
                case "AUTO_APPROVED" -> autoApproved++;
                // Notices are separately tracked; they are not ledger candidates.
                case "INVESTMENT_NOTICE" -> unsupported++;

                case "SKIPPED_DUPLICATE" -> duplicates++;

                case "UNSUPPORTED" -> unsupported++;

                default -> failed++;
            }
        }


        log.info(

                "GMAIL_IMPORT_PAGE: scanned={}, imported={}, "
                        + "duplicates={}, unsupported={}, failed={}, autoApproved={}",

                messageIds.size(),

                imported,

                duplicates,

                unsupported,

                failed,
                autoApproved
        );


        return new GmailBulkImportResponse(

                messageIds.size(),

                imported,

                duplicates,

                unsupported,

                failed,

                nextPageToken,

                resultSizeEstimate,

                items,
                autoApproved
        );
    }


    // 7. Individual message processing

    private GmailBulkImportResponse.Item processMessage(

            String accessToken,

            String ownerKey,

            String messageId,

            Set<String> seenMessageIds, boolean reviewOnly) {


        if (messageId == null || messageId.isBlank()) {

            return failed(
                    messageId,
                    "Invalid message ID"
            );
        }


        ProcessingStage stage =

                ProcessingStage.DUPLICATE_CHECK;


        try {


            // A. Duplicate prevention

            if (

                    !seenMessageIds.add(messageId)
                            || investmentNotices.alreadyCaptured(ownerKey, messageId)

                            || pendingTransactionService.alreadyExists(

                            ownerKey,

                            messageId
                    )
            ) {

                return duplicate(messageId);
            }


            // B. Retrieve Gmail details

            stage = ProcessingStage.GMAIL_FETCH;


            GmailMessageDetailsResponse email =

                    gmailService.getMessageDetails(

                            accessToken,

                            messageId
                    );


            if (

                    email == null

                            || !messageId.equals(email.id())
            ) {

                log.warn(
                        "GMAIL_FETCH_FAILED: invalid response"
                );

                return failed(
                        messageId,
                        "Invalid Gmail response"
                );
            }


            // Fund notices are isolated from cash-flow before parsing.
            var notice = investmentNotices.classify(email);
            if (notice != null) {
                stage = ProcessingStage.DATABASE_SAVE;
                if (!investmentNotices.capture(ownerKey, email, notice)) {
                    return duplicate(messageId);
                }
                try {
                    var detail = investmentDetails.analyzeCapturedNotice(ownerKey, accessToken, messageId);
                    log.info("INVESTMENT_DETAIL: status={}", detail.status());
                } catch (RuntimeException ex) {
                    log.info("INVESTMENT_DETAIL_DEFERRED: type={}", ex.getClass().getSimpleName());
                }
                return new GmailBulkImportResponse.Item(
                        messageId, "INVESTMENT_NOTICE", null, "Fund notice captured separately");
            }

            // C. Validate email

            stage = ProcessingStage.EMAIL_VALIDATION;


            if (

                    email.body() == null

                            || email.body().isBlank()

                            || email.body().length() > 50000

                            || email.date() == null

                            || email.date().isBlank()
            ) {

                return unsupported(

                        messageId,

                        "Missing or unsupported email content"
                );
            }


            if (

                    !GmailTransactionFilter.isCandidate(

                            email.sender(),

                            email.subject()
                    )
            ) {

                return unsupported(

                        messageId,

                        "Not a financial email candidate"
                );
            }


            // D. Call Python rule-based extraction

            stage = ProcessingStage.PYTHON_EXTRACTION;


            HybridExtractionResponse extraction =

                    ruleOnlyAiClient.extractRuleCandidate(
                            email
                    );


            if (

                    extraction == null

                            || !"RULE_BASED".equals(extraction.method())

                            || !"EXTRACTED".equals(extraction.status())

                            || !"PASSED".equals(extraction.validationStatus())

                            || extraction.data() == null

                            || !Boolean.TRUE.equals(
                            extraction.data().isTransaction()
                    )

                            || !messageId.equals(
                            extraction.data().sourceMessageId()
                    )
            ) {

                log.warn(
                        "PYTHON_EXTRACTION_FAILED: invalid response"
                );

                return failed(

                        messageId,

                        "Invalid extraction response"
                );
            }


            // E. Normalize transaction

            stage = ProcessingStage.NORMALIZATION;


            TransactionCandidateResponse candidate =

                    transactionCandidateMapper.normalize(

                            extraction,

                            messageId
                    );


            // F. Independently verify the bank alert, if eligible for the pilot.
            var verification = reviewOnly
                    ? BankAlertVerificationService.Verification.unverified("HISTORICAL_RESCAN")
                    : bankVerifier.verify(accessToken, ownerKey, email,
                    candidate, extraction.amountEvidenceStatus());

            // G. Atomically persist the pending row, evidence and optional ledger posting.
            stage = ProcessingStage.DATABASE_SAVE;
            var importedResult = smartImportService.importCandidate(ownerKey, candidate,
                    extraction.amountEvidenceStatus(), verification,
                    !reviewOnly && BankSenders.isBank(email.sender()));

            if (importedResult == null || importedResult.linked()) {
                return duplicate(messageId);
            }

            return new GmailBulkImportResponse.Item(messageId,
                    importedResult.autoApproved() ? "AUTO_APPROVED" : "REVIEW_REQUIRED",
                    importedResult.pendingId(), null);

        } catch (RestClientResponseException ex) {


            int httpStatus = ex.getStatusCode().value();


            // Gmail message deleted or unavailable

            if (

                    stage == ProcessingStage.GMAIL_FETCH

                            && httpStatus == 404
            ) {

                return unsupported(

                        messageId,

                        "Email no longer available"
                );
            }


            // Genuine unsupported Python extraction

            if (

                    stage == ProcessingStage.PYTHON_EXTRACTION

                            && httpStatus == 422

                            && isKnownUnsupportedResponse(ex)
            ) {

                return unsupported(

                        messageId,

                        "Unsupported transaction format"
                );
            }


            // Unexpected HTTP error

            log.warn(

                    "TRANSACTION_HTTP_FAILED: stage={}, "
                            + "httpStatus={}, exception={}",

                    stage,

                    httpStatus,

                    ex.getClass().getSimpleName()
            );


            return failed(

                    messageId,

                    stage.name() + "_HTTP_" + httpStatus
            );


        } catch (DataIntegrityViolationException ex) {


            // Concurrent duplicate insertion

            if (stage == ProcessingStage.DATABASE_SAVE) {

                try {

                    if (
                            pendingTransactionService.alreadyExists(

                                    ownerKey,

                                    messageId
                            )
                    ) {

                        return duplicate(messageId);
                    }


                } catch (RuntimeException recheckException) {

                    log.warn(

                            "DUPLICATE_RECHECK_FAILED: exception={}",

                            recheckException.getClass().getSimpleName()
                    );
                }
            }


            log.warn(

                    "TRANSACTION_DATABASE_FAILED: stage={}, "
                            + "sqlState={}, exception={}",

                    stage,

                    sqlState(ex),

                    ex.getClass().getSimpleName()
            );


            return failed(

                    messageId,

                    "Database constraint violation"
            );


        } catch (DataAccessException ex) {


            log.warn(

                    "TRANSACTION_DATABASE_FAILED: stage={}, "
                            + "sqlState={}, exception={}, cause={}",

                    stage,

                    sqlState(ex),

                    ex.getClass().getSimpleName(),

                    rootCauseType(ex)
            );


            return failed(

                    messageId,

                    stage.name() + "_DATABASE_ERROR"
            );


        } catch (IllegalArgumentException ex) {


            if (stage == ProcessingStage.NORMALIZATION) {

                log.debug(

                        "TRANSACTION_VALIDATION_REJECTED: stage={}",

                        stage
                );


                return unsupported(

                        messageId,

                        "Transaction normalization rejected"
                );
            }


            log.warn(

                    "TRANSACTION_ARGUMENT_FAILED: stage={}, exception={}",

                    stage,

                    ex.getClass().getSimpleName()
            );


            return failed(

                    messageId,

                    stage.name() + "_INVALID_ARGUMENT"
            );


        } catch (RestClientException ex) {


            log.warn(

                    "TRANSACTION_NETWORK_FAILED: stage={}, "
                            + "exception={}, cause={}",

                    stage,

                    ex.getClass().getSimpleName(),

                    rootCauseType(ex)
            );


            return failed(

                    messageId,

                    stage.name() + "_NETWORK_ERROR"
            );


        } catch (RuntimeException ex) {


            log.warn(

                    "TRANSACTION_UNEXPECTED_FAILED: stage={}, "
                            + "exception={}, cause={}",

                    stage,

                    ex.getClass().getSimpleName(),

                    rootCauseType(ex)
            );


            return failed(

                    messageId,

                    stage.name() + "_UNEXPECTED_ERROR"
            );
        }
    }


    // 8. Distinguish unsupported emails from
    // FastAPI request validation errors

    private boolean isKnownUnsupportedResponse(

            RestClientResponseException exception) {


        try {

            JsonNode response = objectMapper.readTree(

                    exception.getResponseBodyAsByteArray()
            );


            if (response == null) {

                return false;
            }


            JsonNode detail = response.path("detail");


            if (!detail.isTextual()) {

                return false;
            }


            String message = detail.asText();


            return

                    "Unsupported transaction email".equals(message)

                            || "Invalid transaction format".equals(message)

                            || "Transaction validation failed".equals(message);


        } catch (IOException ex) {

            return false;
        }
    }


    // 9. Safe error diagnostics

    private String rootCauseType(Throwable exception) {

        Throwable root = exception;

        for (int i = 0; i < 10; i++) {

            if (

                    root.getCause() == null

                            || root.getCause() == root
            ) {

                break;
            }

            root = root.getCause();
        }


        return root.getClass().getSimpleName();
    }


    private String sqlState(Throwable exception) {

        Throwable current = exception;

        for (

                int i = 0;

                current != null && i < 10;

                i++
        ) {

            if (current instanceof SQLException sqlException) {

                return sqlException.getSQLState();
            }


            current = current.getCause();
        }


        return "UNKNOWN";
    }


    // 10. Response helpers

    private GmailBulkImportResponse.Item duplicate(

            String messageId) {

        return new GmailBulkImportResponse.Item(

                messageId,

                "SKIPPED_DUPLICATE",

                null,

                "Already imported"
        );
    }


    private GmailBulkImportResponse.Item unsupported(

            String messageId,

            String reason) {

        return new GmailBulkImportResponse.Item(

                messageId,

                "UNSUPPORTED",

                null,

                reason
        );
    }


    private GmailBulkImportResponse.Item failed(

            String messageId,

            String reason) {

        return new GmailBulkImportResponse.Item(

                messageId,

                "FAILED",

                null,

                reason
        );
    }
}
