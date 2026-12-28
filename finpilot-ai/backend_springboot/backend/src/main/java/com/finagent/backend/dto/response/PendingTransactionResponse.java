package com.finagent.backend.dto.response;

import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.PendingTransactionStatus;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionType;
import com.finagent.backend.entity.enums.TransactionTimeSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;

public record PendingTransactionResponse(

        Long id,

        Long version,

        String sourceMessageId,

        BigDecimal amount,

        String currency,

        String merchant,

        OffsetDateTime transactionDate,

        TransactionType transactionType,

        PaymentMethod paymentMethod,

        SourceType source,

        String category,

        String extractionMethod,

        PendingTransactionStatus status,

        boolean synthetic,

        Instant createdAt,

        TransactionTimeSource transactionTimeSource,

        String upiId,

        String referenceNumber,

        String accountLast4

) {

    public PendingTransactionResponse {

        if (transactionTimeSource == null) {
            transactionTimeSource = TransactionTimeSource.UNKNOWN;
        }
    }

    // Backward compatibility for existing callers

    public PendingTransactionResponse(
            Long id,
            Long version,
            String sourceMessageId,
            BigDecimal amount,
            String currency,
            String merchant,
            OffsetDateTime transactionDate,
            TransactionType transactionType,
            PaymentMethod paymentMethod,
            SourceType source,
            String category,
            String extractionMethod,
            PendingTransactionStatus status,
            boolean synthetic,
            Instant createdAt) {

        this(
                id,
                version,
                sourceMessageId,
                amount,
                currency,
                merchant,
                transactionDate,
                transactionType,
                paymentMethod,
                source,
                category,
                extractionMethod,
                status,
                synthetic,
                createdAt,
                TransactionTimeSource.UNKNOWN,
                null, null, null
        );
    }
}