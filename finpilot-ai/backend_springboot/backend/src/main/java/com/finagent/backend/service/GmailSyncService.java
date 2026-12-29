package com.finagent.backend.service;

import com.finagent.backend.client.GoogleTokenClient;
import com.finagent.backend.dto.response.GmailSyncRunResponse;
import com.finagent.backend.repository.AppUserRepository;
import com.finagent.backend.security.TokenEncryptionService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
@Slf4j
public class GmailSyncService {

    private final JdbcTemplate jdbcTemplate;

    private final TokenEncryptionService tokenEncryptionService;

    private final GoogleTokenClient googleTokenClient;

    private final GmailIncrementalSyncService gmailIncrementalSyncService;

    private final AppUserRepository appUserRepository;

    private final GmailSyncRunHistoryService syncRunHistory;

    private final StatementEmailService statementEmails;

    private final Set<Long> runningUsers =
            ConcurrentHashMap.newKeySet();


    // 1. Manual synchronization

    public GmailSyncRunResponse syncCurrentUser(
            OidcUser principal) {

        if (principal == null
                || principal.getIdToken() == null
                || principal.getIdToken().getIssuer() == null
                || principal.getSubject() == null
                || principal.getSubject().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Authentication required"
            );
        }

        String ownerKey =
                principal.getIdToken().getIssuer().toString()
                        + "|" + principal.getSubject();

