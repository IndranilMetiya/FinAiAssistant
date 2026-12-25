package com.finagent.backend.dto.response;

import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.PendingTransactionStatus;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionType;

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

        Instant createdAt

) {}