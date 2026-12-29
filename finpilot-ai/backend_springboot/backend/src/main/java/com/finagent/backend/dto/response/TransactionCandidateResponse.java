package com.finagent.backend.dto.response;

import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionType;
import com.finagent.backend.entity.enums.TransactionTimeSource;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record TransactionCandidateResponse(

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

        String status,

        TransactionTimeSource transactionTimeSource,

        String upiId,

        String referenceNumber,

        String accountLast4

) {

    public TransactionCandidateResponse {
        if (transactionTimeSource == null) {
            transactionTimeSource = TransactionTimeSource.UNKNOWN;
        }
    }

    // Backward compatibility for existing callers
    public TransactionCandidateResponse(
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
            String status) {

        this(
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
                TransactionTimeSource.UNKNOWN,
                null, null, null
        );
    }
}