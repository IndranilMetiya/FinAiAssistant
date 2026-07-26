package com.finagent.backend.dto.response;

import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransactionResponse {
    private Long id;

    private LocalDateTime transactionDate;

    private BigDecimal amount;

    private String merchant;

    private String category;

    private PaymentMethod paymentMethod;

    private TransactionType transactionType;

    private SourceType source;

    private String description;

    private LocalDateTime createdAt;
}
