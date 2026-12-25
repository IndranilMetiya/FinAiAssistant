package com.finagent.backend.repository;

import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.enums.PendingTransactionStatus;
import com.finagent.backend.entity.enums.SourceType;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.stereotype.Repository;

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
}