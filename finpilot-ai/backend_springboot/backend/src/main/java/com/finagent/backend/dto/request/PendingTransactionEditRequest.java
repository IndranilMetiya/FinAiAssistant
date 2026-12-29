package com.finagent.backend.dto.request;

import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.TransactionType;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record PendingTransactionEditRequest(

        @NotNull
        @PositiveOrZero
        Long version,

        @NotNull
        @Positive
        @Digits(integer = 13, fraction = 2)
        BigDecimal amount,

        @NotBlank
        @Size(max = 255)
        String merchant,

        @NotBlank
        @Size(max = 255)
        String category,

        @NotNull
        OffsetDateTime transactionDate,

        @NotNull
        TransactionType transactionType,

        @NotNull
        PaymentMethod paymentMethod

) {}