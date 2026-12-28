package com.finagent.backend.service;

import com.finagent.backend.client.GmailHistoryClient;
import com.finagent.backend.dto.response.GmailBulkImportResponse;
import com.finagent.backend.dto.response.GmailSyncRunResponse;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class GmailIncrementalSyncService {

    private static final int IMPORT_PAGE_SIZE = 20;
    private static final int MAX_HISTORY_PAGES = 100;

    private final JdbcTemplate jdbcTemplate;
    private final GmailHistoryClient historyClient;
    private final GmailBulkImportService bulkImportService;


    // 1. Synchronize Gmail

    public GmailSyncRunResponse synchronize(
            Long userId,
            String ownerKey,
            UUID connectionVersion,
            String accessToken) {

        Progress progress = new Progress();

        try {

            progress.checkpoint = readCheckpoint(
                    userId,
                    connectionVersion
            );

            if (progress.checkpoint.id() == null ||
                    !connectionVersion.equals(
                            progress.checkpoint.version()) ||
                    // Continuing from an old position would fetch the months in between.
                    !GmailHistoryCursor.isRecent(Instant.now(), progress.checkpoint.anchor())) {

                return bootstrap(
                        userId,
                        ownerKey,
                        connectionVersion,
                        accessToken,
                        progress
                );
            }

            try {

                return incremental(
                        userId,
                        ownerKey,
                        connectionVersion,
                        accessToken,
                        progress
                );

            } catch (
                    GmailHistoryClient.HistoryExpiredException ex
            ) {

                log.info(
                        "Recovering unavailable Gmail history: userId={}",
                        userId
                );

                return bootstrap(
                        userId,
                        ownerKey,
                        connectionVersion,
                        accessToken,
                        progress
                );
            }

        } catch (Cancelled ex) {

            return progress.result("CANCELLED");

        } catch (RuntimeException ex) {

            log.warn(
                    "Gmail checkpoint sync failed: userId={}, type={}",
                    userId,
                    ex.getClass().getSimpleName()
            );

            return progress.result("FAILED");
        }
    }


    // 2. Initial import or history recovery

    private GmailSyncRunResponse bootstrap(
            Long userId,
            String ownerKey,
            UUID version,
            String accessToken,
            Progress progress) {

        requireCurrentConnection(userId, version);

        Instant anchor = Instant.now();

        String baseline =
                historyClient.getMailboxHistoryId(accessToken);

        Checkpoint old = progress.checkpoint;

        Instant after = GmailHistoryCursor.syncStart(
                anchor,
                old.anchor(),
                old.lastSyncAt()
        );

        String pageToken = null;

        Set<String> visited = new HashSet<>();

        while (true) {

            requireCurrentConnection(userId, version);

            GmailBulkImportResponse page =
                    bulkImportService.importSince(
                            accessToken,
                            ownerKey,
                            IMPORT_PAGE_SIZE,
                            pageToken,
                            after
                    );

            progress.add(page);

            if (page.failed() > 0) {
                return progress.result("PARTIAL");
            }

            pageToken = page.nextPageToken();

            if (pageToken == null || pageToken.isBlank()) {

                saveCheckpoint(
                        userId,
                        version,
                        progress,
                        baseline,
                        anchor
                );

                return progress.result("SUCCESS");
            }

            if (!visited.add(pageToken)) {
                return progress.result("PARTIAL");
            }
        }
    }


    // 3. Incremental synchronization

    private GmailSyncRunResponse incremental(
            Long userId,
            String ownerKey,
            UUID version,
            String accessToken,
            Progress progress) {

        Instant anchor = Instant.now();

        String startId = progress.checkpoint.id();

        String pageToken = null;

        Set<String> visited = new HashSet<>();

        for (
                int pageIndex = 0;
                pageIndex < MAX_HISTORY_PAGES;
                pageIndex++
        ) {

            requireCurrentConnection(userId, version);

            var page = historyClient.getAddedMessages(
                    accessToken,
                    startId,
                    pageToken
            );

            String previousId = progress.checkpoint.id();

            if (
                    GmailHistoryCursor.compare(
                            page.mailboxHistoryId(),
                            previousId
                    ) < 0
                            ||
                            (
                                    page.lastRecordId() != null
                                            &&
                                            GmailHistoryCursor.compare(
                                                    page.lastRecordId(),
                                                    previousId
                                            ) <= 0
                            )
            ) {

                throw new IllegalStateException(
                        "Gmail history did not advance safely"
                );
            }

            for (String messageId : page.addedMessageIds()) {

                requireCurrentConnection(userId, version);

                if (!historyClient.isSupportedMessage(
                        accessToken,
                        messageId)) {

                    continue;
                }

                requireCurrentConnection(userId, version);

                var imported =
                        bulkImportService.importMessageIds(
                                accessToken,
                                ownerKey,
                                List.of(messageId)
                        );

                progress.add(imported);

                if (imported.failed() > 0) {
                    return progress.result("PARTIAL");
                }
            }

            pageToken = page.nextPageToken();

            if (pageToken == null || pageToken.isBlank()) {

                saveCheckpoint(
                        userId,
                        version,
                        progress,
                        page.mailboxHistoryId(),
                        anchor
                );

                return progress.result("SUCCESS");
            }

            if (!visited.add(pageToken)) {
                return progress.result("PARTIAL");
            }

            if (page.lastRecordId() != null) {

                saveCheckpoint(
                        userId,
                        version,
                        progress,
                        page.lastRecordId(),
                        progress.checkpoint.anchor()
                );
            }
        }

        return progress.result("PARTIAL");
    }


    // 4. Retrieve stored checkpoint

    private Checkpoint readCheckpoint(
            Long userId,
            UUID version) {

        return jdbcTemplate.query("""
                SELECT gmail_history_id,
                       history_checkpoint_at,
                       history_connection_version,
                       last_sync_at
                FROM gmail_connections
                WHERE user_id = ?
                  AND connection_version = ?
                  AND last_sync_status <> 'RECONNECT_REQUIRED'
                """,
                        (rs, rowNum) -> new Checkpoint(
                                rs.getString("gmail_history_id"),
                                instant(rs.getObject(
                                        "history_checkpoint_at",
                                        OffsetDateTime.class
                                )),
                                rs.getObject(
                                        "history_connection_version",
                                        UUID.class
                                ),
                                instant(rs.getObject(
                                        "last_sync_at",
                                        OffsetDateTime.class
                                ))
                        ),
                        userId,
                        version
                ).stream()
                .findFirst()
                .orElseThrow(Cancelled::new);
    }


    // 5. Ensure connection is still active

    private void requireCurrentConnection(
            Long userId,
            UUID version) {

        Boolean current = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM gmail_connections
                    WHERE user_id = ?
                      AND connection_version = ?
                      AND last_sync_status <> 'RECONNECT_REQUIRED'
                )
                """,
                Boolean.class,
                userId,
                version
        );

        if (!Boolean.TRUE.equals(current)) {
            throw new Cancelled();
        }
    }


    // 6. Persist synchronization checkpoint

    private void saveCheckpoint(
            Long userId,
            UUID version,
            Progress progress,
            String id,
            Instant anchor) {

        GmailHistoryCursor.requireId(id);

        Checkpoint old = progress.checkpoint;

        anchor = anchor.truncatedTo(ChronoUnit.MICROS);

        int updated = jdbcTemplate.update("""
                UPDATE gmail_connections
                SET gmail_history_id = ?,
                    history_checkpoint_at = ?,
                    history_connection_version = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE user_id = ?
                  AND connection_version = ?
                  AND last_sync_status <> 'RECONNECT_REQUIRED'
                  AND gmail_history_id
                      IS NOT DISTINCT FROM CAST(? AS varchar)
                  AND history_checkpoint_at
                      IS NOT DISTINCT FROM CAST(? AS timestamptz)
                  AND history_connection_version
                      IS NOT DISTINCT FROM CAST(? AS uuid)
                """,
                id,
                offset(anchor),
                version,
                userId,
                version,
                old.id(),
                offset(old.anchor()),
                old.version()
        );

        if (updated != 1) {
            throw new Cancelled();
        }

        progress.checkpoint = new Checkpoint(
                id,
                anchor,
                version,
                old.lastSyncAt()
        );
    }


    private static Instant instant(OffsetDateTime time) {

        return time == null
                ? null
                : time.toInstant();
    }


    private static OffsetDateTime offset(Instant time) {

        return time == null
                ? null
                : time.atOffset(ZoneOffset.UTC);
    }


    private record Checkpoint(
            String id,
            Instant anchor,
            UUID version,
            Instant lastSyncAt
    ) {}


    // 7. Aggregate synchronization statistics

    private static class Progress {

        Checkpoint checkpoint;

        int scanned;
        int imported;
        int duplicates;
        int unsupported;
        int failed;
        int autoApproved;

        void add(GmailBulkImportResponse page) {

            scanned += page.scanned();

            imported += page.importedForReview();

            autoApproved += page.autoApproved();

            duplicates += page.duplicates();

            unsupported += page.unsupported();

            failed += page.failed();
        }

        GmailSyncRunResponse result(String status) {

            return new GmailSyncRunResponse(
                    status,
                    scanned,
                    imported,
                    duplicates,
                    unsupported,
                    failed,
                    autoApproved
            );
        }
    }


    private static class Cancelled extends RuntimeException {}
}