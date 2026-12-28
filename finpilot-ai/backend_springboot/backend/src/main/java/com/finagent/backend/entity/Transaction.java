package com.finagent.backend.entity;

import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionType;
import com.finagent.backend.entity.enums.TransactionTimeSource;

import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(
        name = "transactions",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_transaction_owner_source_message",
                        columnNames = {
                                "owner_key",
                                "source",
                                "source_message_id"
                        }
                )
        }
)
@Data
public class Transaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private Long version;

    @Column(
            name = "owner_key",
            length = 512,
            updatable = false
    )
    private String ownerKey;

    @Column(
            name = "source_message_id",
            length = 255
    )
    private String sourceMessageId;

    private LocalDateTime transactionDate;

    @Enumerated(EnumType.STRING)
    @Column(
            name = "transaction_time_source",
            nullable = false,
            length = 32
    )
    private TransactionTimeSource transactionTimeSource =
            TransactionTimeSource.UNKNOWN;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false)
    private String merchant;

    private String category;

    @Enumerated(EnumType.STRING)
    private PaymentMethod paymentMethod;

    @Enumerated(EnumType.STRING)
    private TransactionType transactionType;

    @Enumerated(EnumType.STRING)
    private SourceType source;

    @Column(name = "upi_id")
    private String upiId;

    @Column(name = "reference_number", length = 64)
    private String referenceNumber;

    @Column(name = "account_last4", length = 4)
    private String accountLast4;

    @Column(length = 1000)
    private String description;

    @Column(nullable = false)
    private boolean synthetic;

    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {

        createdAt = LocalDateTime.now();

        if (transactionTimeSource == null) {
            transactionTimeSource = TransactionTimeSource.UNKNOWN;
        }
    }
}