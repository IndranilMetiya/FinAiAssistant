package com.finagent.backend.repository;

import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.enums.PendingTransactionStatus;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionTimeSource;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PendingTransactionRepository
        extends JpaRepository<PendingTransaction, Long> {

    List<PendingTransaction>
    findAllByOwnerKeyAndStatusOrderByCreatedAtDesc(
            String ownerKey,
            PendingTransactionStatus status
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PendingTransaction> findByIdAndOwnerKey(
            Long id,
            String ownerKey
    );

    Optional<PendingTransaction>
    findByOwnerKeyAndSourceAndSourceMessageId(
            String ownerKey,
            SourceType source,
            String sourceMessageId
    );


    // Lightweight projection for recovery.
    // Avoid loading managed entities before calling Gmail.

    interface RecoveryTarget {

        Long getId();

        Long getVersion();

        String getSourceMessageId();
    }


    // Retrieve untouched, incomplete Gmail transactions.

    @Query("""
            SELECT p.id AS id,
                   p.version AS version,
                   p.sourceMessageId AS sourceMessageId
            FROM PendingTransaction p
            WHERE p.ownerKey = :ownerKey
              AND p.status = :status
              AND p.source = :source
              AND p.synthetic = false
              AND p.extractionMethod = 'RULE_BASED'
              AND p.version = 0
              AND p.id > :afterId
              AND (
                  p.transactionTimeSource IN :timeSources

                  OR UPPER(TRIM(p.merchant)) IN (
                      'UNKNOWN MERCHANT',
                      'UNKNOWN',
                      'N/A',
                      'NA'
                  )

                  OR UPPER(TRIM(p.category)) = 'UNCATEGORIZED'
              )
            ORDER BY p.id ASC
            """)
    List<RecoveryTarget> findRecoveryTargets(

            @Param("ownerKey")
            String ownerKey,

            @Param("status")
            PendingTransactionStatus status,

            @Param("source")
            SourceType source,

            @Param("timeSources")
            Collection<TransactionTimeSource> timeSources,

            @Param("afterId")
            Long afterId,

            Pageable pageable
    );
}