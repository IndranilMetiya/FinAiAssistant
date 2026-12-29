package com.finagent.backend.dto.response;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HybridExtractionResponse(

        String method,
        String status,
        TransactionData data,
        String validationStatus,
        List<String> validationErrors,
        String amountEvidenceStatus,
        String category,
        String categoryMethod

) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TransactionData(

            Boolean isTransaction,
            String sourceMessageId,
            String amount,
            String currency,
            String merchant,
            String transactionDate,
            String transactionType,
            String paymentMethod,
            String source,
            String transactionTimeSource,

            String upiId,

            String referenceNumber,

            String accountLast4

    ) {

        // Backward compatibility
        public TransactionData(
                Boolean isTransaction,
                String sourceMessageId,
                String amount,
                String currency,
                String merchant,
                String transactionDate,
                String transactionType,
                String paymentMethod,
                String source) {

            this(
                    isTransaction,
                    sourceMessageId,
                    amount,
                    currency,
                    merchant,
                    transactionDate,
                    transactionType,
                    paymentMethod,
                    source,
                    null, null, null, null
            );
        }
    }
}