package com.finagent.backend.service;

import com.finagent.backend.dto.response.GmailSyncRunResponse;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GmailSyncRunHistoryService {

    private final JdbcTemplate jdbcTemplate;

    public enum Trigger {
        MANUAL,
        SCHEDULED
    }


    // 1. Start a new synchronization run

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long start(Long userId, Trigger trigger) {

        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO public.gmail_sync_runs (
                    user_id,
                    trigger_type,
                    status
                )
                VALUES (?, ?, 'RUNNING')
                RETURNING id
                """,
                Long.class,
                userId,
                trigger.name()
        );

        if (id == null) {
            throw new IllegalStateException(
                    "Sync run ID was not returned"
            );
        }

        return id;
    }


    // 2. Complete synchronization

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void complete(
            Long runId,
            GmailSyncRunResponse result) {

        int updated = jdbcTemplate.update("""
                UPDATE public.gmail_sync_runs
                SET status = ?,
                    scanned = ?,
                    imported_for_review = ?,
                    auto_approved = ?,
                    duplicates = ?,
                    unsupported = ?,
                    failed = ?,
                    finished_at = CURRENT_TIMESTAMP
                WHERE id = ?
                  AND status = 'RUNNING'
                """,
                result.status(),
                result.scanned(),
                result.importedForReview(),
                result.autoApproved(),
                result.duplicates(),
                result.unsupported(),
                result.failed(),
                runId
        );

        if (updated != 1) {
            throw new IllegalStateException(
                    "Sync run could not be finalized"
            );
        }
    }


    // 3. Record unexpected failures without inventing counts

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failWithUnknownCounts(Long runId) {

        int updated = jdbcTemplate.update("""
                UPDATE public.gmail_sync_runs
                SET status = 'FAILED',
                    finished_at = CURRENT_TIMESTAMP
                WHERE id = ?
                  AND status = 'RUNNING'
                """,
                runId
        );

        if (updated != 1) {
            throw new IllegalStateException(
                    "Sync run could not be finalized"
            );
        }
    }
}