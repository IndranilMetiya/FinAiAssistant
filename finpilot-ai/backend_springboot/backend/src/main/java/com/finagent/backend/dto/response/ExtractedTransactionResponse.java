package com.finagent.backend.dto.response;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record ExtractedTransactionResponse(

        String sourceMessageId,

        BigDecimal amount,

        String currency,

        String merchant,

        OffsetDateTime transactionDate,

        String transactionType,

        String paymentMethod,

        String source,

        String transactionTimeSource

) {

    public ExtractedTransactionResponse(
            String sourceMessageId,
            BigDecimal amount,
            String currency,
            String merchant,
            OffsetDateTime transactionDate,
            String transactionType,
            String paymentMethod,
            String source) {

        this(
                sourceMessageId,
                amount,
                currency,
                merchant,
                transactionDate,
                transactionType,
                paymentMethod,
                source,
                null
        );
    }
}