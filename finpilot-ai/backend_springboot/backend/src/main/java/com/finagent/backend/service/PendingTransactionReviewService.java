package com.finagent.backend.service;

import com.finagent.backend.dto.request.PendingTransactionEditRequest;
import com.finagent.backend.dto.response.PendingTransactionResponse;
import com.finagent.backend.dto.response.TransactionApprovalResponse;
import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.Transaction;
import com.finagent.backend.entity.enums.*;
import com.finagent.backend.repository.PendingTransactionRepository;
import com.finagent.backend.repository.TransactionRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class PendingTransactionReviewService {

    private final PendingTransactionRepository pendingTransactionRepository;

    private final TransactionRepository transactionRepository;

    private final MerchantLearningService merchantLearningService;

    private final ReconciliationService reconciliation;


    // 1. Create synthetic review test data

    public PendingTransactionResponse createReviewFixture(
            String scenario,
            OidcUser user) {

        String ownerKey = getOwnerKey(user);

        String sourceMessageId = switch (scenario) {

            case "edit" -> "review-edit-001";

            case "reject" -> "review-reject-001";

            default -> throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unsupported review test scenario"
            );
        };

        var existing = pendingTransactionRepository
                .findByOwnerKeyAndSourceAndSourceMessageId(
                        ownerKey,
                        SourceType.GMAIL,
                        sourceMessageId
                );

        if (existing.isPresent()) {
            return mapPendingResponse(existing.get());
        }

        boolean editTest = "edit".equals(scenario);

        PendingTransaction pending = new PendingTransaction();

        pending.setOwnerKey(ownerKey);

        pending.setSourceMessageId(sourceMessageId);

        pending.setAmount(
                new BigDecimal(editTest ? "500.00" : "300.00")
        );

        pending.setMerchant(
                editTest ? "ZOMATO" : "TEST MERCHANT"
        );

        pending.setCurrency("INR");

        pending.setCategory(
                editTest ? "FOOD_AND_DINING" : "UNCATEGORIZED"
        );

        pending.setTransactionDate(
                OffsetDateTime.parse(
                        "2026-12-21T09:00:00+05:30"
                )
        );

        pending.setTransactionTimeSource(
                TransactionTimeSource.UNKNOWN
        );

        pending.setTransactionType(TransactionType.DEBIT);

        pending.setPaymentMethod(PaymentMethod.UPI);

        pending.setSource(SourceType.GMAIL);

        pending.setExtractionMethod("SYNTHETIC_FIXTURE");

        pending.setStatus(
                PendingTransactionStatus.REVIEW_REQUIRED
        );

        pending.setSynthetic(true);

        try {

            return mapPendingResponse(
                    pendingTransactionRepository
                            .saveAndFlush(pending)
            );

        } catch (DataIntegrityViolationException exception) {

            return pendingTransactionRepository
                    .findByOwnerKeyAndSourceAndSourceMessageId(
                            ownerKey,
                            SourceType.GMAIL,
                            sourceMessageId
                    )
                    .map(this::mapPendingResponse)
                    .orElseThrow(() -> exception);
        }
    }


    // 2. Edit pending transaction

    @Transactional
    public PendingTransactionResponse editTransaction(
            Long pendingId,
            PendingTransactionEditRequest request,
            OidcUser user) {

        // Match the account-first lock order used by Gmail imports and historical repairs.
        merchantLearningService.lockOwner(getOwnerKey(user));

        PendingTransaction pending =
                loadOwnedTransaction(pendingId, user);

        verifyReviewStatus(
                pending,
                request.version()
        );


        String previousCategory = pending.getCategory();

        pending.setAmount(
                request.amount().setScale(
                        2,
                        RoundingMode.UNNECESSARY
                )
        );

        pending.setMerchant(
                request.merchant().strip()
        );

        pending.setCategory(
                request.category().strip()
        );


        // Change time source only when the actual timestamp changes.

        OffsetDateTime existingDate =
                pending.getTransactionDate();

        OffsetDateTime requestedDate =
                request.transactionDate();

        if (existingDate == null
                || !existingDate.isEqual(requestedDate)) {

            pending.setTransactionDate(requestedDate);

            pending.setTransactionTimeSource(
                    TransactionTimeSource.USER_ENTERED
            );
        }


        pending.setTransactionType(
                request.transactionType()
        );

        pending.setPaymentMethod(
                request.paymentMethod()
        );

        pending.setCategoryConfirmed(!"UNCATEGORIZED".equalsIgnoreCase(pending.getCategory()));

        PendingTransaction saved =
                saveReviewedPending(pending);

        // Saving a changed expense category is an explicit user preference.
        // The transaction itself still needs approval.
        if (!Objects.equals(previousCategory, saved.getCategory())) {
            merchantLearningService.learnEdited(saved);
        } else {
            // Saving without changing the category still confirms it for this payee.
            merchantLearningService.learnApproved(saved);
        }

        return mapPendingResponse(saved);
    }


    // 3. Approve pending transaction

    @Transactional
    public TransactionApprovalResponse approveTransaction(
            Long pendingId,
            Long version,
            OidcUser user) {

        // Match the account-first lock order used by Gmail imports and historical repairs.
        merchantLearningService.lockOwner(getOwnerKey(user));

        PendingTransaction pending =
                loadOwnedTransaction(pendingId, user);


        // Handle repeated approval

        if (pending.getStatus()
                == PendingTransactionStatus.APPROVED) {

            return mapApprovalResponse(pending);
        }

        verifyReviewStatus(pending, version);


        // Also protects bulk approval from counting one payment twice.
        if (reconciliation.hasOpenDuplicate(pending.getId())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This may be a payment you already have. Choose Same payment or Different payment first."
            );
        }

        if (!"INR".equals(pending.getCurrency())) {

            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "Unsupported currency"
            );
        }


        boolean alreadyImported =
                transactionRepository
                        .findByOwnerKeyAndSourceAndSourceMessageId(
                                pending.getOwnerKey(),
                                pending.getSource(),
                                pending.getSourceMessageId()
                        )
                        .isPresent();

        if (alreadyImported) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Transaction already exists in the final ledger"
            );
        }


        // Create confirmed transaction

        Transaction transaction = new Transaction();

        transaction.setOwnerKey(
                pending.getOwnerKey()
        );

        transaction.setSourceMessageId(
                pending.getSourceMessageId()
        );

        transaction.setAmount(
                pending.getAmount()
        );

        transaction.setMerchant(
                pending.getMerchant()
        );

        transaction.setCategory(
                pending.getCategory()
        );

        transaction.setPaymentMethod(
                pending.getPaymentMethod()
        );

        transaction.setTransactionType(
                pending.getTransactionType()
        );

        transaction.setSource(
                pending.getSource()
        );


        // Preserve the existing IST storage convention.

        transaction.setTransactionDate(
                pending.getTransactionDate()
                        .atZoneSameInstant(
                                ZoneId.of("Asia/Kolkata")
                        )
                        .toLocalDateTime()
        );


        // Preserve the transaction time source.

        transaction.setTransactionTimeSource(
                pending.getTransactionTimeSource()
        );


        transaction.setDescription(
                pending.isSynthetic()
                        ? "Synthetic reviewed import"
                        : "Reviewed import"
        );

        transaction.setSynthetic(
                pending.isSynthetic()
        );


        transaction.setUpiId(pending.getUpiId());
        transaction.setReferenceNumber(pending.getReferenceNumber());
        transaction.setAccountLast4(pending.getAccountLast4());

        Transaction savedTransaction =
                transactionRepository.saveAndFlush(transaction);


        pending.setStatus(
                PendingTransactionStatus.APPROVED
        );

        pending.setApprovedTransaction(savedTransaction);

        pending.setReviewedAt(Instant.now());


        PendingTransaction savedPending =
                saveReviewedPending(pending);

        // Approval can seed a missing preference, but cannot erase or replace an existing one.
        merchantLearningService.learnApproved(savedPending);

        return mapApprovalResponse(savedPending);
    }


    // 4. Reject pending transaction

    @Transactional
    public PendingTransactionResponse rejectTransaction(
            Long pendingId,
            Long version,
            OidcUser user) {

        // Match the account-first lock order used by Gmail imports and historical repairs.
        merchantLearningService.lockOwner(getOwnerKey(user));

        PendingTransaction pending =
                loadOwnedTransaction(pendingId, user);


        // Handle repeated rejection

        if (pending.getStatus()
                == PendingTransactionStatus.REJECTED) {

            return mapPendingResponse(pending);
        }

        verifyReviewStatus(pending, version);

        pending.setStatus(
                PendingTransactionStatus.REJECTED
        );

        pending.setReviewedAt(Instant.now());

        PendingTransaction saved =
                saveReviewedPending(pending);

        return mapPendingResponse(saved);
    }


    // 5. Retrieve transaction belonging to authenticated user

    private PendingTransaction loadOwnedTransaction(
            Long pendingId,
            OidcUser user) {

        return pendingTransactionRepository
                .findByIdAndOwnerKey(
                        pendingId,
                        getOwnerKey(user)
                )
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "Pending transaction not found"
                        )
                );
    }


    // 6. Save pending transaction with optimistic locking

    private PendingTransaction saveReviewedPending(
            PendingTransaction pending) {

        try {

            return pendingTransactionRepository
                    .saveAndFlush(pending);

        } catch (OptimisticLockingFailureException exception) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Transaction has changed. Refresh before continuing.",
                    exception
            );
        }
    }


    // 7. Validate review status and version

    private void verifyReviewStatus(
            PendingTransaction pending,
            Long version) {

        if (pending.getStatus()
                != PendingTransactionStatus.REVIEW_REQUIRED) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Transaction has already been reviewed"
            );
        }

        if (!Objects.equals(pending.getVersion(), version)) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Transaction has changed. Refresh before continuing."
            );
        }
    }


    // 8. Retrieve authenticated user's identity

    private String getOwnerKey(OidcUser user) {

        if (user == null
                || user.getIdToken() == null
                || user.getIdToken().getIssuer() == null
                || user.getSubject() == null
                || user.getSubject().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Google login is required"
            );
        }

        return user.getIdToken().getIssuer().toString()
                + "|" + user.getSubject();
    }


    // 9. Map pending transaction response

    private PendingTransactionResponse mapPendingResponse(
            PendingTransaction pending) {

        return new PendingTransactionResponse(
                pending.getId(),
                pending.getVersion(),
                pending.getSourceMessageId(),
                pending.getAmount(),
                pending.getCurrency(),
                pending.getMerchant(),
                pending.getTransactionDate(),
                pending.getTransactionType(),
                pending.getPaymentMethod(),
                pending.getSource(),
                pending.getCategory(),
                pending.getExtractionMethod(),
                pending.getStatus(),
                pending.isSynthetic(),
                pending.getCreatedAt(),
                pending.getTransactionTimeSource(),
                pending.getUpiId(),
                pending.getReferenceNumber(),
                pending.getAccountLast4()
        );
    }


    // 10. Map approval response

    private TransactionApprovalResponse mapApprovalResponse(
            PendingTransaction pending) {

        Long approvedId =
                pending.getApprovedTransaction() == null
                        ? null
                        : pending.getApprovedTransaction().getId();

        return new TransactionApprovalResponse(
                pending.getId(),
                approvedId,
                pending.getVersion(),
                pending.getStatus(),
                pending.getReviewedAt(),
                pending.isSynthetic()
        );
    }
}
