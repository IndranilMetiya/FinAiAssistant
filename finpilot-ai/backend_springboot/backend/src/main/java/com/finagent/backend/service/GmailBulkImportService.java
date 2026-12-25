package com.finagent.backend.service;

import com.finagent.backend.client.RuleOnlyAiClient;
import com.finagent.backend.dto.response.GmailBulkImportResponse;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.GmailMessageListResponse;
import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.dto.response.TransactionCandidateResponse;

import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class GmailBulkImportService {

    private final GmailService gmailService;

    private final RuleOnlyAiClient ruleOnlyAiClient;

    private final TransactionCandidateMapper transactionCandidateMapper;

    private final PendingTransactionService pendingTransactionService;

    private static final String GMAIL_QUERY =
            "from:credit_cards@icici.bank.in " +
                    "subject:\"Transaction alert\" newer_than:90d";


    public GmailBulkImportResponse importTransactions(
            String accessToken,
            String ownerKey,
            int limit,
            String pageToken) {

        GmailMessageListResponse page =
                gmailService.getMessages(
                        accessToken,
                        limit,
                        GMAIL_QUERY,
                        pageToken
                );

        if (page == null) {

            throw new RestClientException(
                    "Empty Gmail response"
            );
        }

        List<GmailMessageListResponse.GmailMessage> messages =
                page.messages() == null
                        ? List.of()
                        : page.messages();

        List<GmailBulkImportResponse.Item> items =
                new ArrayList<>();

        Set<String> seenMessageIds = new HashSet<>();

        int imported = 0;
        int duplicates = 0;
        int unsupported = 0;
        int failed = 0;


        for (var message : messages) {

            String messageId = message.id();

            if (messageId == null || messageId.isBlank()) {

                failed++;

                items.add(new GmailBulkImportResponse.Item(
                        messageId,
                        "FAILED",
                        null,
                        "Invalid message ID"
                ));

                continue;
            }

            try {

                // 1. Check duplicates

                if (!seenMessageIds.add(messageId) ||
                        pendingTransactionService.alreadyExists(
                                ownerKey,
                                messageId
                        )) {

                    duplicates++;

                    items.add(new GmailBulkImportResponse.Item(
                            messageId,
                            "SKIPPED_DUPLICATE",
                            null,
                            "Already imported"
                    ));

                    continue;
                }


                // 2. Fetch email details

                GmailMessageDetailsResponse email =
                        gmailService.getMessageDetails(
                                accessToken,
                                messageId
                        );

                if (email == null ||
                        !messageId.equals(email.id())) {

                    throw new RestClientException(
                            "Invalid Gmail message response"
                    );
                }

                if (email.body() == null ||
                        email.body().isBlank() ||
                        email.body().length() > 50000 ||
                        email.sender() == null ||
                        email.subject() == null ||
                        email.date() == null) {

                    unsupported++;

                    items.add(new GmailBulkImportResponse.Item(
                            messageId,
                            "UNSUPPORTED",
                            null,
                            "Missing or unsupported email content"
                    ));

                    continue;
                }


                // 3. Extract and validate locally

                HybridExtractionResponse extraction =
                        ruleOnlyAiClient.extractRuleCandidate(email);

                if (!"RULE_BASED".equals(extraction.method()) ||
                        !"EXTRACTED".equals(extraction.status()) ||
                        !"PASSED".equals(extraction.validationStatus()) ||
                        extraction.data() == null ||
                        !Boolean.TRUE.equals(
                                extraction.data().isTransaction()
                        ) ||
                        !messageId.equals(
                                extraction.data().sourceMessageId()
                        )) {

                    throw new IllegalArgumentException(
                            "Invalid extraction result"
                    );
                }


                // 4. Normalize the transaction

                TransactionCandidateResponse candidate =
                        transactionCandidateMapper.normalize(
                                extraction,
                                messageId
                        );


                // 5. Save pending transaction independently

                Long pendingId =
                        pendingTransactionService.importRealCandidate(
                                ownerKey,
                                candidate
                        );

                if (pendingId == null) {

                    duplicates++;

                    items.add(new GmailBulkImportResponse.Item(
                            messageId,
                            "SKIPPED_DUPLICATE",
                            null,
                            "Already imported"
                    ));

                    continue;
                }

                imported++;

                items.add(new GmailBulkImportResponse.Item(
                        messageId,
                        "REVIEW_REQUIRED",
                        pendingId,
                        null
                ));

            } catch (
                    HttpClientErrorException.UnprocessableEntity ex
            ) {

                unsupported++;

                items.add(new GmailBulkImportResponse.Item(
                        messageId,
                        "UNSUPPORTED",
                        null,
                        "Unsupported transaction email"
                ));

            } catch (DataIntegrityViolationException ex) {

                // Recheck after the failed insert is rolled back

                if (pendingTransactionService.alreadyExists(
                        ownerKey, messageId)) {

                    duplicates++;

                    items.add(new GmailBulkImportResponse.Item(
                            messageId,
                            "SKIPPED_DUPLICATE",
                            null,
                            "Concurrent duplicate import"
                    ));

                } else {

                    failed++;

                    items.add(new GmailBulkImportResponse.Item(
                            messageId,
                            "FAILED",
                            null,
                            "Database constraint violation"
                    ));
                }

            } catch (IllegalArgumentException ex) {

                unsupported++;

                items.add(new GmailBulkImportResponse.Item(
                        messageId,
                        "UNSUPPORTED",
                        null,
                        "Transaction validation failed"
                ));

            } catch (RestClientException | DataAccessException ex) {

                failed++;

                items.add(new GmailBulkImportResponse.Item(
                        messageId,
                        "FAILED",
                        null,
                        "Transaction processing failed"
                ));
            }
        }

        return new GmailBulkImportResponse(
                messages.size(),
                imported,
                duplicates,
                unsupported,
                failed,
                page.nextPageToken(),
                page.resultSizeEstimate(),
                items
        );
    }
}