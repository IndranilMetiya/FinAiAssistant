package com.finagent.backend.service;

import com.finagent.backend.client.AiServiceClient;
import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.dto.response.PendingTransactionResponse;
import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.enums.PendingTransactionStatus;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.repository.PendingTransactionRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import com.finagent.backend.repository.TransactionRepository;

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


        // Check before calling Gemini again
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


        // Call FastAPI and normalize the response
        HybridExtractionResponse extraction =
                aiServiceClient.extractHybridTestTransaction();

        TransactionCandidateResponse candidate =
                transactionCandidateMapper.normalize(
                        extraction,
                        sourceMessageId
                );


        // Create pending transaction
        PendingTransaction pending = new PendingTransaction();

        pending.setOwnerKey(ownerKey);
        pending.setSourceMessageId(candidate.sourceMessageId());
        pending.setAmount(candidate.amount());
        pending.setCurrency(candidate.currency());
        pending.setMerchant(candidate.merchant());
        pending.setTransactionDate(candidate.transactionDate());
        pending.setTransactionType(candidate.transactionType());
        pending.setPaymentMethod(candidate.paymentMethod());
        pending.setSource(candidate.source());
        pending.setCategory(candidate.category());
        pending.setExtractionMethod(candidate.extractionMethod());

        pending.setStatus(
                PendingTransactionStatus.REVIEW_REQUIRED
        );

        pending.setSynthetic(true);


        try {

            PendingTransaction saved =
                    pendingTransactionRepository.saveAndFlush(pending);

            return mapToResponse(saved);

        } catch (DataIntegrityViolationException exception) {

            // Handle concurrent duplicate requests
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


    // 3. Get pending transactions of logged-in user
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
                transaction.getCreatedAt()
        );
    }

    public boolean alreadyExists(
            String ownerKey,
            String sourceMessageId) {

        return transactionRepository
                .findByOwnerKeyAndSourceAndSourceMessageId(
                        ownerKey,
                        SourceType.GMAIL,
                        sourceMessageId
                ).isPresent()

                || pendingTransactionRepository
                .findByOwnerKeyAndSourceAndSourceMessageId(
                        ownerKey,
                        SourceType.GMAIL,
                        sourceMessageId
                ).isPresent();
    }


    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long importRealCandidate(
            String ownerKey,
            TransactionCandidateResponse candidate) {

        if (ownerKey == null ||
                ownerKey.isBlank() ||
                candidate == null ||
                candidate.sourceMessageId() == null ||
                candidate.sourceMessageId().isBlank() ||
                candidate.source() != SourceType.GMAIL ||
                !"RULE_BASED".equals(candidate.extractionMethod()) ||
                !"REVIEW_REQUIRED".equals(candidate.status())) {

            throw new IllegalArgumentException(
                    "Invalid real transaction candidate"
            );
        }

        if (alreadyExists(
                ownerKey,
                candidate.sourceMessageId())) {

            return null;
        }

        PendingTransaction pending = new PendingTransaction();

        pending.setOwnerKey(ownerKey);
        pending.setSourceMessageId(candidate.sourceMessageId());
        pending.setAmount(candidate.amount());
        pending.setCurrency(candidate.currency());
        pending.setMerchant(candidate.merchant());
        pending.setTransactionDate(candidate.transactionDate());
        pending.setTransactionType(candidate.transactionType());
        pending.setPaymentMethod(candidate.paymentMethod());
        pending.setSource(candidate.source());
        pending.setCategory(candidate.category());
        pending.setExtractionMethod(candidate.extractionMethod());

        pending.setStatus(
                PendingTransactionStatus.REVIEW_REQUIRED
        );

        pending.setSynthetic(false);

        PendingTransaction saved =
                pendingTransactionRepository.saveAndFlush(pending);

        return saved.getId();
    }
}