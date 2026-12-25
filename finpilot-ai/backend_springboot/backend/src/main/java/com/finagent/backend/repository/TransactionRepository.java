package com.finagent.backend.repository;

import com.finagent.backend.entity.Transaction;
import com.finagent.backend.entity.enums.SourceType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TransactionRepository
        extends JpaRepository<Transaction, Long> {

    List<Transaction> findAllByOwnerKey(String ownerKey);

    Optional<Transaction> findByIdAndOwnerKey(
            Long id,
            String ownerKey
    );

    Optional<Transaction> findByOwnerKeyAndSourceAndSourceMessageId(
            String ownerKey,
            SourceType source,
            String sourceMessageId
    );
}