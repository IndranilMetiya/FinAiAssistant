package com.finagent.backend.service;

import com.finagent.backend.client.AiServiceClient;
import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.dto.response.PendingTransactionResponse;
import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.enums.PendingTransactionStatus;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.repository.PendingTransactionRepository;
import com.finagent.backend.repository.TransactionRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class PendingTransactionService {

    private final PendingTransactionRepository pendingTransactionRepository;

    private final AiServiceClient aiServiceClient;

    private final TransactionCandidateMapper transactionCandidateMapper;

    private final TransactionRepository transactionRepository;

    private final ReconciliationService reconciliation;


    // 1. Retrieve authenticated user

    private String getCurrentOwnerKey() {

        Authentication authentication =
                SecurityContextHolder.getContext()
                        .getAuthentication();

        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal()
                instanceof OidcUser user)) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Google login is required"
            );
        }

        var issuer = user.getIdToken().getIssuer();

        String subject = user.getSubject();

        if (issuer == null
                || subject == null
                || subject.isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid user identity"
            );
        }

        return issuer.toString() + "|" + subject;
    }


    // 2. Store synthetic transaction for review

    public PendingTransactionResponse createSyntheticPendingTransaction() {

        String ownerKey = getCurrentOwnerKey();

        String sourceMessageId =
                AiServiceClient.SYNTHETIC_MESSAGE_ID;

        Optional<PendingTransaction> existing =
                pendingTransactionRepository
                        .findByOwnerKeyAndSourceAndSourceMessageId(
                                ownerKey,
                                SourceType.GMAIL,
                                sourceMessageId
                        );

        if (existing.isPresent()) {
            return mapToResponse(existing.get());
        }


        HybridExtractionResponse extraction =
                aiServiceClient.extractHybridTestTransaction();

        TransactionCandidateResponse candidate =
                transactionCandidateMapper.normalize(
                        extraction,
                        sourceMessageId
                );


        PendingTransaction pending =
                buildPendingTransaction(
                        ownerKey,
                        candidate,
                        true
                );

        try {

            PendingTransaction saved =
                    pendingTransactionRepository
                            .saveAndFlush(pending);

            return mapToResponse(saved);

        } catch (DataIntegrityViolationException exception) {

            return pendingTransactionRepository
                    .findByOwnerKeyAndSourceAndSourceMessageId(
                            ownerKey,
                            SourceType.GMAIL,
                            sourceMessageId
                    )
                    .map(this::mapToResponse)
                    .orElseThrow(() -> exception);
        }
    }


    // 3. Get pending transactions of authenticated user

    public List<PendingTransactionResponse> getPendingTransactions() {

        String ownerKey = getCurrentOwnerKey();

        return pendingTransactionRepository
                .findAllByOwnerKeyAndStatusOrderByCreatedAtDesc(
                        ownerKey,
                        PendingTransactionStatus.REVIEW_REQUIRED
                )
                .stream()
                .map(this::mapToResponse)
                .toList();
    }


    // 4. Convert entity to response DTO

    private PendingTransactionResponse mapToResponse(
            PendingTransaction transaction) {

        return new PendingTransactionResponse(
                transaction.getId(),
                transaction.getVersion(),
                transaction.getSourceMessageId(),
                transaction.getAmount(),
                transaction.getCurrency(),
                transaction.getMerchant(),
                transaction.getTransactionDate(),
                transaction.getTransactionType(),
                transaction.getPaymentMethod(),
                transaction.getSource(),
                transaction.getCategory(),
                transaction.getExtractionMethod(),
                transaction.getStatus(),
                transaction.isSynthetic(),
                transaction.getCreatedAt(),
                transaction.getTransactionTimeSource(),
                transaction.getUpiId(),
                transaction.getReferenceNumber(),
                transaction.getAccountLast4()
        );
    }


    // 5. Check duplicate transactions

    public boolean alreadyExists(
            String ownerKey,
            String sourceMessageId) {

        return alreadyExists(ownerKey, SourceType.GMAIL, sourceMessageId);
    }

    public boolean alreadyExists(
            String ownerKey,
            SourceType source,
            String sourceMessageId) {

        return transactionRepository
                .findByOwnerKeyAndSourceAndSourceMessageId(ownerKey, source, sourceMessageId)
                .isPresent()
                || pendingTransactionRepository
                .findByOwnerKeyAndSourceAndSourceMessageId(ownerKey, source, sourceMessageId)
                .isPresent()
                // Alerts linked to a payment first seen in another message.
                || reconciliation.eventKnown(ownerKey, source, sourceMessageId);
    }


    // 6. Import real Gmail transaction candidate

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long importRealCandidate(
            String ownerKey,
            TransactionCandidateResponse candidate) {

        if (ownerKey == null
                || ownerKey.isBlank()
                || candidate == null
                || candidate.sourceMessageId() == null
                || candidate.sourceMessageId().isBlank()
                || candidate.source() != SourceType.GMAIL
                || !"RULE_BASED".equals(candidate.extractionMethod())
                || !"REVIEW_REQUIRED".equals(candidate.status())) {

            throw new IllegalArgumentException(
                    "Invalid real transaction candidate"
            );
        }

        if (alreadyExists(
                ownerKey,
                candidate.sourceMessageId())) {

            return null;
        }


        PendingTransaction pending =
                buildPendingTransaction(
                        ownerKey,
                        candidate,
                        false
                );

        PendingTransaction saved =
                pendingTransactionRepository
                        .saveAndFlush(pending);

        return saved.getId();
    }


    // 7. Build pending transaction from normalized candidate

    private PendingTransaction buildPendingTransaction(
            String ownerKey,
            TransactionCandidateResponse candidate,
            boolean synthetic) {

        PendingTransaction pending = new PendingTransaction();

        pending.setOwnerKey(ownerKey);

        pending.setSourceMessageId(
                candidate.sourceMessageId()
        );

        pending.setAmount(candidate.amount());

        pending.setCurrency(candidate.currency());

        pending.setMerchant(candidate.merchant());

        pending.setTransactionDate(
                candidate.transactionDate()
        );

        pending.setTransactionTimeSource(
                candidate.transactionTimeSource()
        );

        pending.setTransactionType(
                candidate.transactionType()
        );

        pending.setPaymentMethod(
                candidate.paymentMethod()
        );

        pending.setSource(candidate.source());

        pending.setCategory(candidate.category());

        pending.setExtractionMethod(
                candidate.extractionMethod()
        );

        pending.setStatus(
                PendingTransactionStatus.REVIEW_REQUIRED
        );

        pending.setSynthetic(synthetic);

        return pending;
    }
}