package com.finagent.backend.entity;

import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.PendingTransactionStatus;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionType;
import com.finagent.backend.entity.enums.TransactionTimeSource;

import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;

@Entity
@Table(
        name = "pending_transactions",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_pending_owner_source_message",
                        columnNames = {
                                "owner_key",
                                "source",
                                "source_message_id"
                        }
                )
        }
)
@Data
public class PendingTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private Long version;

    @Column(
            name = "owner_key",
            nullable = false,
            length = 512,
            updatable = false
    )
    private String ownerKey;

    @Column(
            name = "source_message_id",
            nullable = false,
            length = 255,
            updatable = false
    )
    private String sourceMessageId;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false)
    private String merchant;

    @Column(nullable = false)
    private OffsetDateTime transactionDate;

    @Enumerated(EnumType.STRING)
    @Column(
            name = "transaction_time_source",
            nullable = false,
            length = 32
    )
    private TransactionTimeSource transactionTimeSource =
            TransactionTimeSource.UNKNOWN;

    @Column(nullable = false)
    private String category;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaymentMethod paymentMethod;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransactionType transactionType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private SourceType source;

    @Column(nullable = false)
    private String extractionMethod;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PendingTransactionStatus status;

    @Column(nullable = false, updatable = false)
    private boolean synthetic;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "approved_transaction_id",
            foreignKey = @ForeignKey(
                    name = "fk_pending_approved_transaction"
            )
    )
    private Transaction approvedTransaction;

    // The user saved this category, so a later choice for the same payee leaves it alone.
    @Column(name = "category_confirmed", nullable = false)
    private boolean categoryConfirmed;

    @Column(name = "upi_id")
    private String upiId;

    @Column(name = "reference_number", length = 64)
    private String referenceNumber;

    @Column(name = "account_last4", length = 4)
    private String accountLast4;

    // Another alert that may describe the same payment, until the user decides.
    @Column(name = "duplicate_of_pending_id")
    private Long duplicateOfPendingId;

    @Column(name = "duplicate_of_transaction_id")
    private Long duplicateOfTransactionId;

    private Instant reviewedAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    public void prePersist() {

        createdAt = Instant.now();

        if (status == null) {
            status = PendingTransactionStatus.REVIEW_REQUIRED;
        }

        if (transactionTimeSource == null) {
            transactionTimeSource = TransactionTimeSource.UNKNOWN;
        }
    }
}