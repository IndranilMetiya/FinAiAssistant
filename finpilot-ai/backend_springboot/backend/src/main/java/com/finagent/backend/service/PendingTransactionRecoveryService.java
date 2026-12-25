package com.finagent.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.finagent.backend.client.RuleOnlyAiClient;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.dto.response.PendingTransactionRecoveryResponse;
import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.enums.PendingTransactionStatus;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionTimeSource;
import com.finagent.backend.repository.PendingTransactionRepository;
import com.finagent.backend.repository.TransactionRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class PendingTransactionRecoveryService {

    private static final ZoneId IST =
            ZoneId.of("Asia/Kolkata");

    private static final String GMAIL_SCOPE =
            "https://www.googleapis.com/auth/gmail.readonly";

    private static final Set<String> UNKNOWN_MERCHANTS =
            Set.of(
                    "UNKNOWN MERCHANT",
                    "UNKNOWN",
                    "N/A",
                    "NA"
            );

    private final PendingTransactionRepository pendingTransactionRepository;

    private final TransactionRepository transactionRepository;

    private final GmailService gmailService;

    private final RuleOnlyAiClient ruleOnlyAiClient;

    private final TransactionCandidateMapper transactionCandidateMapper;

    private final PlatformTransactionManager transactionManager;

    private final ObjectMapper objectMapper;


    private final Set<String> runningOwners =
            ConcurrentHashMap.newKeySet();


    // 1. Recover pending transaction details

    public PendingTransactionRecoveryResponse recover(
            OidcUser principal,
            OAuth2AuthorizedClient authorizedClient,
            long afterId,
            int limit) {

        if (afterId < 0 || limit < 1 || limit > 20) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Recovery limit must be between 1 and 20"
            );
        }

        String ownerKey = requireOwner(principal);

        String accessToken =
                requireGmailAccess(principal, authorizedClient);


        if (!runningOwners.add(ownerKey)) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Transaction recovery is already running"
            );
        }

        try {

            return executeRecovery(
                    ownerKey,
                    accessToken,
                    afterId,
                    limit
            );

        } finally {

            runningOwners.remove(ownerKey);
        }
    }


    // 2. Execute a bounded recovery batch

    private PendingTransactionRecoveryResponse executeRecovery(
            String ownerKey,
            String accessToken,
            long afterId,
            int limit) {

        var targets = pendingTransactionRepository
                .findRecoveryTargets(
                        ownerKey,
                        PendingTransactionStatus.REVIEW_REQUIRED,
                        SourceType.GMAIL,
                        Set.of(
                                TransactionTimeSource.UNKNOWN,
                                TransactionTimeSource.DATE_ONLY
                        ),
                        afterId,
                        PageRequest.of(0, limit + 1)
                );

        boolean hasMore = targets.size() > limit;

        int batchSize = Math.min(targets.size(), limit);

        int scanned = 0;
        int updated = 0;
        int unchanged = 0;
        int conflicts = 0;
        int unsupported = 0;
        int failed = 0;

        int timingUpdated = 0;
        int merchantsUpdated = 0;
        int categoriesUpdated = 0;

        long lastProcessedId = afterId;

        boolean stopped = false;
        boolean reconnectRequired = false;


        TransactionTemplate writeTransaction =
                new TransactionTemplate(transactionManager);

        writeTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );


        for (int i = 0; i < batchSize; i++) {

            var target = targets.get(i);

            scanned++;

            lastProcessedId = target.getId();

            String messageId =
                    target.getSourceMessageId();


            // A. Retrieve original Gmail content

            GmailMessageDetailsResponse email;

            try {

                email = gmailService.getMessageDetails(
                        accessToken,
                        messageId
                );

            } catch (RestClientResponseException exception) {

                int httpStatus =
                        exception.getStatusCode().value();

                if (httpStatus == 404) {

                    unsupported++;

                    continue;
                }

                failed++;

                reconnectRequired = httpStatus == 401;

                stopped = true;

                log.warn(
                        "RECOVERY_GMAIL_FAILED: httpStatus={}",
                        httpStatus
                );

                break;

            } catch (RuntimeException exception) {

                failed++;

                stopped = true;

                log.warn(
                        "RECOVERY_GMAIL_FAILED: exception={}",
                        exception.getClass().getSimpleName()
                );

                break;
            }


            // B. Verify Gmail response

            if (email == null
                    || !messageId.equals(email.id())) {

                failed++;

                continue;
            }

            if (email.body() == null
                    || email.body().isBlank()
                    || email.body().length() > 50000
                    || email.sender() == null
                    || email.subject() == null
                    || email.date() == null) {

                unsupported++;

                continue;
            }


            // C. Run local rule-based extraction

            HybridExtractionResponse extraction;

            try {

                extraction =
                        ruleOnlyAiClient.extractRuleCandidate(email);

            } catch (RestClientResponseException exception) {

                if (isKnownUnsupportedResponse(exception)) {

                    unsupported++;

                    continue;
                }

                failed++;

                stopped = true;

                log.warn(
                        "RECOVERY_EXTRACTION_FAILED: httpStatus={}",
                        exception.getStatusCode().value()
                );

                break;

            } catch (RuntimeException exception) {

                failed++;

                stopped = true;

                log.warn(
                        "RECOVERY_EXTRACTION_FAILED: exception={}",
                        exception.getClass().getSimpleName()
                );

                break;
            }


            // D. Verify extraction

            if (!validExtraction(extraction, messageId)) {

                failed++;

                continue;
            }


            // E. Normalize candidate

            TransactionCandidateResponse candidate;

            try {

                candidate = transactionCandidateMapper.normalize(
                        extraction,
                        messageId
                );

            } catch (IllegalArgumentException exception) {

                unsupported++;

                continue;
            }


            // F. Verify recovered time-source information

            if (!validTimeEvidence(candidate, email)) {

                conflicts++;

                continue;
            }


            // G. Lock and update only an unchanged pending record.
            // No Gmail or Python network calls occur inside this transaction.

            try {

                RecoveryChange change =
                        writeTransaction.execute(
                                transactionStatus -> applyRecovery(
                                        ownerKey,
                                        target,
                                        candidate
                                )
                        );

                if (change == null) {

                    failed++;

                    continue;
                }

                if (change.conflict()) {

                    conflicts++;

                    continue;
                }

                if (!change.hasChanges()) {

                    unchanged++;

                    continue;
                }

                updated++;

                if (change.timing()) {
                    timingUpdated++;
                }

                if (change.merchant()) {
                    merchantsUpdated++;
                }

                if (change.category()) {
                    categoriesUpdated++;
                }

            } catch (OptimisticLockingFailureException exception) {

                conflicts++;

            } catch (RuntimeException exception) {

                failed++;

                stopped = true;

                log.warn(
                        "RECOVERY_SAVE_FAILED: exception={}",
                        exception.getClass().getSimpleName()
                );

                break;
            }
        }


        // H. Generate recovery summary

        String status;

        if (reconnectRequired) {

            status = "RECONNECT_REQUIRED";

        } else if (failed > 0) {

            status = "PARTIAL";

        } else {

            status = "COMPLETED";
        }


        Long nextAfterId =
                !stopped && hasMore
                        ? lastProcessedId
                        : null;


        log.info(
                "RECOVERY_COMPLETED: scanned={}, updated={}, "
                        + "unchanged={}, conflicts={}, "
                        + "unsupported={}, failed={}",
                scanned,
                updated,
                unchanged,
                conflicts,
                unsupported,
                failed
        );


        return new PendingTransactionRecoveryResponse(
                status,
                scanned,
                updated,
                unchanged,
                conflicts,
                unsupported,
                failed,
                timingUpdated,
                merchantsUpdated,
                categoriesUpdated,
                nextAfterId
        );
    }


    // 3. Safely update existing pending record

    private RecoveryChange applyRecovery(
            String ownerKey,
            PendingTransactionRepository.RecoveryTarget target,
            TransactionCandidateResponse candidate) {

        PendingTransaction pending =
                pendingTransactionRepository
                        .findByIdAndOwnerKey(
                                target.getId(),
                                ownerKey
                        )
                        .orElse(null);


        // Verify status and optimistic version again after network calls.

        if (pending == null
                || pending.isSynthetic()
                || pending.getStatus()
                != PendingTransactionStatus.REVIEW_REQUIRED
                || pending.getSource() != SourceType.GMAIL
                || !"RULE_BASED".equals(pending.getExtractionMethod())
                || !Objects.equals(pending.getVersion(), 0L)
                || !Objects.equals(
                pending.getVersion(),
                target.getVersion()
        )
                || !Objects.equals(
                pending.getSourceMessageId(),
                candidate.sourceMessageId()
        )) {

            return RecoveryChange.conflicting();
        }


        // Never modify a manually entered timestamp.

        if (pending.getTransactionTimeSource()
                == TransactionTimeSource.USER_ENTERED) {

            return RecoveryChange.conflicting();
        }


        // Protect already confirmed records.

        if (pending.getApprovedTransaction() != null
                || transactionRepository
                .findByOwnerKeyAndSourceAndSourceMessageId(
                        ownerKey,
                        SourceType.GMAIL,
                        pending.getSourceMessageId()
                ).isPresent()) {

            return RecoveryChange.conflicting();
        }


        // Verify core transaction identity.

        if (!sameTransaction(pending, candidate)) {

            return RecoveryChange.conflicting();
        }


        boolean currentMerchantUnknown =
                isUnknownMerchant(pending.getMerchant());

        boolean recoveredMerchantUsable =
                isUsableMerchant(candidate.merchant());


        // A different known merchant may indicate a conflicting extraction.

        if (!currentMerchantUnknown
                && recoveredMerchantUsable
                && !pending.getMerchant().strip().equalsIgnoreCase(
                candidate.merchant().strip()
        )) {

            return RecoveryChange.conflicting();
        }


        boolean timingChanged = false;
        boolean merchantChanged = false;
        boolean categoryChanged = false;


        // A. Recover or clarify the transaction time.

        if (shouldImproveTime(pending, candidate)) {

            pending.setTransactionDate(
                    candidate.transactionDate()
            );

            pending.setTransactionTimeSource(
                    candidate.transactionTimeSource()
            );

            timingChanged = true;
        }


        // B. Recover missing merchant only.

        if (currentMerchantUnknown
                && recoveredMerchantUsable) {

            pending.setMerchant(
                    candidate.merchant().strip()
            );

            merchantChanged = true;
        }


        // C. Recover missing category only when merchant is identified.

        if ("UNCATEGORIZED".equalsIgnoreCase(
                pending.getCategory()
        )
                && recoveredMerchantUsable
                && pending.getMerchant().strip().equalsIgnoreCase(
                candidate.merchant().strip()
        )
                && candidate.category() != null
                && !candidate.category().isBlank()
                && !"UNCATEGORIZED".equalsIgnoreCase(
                candidate.category()
        )) {

            pending.setCategory(candidate.category());

            categoryChanged = true;
        }


        RecoveryChange change =
                new RecoveryChange(
                        false,
                        timingChanged,
                        merchantChanged,
                        categoryChanged
                );


        if (change.hasChanges()) {

            pendingTransactionRepository.saveAndFlush(pending);
        }

        return change;
    }


    // 4. Verify transaction identity

    private boolean sameTransaction(
            PendingTransaction pending,
            TransactionCandidateResponse candidate) {

        return candidate.source() == SourceType.GMAIL

                && pending.getAmount() != null

                && candidate.amount() != null

                && pending.getAmount()
                .compareTo(candidate.amount()) == 0

                && Objects.equals(
                pending.getCurrency(),
                candidate.currency()
        )

                && pending.getTransactionType()
                == candidate.transactionType()

                && pending.getPaymentMethod()
                == candidate.paymentMethod()

                && pending.getTransactionDate() != null

                && candidate.transactionDate() != null

                && istDate(pending.getTransactionDate())
                .equals(istDate(candidate.transactionDate()));
    }


    // 5. Choose only a reliable timing improvement

    private boolean shouldImproveTime(
            PendingTransaction pending,
            TransactionCandidateResponse candidate) {

        TransactionTimeSource current =
                pending.getTransactionTimeSource();

        TransactionTimeSource recovered =
                candidate.transactionTimeSource();


        if (recovered == null
                || recovered == TransactionTimeSource.UNKNOWN
                || recovered == TransactionTimeSource.USER_ENTERED) {

            return false;
        }

        if (current == TransactionTimeSource.BANK_REPORTED
                || current == TransactionTimeSource.USER_ENTERED) {

            return false;
        }


        boolean sameInstant =
                pending.getTransactionDate()
                        .isEqual(candidate.transactionDate());

        boolean midnightPlaceholder =
                pending.getTransactionDate()
                        .atZoneSameInstant(IST)
                        .toLocalTime()
                        .equals(LocalTime.MIDNIGHT);


        if (current == TransactionTimeSource.EMAIL_RECEIVED) {

            return recovered
                    == TransactionTimeSource.BANK_REPORTED;
        }


        // Only replace an unverified time if it is a midnight
        // placeholder, or if the recovered timestamp agrees with it.

        if (current == TransactionTimeSource.UNKNOWN
                || current == TransactionTimeSource.DATE_ONLY) {

            return (midnightPlaceholder || sameInstant)
                    && (current != recovered || !sameInstant);
        }

        return false;
    }


    // 6. Independently verify email-arrival timestamp

    private boolean validTimeEvidence(
            TransactionCandidateResponse candidate,
            GmailMessageDetailsResponse email) {

        if (candidate.transactionDate() == null) {
            return false;
        }

        if (candidate.transactionTimeSource()
                == TransactionTimeSource.EMAIL_RECEIVED) {

            Long receivedAt = email.receivedAtEpochMillis();

            return receivedAt != null
                    && receivedAt > 0
                    && candidate.transactionDate()
                    .toInstant()
                    .equals(
                            Instant.ofEpochMilli(receivedAt)
                    );
        }

        if (candidate.transactionTimeSource()
                == TransactionTimeSource.DATE_ONLY) {

            return candidate.transactionDate()
                    .atZoneSameInstant(IST)
                    .toLocalTime()
                    .equals(LocalTime.MIDNIGHT);
        }

        return candidate.transactionTimeSource()
                != TransactionTimeSource.USER_ENTERED;
    }


    // 7. Verify local extraction response

    private boolean validExtraction(
            HybridExtractionResponse extraction,
            String messageId) {

        return extraction != null

                && "RULE_BASED".equals(extraction.method())

                && "EXTRACTED".equals(extraction.status())

                && "PASSED".equals(extraction.validationStatus())

                && extraction.data() != null

                && Boolean.TRUE.equals(
                extraction.data().isTransaction()
        )

                && messageId.equals(
                extraction.data().sourceMessageId()
        )

                && "GMAIL".equals(
                extraction.data().source()
        );
    }


    // 8. Identify unsupported Python responses

    private boolean isKnownUnsupportedResponse(
            RestClientResponseException exception) {

        if (exception.getStatusCode().value() != 422) {
            return false;
        }

        try {

            var response = objectMapper.readTree(
                    exception.getResponseBodyAsByteArray()
            );

            if (response == null
                    || !response.path("detail").isTextual()) {

                return false;
            }

            String detail = response.path("detail").asText();

            return "Unsupported transaction email".equals(detail)

                    || "Invalid transaction format".equals(detail)

                    || "Transaction validation failed".equals(detail);

        } catch (IOException exceptionParsing) {

            return false;
        }
    }


    // 9. Merchant validation

    private boolean isUnknownMerchant(String merchant) {

        return merchant == null

                || merchant.isBlank()

                || UNKNOWN_MERCHANTS.contains(
                merchant.strip().toUpperCase(Locale.ROOT)
        );
    }


    private boolean isUsableMerchant(String merchant) {

        if (isUnknownMerchant(merchant)) {
            return false;
        }

        String value = merchant.strip();

        return value.length() <= 255

                && !value.contains("@")

                && !value.matches(".*\\*{2,}.*")

                && !value.matches("(?i).*\\bX{3,}\\w*\\b.*")

                && value.codePoints().anyMatch(
                Character::isLetter
        );
    }


    private LocalDate istDate(OffsetDateTime value) {

        return value.atZoneSameInstant(IST).toLocalDate();
    }


    // 10. Identify authenticated account

    private String requireOwner(OidcUser principal) {

        if (principal == null
                || principal.getIdToken() == null
                || principal.getIdToken().getIssuer() == null
                || principal.getSubject() == null
                || principal.getSubject().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Google login required"
            );
        }

        return principal.getIdToken().getIssuer().toString()
                + "|" + principal.getSubject();
    }


    // 11. Require valid Gmail authorization

    private String requireGmailAccess(
            OidcUser principal,
            OAuth2AuthorizedClient authorizedClient) {

        if (authorizedClient == null
                || !"google".equals(
                authorizedClient.getClientRegistration()
                        .getRegistrationId()
        )
                || !Objects.equals(
                principal.getName(),
                authorizedClient.getPrincipalName()
        )
                || authorizedClient.getAccessToken() == null) {

            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Reconnect Google before recovering transactions"
            );
        }

        if (!authorizedClient.getAccessToken()
                .getScopes().contains(GMAIL_SCOPE)) {

            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Gmail read permission is required"
            );
        }

        return authorizedClient.getAccessToken().getTokenValue();
    }


    // 12. Describe individual record changes

    private record RecoveryChange(

            boolean conflict,

            boolean timing,

            boolean merchant,

            boolean category

    ) {

        private static RecoveryChange conflicting() {

            return new RecoveryChange(
                    true,
                    false,
                    false,
                    false
            );
        }

        private boolean hasChanges() {

            return timing || merchant || category;
        }
    }
}