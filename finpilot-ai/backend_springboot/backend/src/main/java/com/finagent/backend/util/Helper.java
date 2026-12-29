package com.finagent.backend.util;

import com.finagent.backend.dto.response.TransactionResponse;
import com.finagent.backend.entity.Transaction;
import org.springframework.stereotype.Component;

@Component
public class Helper {

    private TransactionResponse mapToResponse(Transaction transaction) {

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