        var user = appUserRepository
                .findByOwnerKey(ownerKey)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "User account not found"
                        )
                );

        return syncUser(user.getId());
    }


    // 2. Retrieve users with active synchronization

    public List<Long> getEnabledUsers() {

        return jdbcTemplate.queryForList("""
                SELECT user_id
                FROM gmail_connections
                WHERE last_sync_status
                    <> 'RECONNECT_REQUIRED'
                ORDER BY user_id
                """,
                Long.class
        );
    }


    public GmailSyncRunResponse syncUser(Long userId) {

        return runTrackedSync(
                userId,
                GmailSyncRunHistoryService.Trigger.MANUAL
        );
    }


    public GmailSyncRunResponse syncScheduledUser(Long userId) {

        return runTrackedSync(
                userId,
                GmailSyncRunHistoryService.Trigger.SCHEDULED
        );
    }


    // 3. Track synchronization history

    private GmailSyncRunResponse runTrackedSync(
            Long userId,
            GmailSyncRunHistoryService.Trigger trigger) {

        if (!runningUsers.add(userId)) {

            return emptyResult("ALREADY_RUNNING");
        }

        try {

            Long runId = syncRunHistory.start(
                    userId,
                    trigger
            );

            GmailSyncRunResponse result;

            try {

                result = executeSync(userId);

            } catch (RuntimeException ex) {

                try {

                    syncRunHistory.failWithUnknownCounts(runId);

                } catch (RuntimeException auditError) {

                    log.warn(
                            "Unable to finalize sync history: runId={}, type={}",
                            runId,
                            auditError.getClass().getSimpleName()
                    );
                }

                throw ex;
            }

            try {

                syncRunHistory.complete(runId, result);

            } catch (RuntimeException auditError) {

                log.warn(
                        "Unable to finalize sync history: runId={}, type={}",
                        runId,
                        auditError.getClass().getSimpleName()
                );
            }

            return result;

        } finally {

            runningUsers.remove(userId);
        }
    }


    // 4. Execute Gmail synchronization

    private GmailSyncRunResponse executeSync(Long userId) {

        Connection connection = getConnection(userId);

        if (connection == null) {
            return emptyResult("NOT_ENABLED");
        }

        if ("RECONNECT_REQUIRED".equals(connection.status())) {
            return emptyResult("RECONNECT_REQUIRED");
        }

        int scanned = 0;
        int imported = 0;
        int duplicates = 0;
        int unsupported = 0;
        int failed = 0;
        int autoApproved = 0;

        try {

            String accessToken = accessToken(connection, userId);

            if (accessToken == null) {
                return emptyResult("CANCELLED");
            }

            // Execute incremental synchronization

            var result =
                    gmailIncrementalSyncService.synchronize(
                            userId,
                            connection.ownerKey(),
                            connection.version(),
                            accessToken
                    );

            scanned = result.scanned();

            imported = result.importedForReview();

            autoApproved = result.autoApproved();

            duplicates = result.duplicates();

            unsupported = result.unsupported();

            failed = result.failed();

            if ("CANCELLED".equals(result.status())) {

                return result;
            }

            // Alerts are already saved. A problem with a statement must not undo or hide that.
            var statements = collectStatements(connection, userId, accessToken);

            var finished = finish(
                    connection,
                    userId,
                    result.status(),
                    scanned,
                    imported,
                    duplicates,
                    unsupported,
                    failed,
                    autoApproved
            );

            return new GmailSyncRunResponse(finished.status(), scanned, imported, duplicates, unsupported,
                    failed, autoApproved, statements.statements(), statements.payments(), statements.leftOut());

        } catch (
                GoogleTokenClient.ReconnectRequiredException ex
        ) {

            return finish(
                    connection,
                    userId,
                    "RECONNECT_REQUIRED",
                    scanned,
                    imported,
                    duplicates,
                    unsupported,
                    failed,
                    autoApproved
            );

        } catch (RuntimeException ex) {

            log.warn(
                    "Gmail sync failed: userId={}, type={}",
                    userId,
                    ex.getClass().getSimpleName()
            );

            return finish(
                    connection,
                    userId,
                    "FAILED",
                    scanned,
                    imported,
                    duplicates,
                    unsupported,
                    failed,
                    autoApproved
            );
        }
    }


    private StatementEmailService.Collected collectStatements(Connection connection, Long userId, String accessToken) {

        try {

            return statementEmails.collect(connection.ownerKey(), accessToken, () -> {
                Connection now = getConnection(userId);
                return now != null && now.version().equals(connection.version());
            });

        } catch (RuntimeException ex) {

            log.warn("STATEMENT_COLLECTION_FAILED: userId={}, type={}", userId, ex.getClass().getSimpleName());

            return new StatementEmailService.Collected(0, 0, 0);
        }
    }


    /** Runs work that needs Gmail, never at the same time as a sync of the same account. */
    public <T> T withAccess(String ownerKey, Function<String, T> work) {

        Long userId = appUserRepository.findByOwnerKey(ownerKey).orElseThrow().getId();

        if (!runningUsers.add(userId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A sync is running. Try again when it finishes.");
        }

        try {

            Connection connection = getConnection(userId);
            String accessToken = null;

            if (connection != null && !"RECONNECT_REQUIRED".equals(connection.status())) {
                try {
                    accessToken = accessToken(connection, userId);
                } catch (GoogleTokenClient.ReconnectRequiredException ex) {
                    finish(connection, userId, "RECONNECT_REQUIRED", 0, 0, 0, 0, 0, 0);
                }
            }

            if (accessToken == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Connect Gmail and enable automatic sync in Connections first.");
            }

            try {
                return work.apply(accessToken);
            } catch (RestClientException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Gmail could not be reached. Try again.");
            }

        } finally {

            runningUsers.remove(userId);
        }
    }


    // Returns null when the connection was replaced or removed meanwhile.
    private String accessToken(Connection connection, Long userId) {

        var tokenResult = googleTokenClient.refreshAccessToken(
                tokenEncryptionService.decrypt(connection.encryptedToken(), userId));

        // Preserve rotated refresh token
        if (tokenResult.newRefreshToken() != null && !tokenResult.newRefreshToken().isBlank()) {

            int updated = jdbcTemplate.update("""
                    UPDATE gmail_connections
                    SET refresh_token_ciphertext = ?,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE user_id = ?
                      AND connection_version = ?
                    """,
                    tokenEncryptionService.encrypt(tokenResult.newRefreshToken(), userId),
                    userId,
                    connection.version()
            );

            if (updated == 0) {
                return null;
            }
        }

        return tokenResult.accessToken();
    }


    // 5. Retrieve Gmail connection

    private Connection getConnection(Long userId) {

        return jdbcTemplate.query("""
                SELECT
                    u.owner_key,
                    g.refresh_token_ciphertext,
                    g.connection_version,
                    g.last_sync_status
                FROM gmail_connections g
                JOIN app_users u
                  ON u.id = g.user_id
                WHERE g.user_id = ?
                """,
                        (rs, rowNum) -> new Connection(
                                rs.getString("owner_key"),
                                rs.getString("refresh_token_ciphertext"),
                                rs.getObject(
                                        "connection_version",
                                        UUID.class
                                ),
                                rs.getString("last_sync_status")
                        ),
                        userId
                ).stream()
                .findFirst()
                .orElse(null);
    }


    // 6. Save synchronization result

    private GmailSyncRunResponse finish(
            Connection connection,
            Long userId,
            String status,
            int scanned,
            int imported,
            int duplicates,
            int unsupported,
            int failed,
            int autoApproved) {

        int updated = jdbcTemplate.update("""
                UPDATE gmail_connections
                SET last_sync_status = ?,
                    last_sync_at = CASE
                        WHEN ? = 'SUCCESS'
                        THEN CURRENT_TIMESTAMP
                        ELSE last_sync_at
                    END,
                    updated_at = CURRENT_TIMESTAMP
                WHERE user_id = ?
                  AND connection_version = ?
                """,
                status,
                status,
                userId,
                connection.version()
        );

        return new GmailSyncRunResponse(
                updated == 0 ? "CANCELLED" : status,
                scanned,
                imported,
                duplicates,
                unsupported,
                failed,
                autoApproved
        );
    }


    private GmailSyncRunResponse emptyResult(String status) {

        return new GmailSyncRunResponse(
                status,
                0,
                0,
                0,
                0,
                0,
                0
        );
    }


    private record Connection(
            String ownerKey,
            String encryptedToken,
            UUID version,
            String status
    ) {

        @Override
        public String toString() {
            return "Connection[REDACTED]";
        }
    }
}