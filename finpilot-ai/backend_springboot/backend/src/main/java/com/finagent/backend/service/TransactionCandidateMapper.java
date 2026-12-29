package com.finagent.backend.service;

import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionType;
import com.finagent.backend.entity.enums.TransactionTimeSource;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

@Component
public class TransactionCandidateMapper {

    public TransactionCandidateResponse normalize(
            HybridExtractionResponse response,
            String sourceMessageId) {

        return normalize(response, sourceMessageId, SourceType.GMAIL);
    }

    public TransactionCandidateResponse normalize(
            HybridExtractionResponse response,
            String sourceMessageId,
            SourceType source) {

        // 1. Check extraction response

        if (response == null || response.data() == null) {
            throw new IllegalArgumentException(
                    "Transaction data is missing"
            );
        }

        var data = response.data();


        // 2. Verify source message ID

        if (sourceMessageId == null
                || sourceMessageId.isBlank()
                || sourceMessageId.length() > 255) {

            throw new IllegalArgumentException(
                    "Invalid source message ID"
            );
        }

        if (data.sourceMessageId() != null
                && !sourceMessageId.equals(data.sourceMessageId())) {

            throw new IllegalArgumentException(
                    "Source message ID mismatch"
            );
        }


        // 3. Verify extraction result

        if ("GEMINI".equals(response.method())) {

            if (!Boolean.TRUE.equals(data.isTransaction())
                    || !"PASSED".equals(response.validationStatus())
                    || !"MATCHED".equals(response.amountEvidenceStatus())
                    || !"REVIEW_REQUIRED".equals(response.status())) {

                throw new IllegalArgumentException(
                        "AI extraction requires correction before normalization"
                );
            }

        } else if (!"RULE_BASED".equals(response.method())
                || !"EXTRACTED".equals(response.status())) {

            throw new IllegalArgumentException(
                    "Unsupported extraction result"
            );
        }


        // 4. Validate currency

        if (!"INR".equals(data.currency())) {

            throw new IllegalArgumentException(
                    "Unsupported currency"
            );
        }


        // 5. Validate merchant

        if (data.merchant() == null
                || data.merchant().isBlank()
                || data.merchant().length() > 255) {

            throw new IllegalArgumentException(
                    "Invalid merchant"
            );
        }


        // 6. Convert amount

        BigDecimal amount;

        try {

            amount = new BigDecimal(data.amount())
                    .setScale(2, RoundingMode.UNNECESSARY);

        } catch (NumberFormatException
                 | ArithmeticException
                 | NullPointerException exception) {

            throw new IllegalArgumentException(
                    "Invalid transaction amount"
            );
        }

        if (amount.signum() <= 0
                || amount.precision() > 15) {

            throw new IllegalArgumentException(
                    "Transaction amount is outside the supported range"
            );
        }


        // 7. Convert transaction date

        OffsetDateTime transactionDate;

        try {

            transactionDate =
                    OffsetDateTime.parse(data.transactionDate());

        } catch (DateTimeParseException
                 | NullPointerException exception) {

            throw new IllegalArgumentException(
                    "Invalid transaction date"
            );
        }


        // 8. Convert transaction time source

        TransactionTimeSource transactionTimeSource =
                resolveTimeSource(
                        response.method(),
                        data.transactionTimeSource()
                );


        // 9. Convert transaction and payment enums

        TransactionType transactionType;
        PaymentMethod paymentMethod;

        try {

            transactionType =
                    TransactionType.valueOf(data.transactionType());

            paymentMethod =
                    PaymentMethod.valueOf(data.paymentMethod());

        } catch (IllegalArgumentException
                 | NullPointerException exception) {

            throw new IllegalArgumentException(
                    "Invalid transaction type or payment method"
            );
        }


        // 10. Assign category

        String category = response.category();

        if (category == null
                || category.isBlank()
                || category.length() > 255) {

            category = "UNCATEGORIZED";
        }


        // 11. Return normalized candidate

        return new TransactionCandidateResponse(
                sourceMessageId,
                amount,
                data.currency(),
                data.merchant().strip(),
                transactionDate,
                transactionType,
                paymentMethod,
                source,
                category,
                response.method(),
                "REVIEW_REQUIRED",
                transactionTimeSource,

                identifier(data.upiId(), 255),

                identifier(data.referenceNumber(), 64),

                identifier(data.accountLast4(), 4)
        );
    }


    // 12. Validate time-source information

    private TransactionTimeSource resolveTimeSource(
            String extractionMethod,
            String value) {

        // Gemini timing provenance is not yet independently verified.

        if (!"RULE_BASED".equals(extractionMethod)) {
            return TransactionTimeSource.UNKNOWN;
        }

        // Support older Python responses.

        if (value == null || value.isBlank()) {
            return TransactionTimeSource.UNKNOWN;
        }

        TransactionTimeSource timeSource;

        try {

            timeSource = TransactionTimeSource.valueOf(value);

        } catch (IllegalArgumentException exception) {

            throw new IllegalArgumentException(
                    "Invalid transaction time source"
            );
        }

        // Only the manual editing workflow can mark a time as user-entered.

        if (timeSource == TransactionTimeSource.USER_ENTERED) {

            throw new IllegalArgumentException(
                    "Invalid time source for extracted transaction"
            );
        }

        return timeSource;
    }

    // Optional details: an unusable value is dropped rather than rejecting the transaction.

    private static String identifier(String value, int maxLength) {

        return value == null || value.isBlank() || value.length() > maxLength
                ? null
                : value.strip();
    }
}
