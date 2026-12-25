package com.finagent.backend.service.impl;

import com.finagent.backend.dto.request.TransactionRequest;
import com.finagent.backend.dto.response.TransactionResponse;
import com.finagent.backend.entity.Transaction;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.exception.ResourceNotFoundException;
import com.finagent.backend.repository.TransactionRepository;
import com.finagent.backend.service.TransactionService;

import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class TransactionServiceImpl implements TransactionService {

    private final TransactionRepository transactionRepository;


    // 1. Retrieve authenticated user's identity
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


    // 2. Create transaction
    @Override
    public TransactionResponse createTransaction(
            TransactionRequest request) {

        String ownerKey = getCurrentOwnerKey();

        String sourceMessageId =
                request.getSourceMessageId();

        if (sourceMessageId != null) {

            sourceMessageId = sourceMessageId.strip();

            if (sourceMessageId.isEmpty()) {
                sourceMessageId = null;
            }
        }


        // Gmail transactions must contain a message ID
        if (request.getSource() == SourceType.GMAIL
                && sourceMessageId == null) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Source message ID is required for Gmail transactions"
            );
        }


        // Check for existing transaction
        if (sourceMessageId != null) {

            Optional<Transaction> existing =
                    transactionRepository
                            .findByOwnerKeyAndSourceAndSourceMessageId(
                                    ownerKey,
                                    request.getSource(),
                                    sourceMessageId
                            );

            if (existing.isPresent()) {
                return mapToResponse(existing.get());
            }
        }


        // Create new transaction
        Transaction transaction = new Transaction();

        transaction.setOwnerKey(ownerKey);
        transaction.setSourceMessageId(sourceMessageId);

        transaction.setTransactionDate(
                request.getTransactionDate()
        );

        transaction.setAmount(request.getAmount());
        transaction.setMerchant(request.getMerchant());
        transaction.setCategory(request.getCategory());
        transaction.setPaymentMethod(request.getPaymentMethod());
        transaction.setTransactionType(request.getTransactionType());
        transaction.setSource(request.getSource());
        transaction.setDescription(request.getDescription());


        // Save transaction
        try {

            Transaction saved =
                    transactionRepository.saveAndFlush(transaction);

            return mapToResponse(saved);

        } catch (DataIntegrityViolationException exception) {

            // Handle concurrent duplicate imports
            if (sourceMessageId != null) {

                Optional<Transaction> existing =
                        transactionRepository
                                .findByOwnerKeyAndSourceAndSourceMessageId(
                                        ownerKey,
                                        request.getSource(),
                                        sourceMessageId
                                );

                if (existing.isPresent()) {
                    return mapToResponse(existing.get());
                }
            }

            throw exception;
        }
    }


    // 3. Get all transactions of logged-in user
    @Override
    public List<TransactionResponse> getAllTransactions() {

        String ownerKey = getCurrentOwnerKey();

        return transactionRepository
                .findAllByOwnerKey(ownerKey)
                .stream()
                .map(this::mapToResponse)
                .toList();
    }


    // 4. Get transaction by ID with ownership verification
    @Override
    public TransactionResponse getTransactionById(Long id) {

        String ownerKey = getCurrentOwnerKey();

        Transaction transaction = transactionRepository
                .findByIdAndOwnerKey(id, ownerKey)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Transaction not found with id : " + id
                        )
                );

        return mapToResponse(transaction);
    }


    // 5. Convert entity to response DTO
    private TransactionResponse mapToResponse(
            Transaction transaction) {

        return TransactionResponse.builder()
                .id(transaction.getId())
                .transactionDate(transaction.getTransactionDate())
                .amount(transaction.getAmount())
                .merchant(transaction.getMerchant())
                .category(transaction.getCategory())
                .paymentMethod(transaction.getPaymentMethod())
                .transactionType(transaction.getTransactionType())
                .source(transaction.getSource())
                .description(transaction.getDescription())
                .createdAt(transaction.getCreatedAt())
                .build();
    }
}