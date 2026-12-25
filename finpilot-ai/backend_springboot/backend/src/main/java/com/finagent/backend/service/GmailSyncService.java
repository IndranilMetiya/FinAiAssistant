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
import org.springframework.web.server.ResponseStatusException;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class GmailSyncService {

    private static final int PAGE_SIZE = 20;

    private static final int MAX_PAGES = 100;

    private final JdbcTemplate jdbcTemplate;

    private final TokenEncryptionService tokenEncryptionService;

    private final GoogleTokenClient googleTokenClient;

    private final GmailBulkImportService gmailBulkImportService;

    private final AppUserRepository appUserRepository;

    private final Set<Long> runningUsers =
            ConcurrentHashMap.newKeySet();


    // 1. Manual synchronization for logged-in user

    public GmailSyncRunResponse syncCurrentUser(
            OidcUser principal) {

        if (principal == null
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


    // 2. Get users who enabled automatic sync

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


    // 3. Core synchronization logic

    public GmailSyncRunResponse syncUser(Long userId) {

        if (!runningUsers.add(userId)) {

            return new GmailSyncRunResponse(
                    "ALREADY_RUNNING",
                    0, 0, 0, 0, 0
            );
        }

        try {

            return executeSync(userId);

        } finally {

            runningUsers.remove(userId);
        }
    }


    private GmailSyncRunResponse executeSync(Long userId) {

        Connection connection = getConnection(userId);

        if (connection == null) {

            return new GmailSyncRunResponse(
                    "NOT_ENABLED",
                    0, 0, 0, 0, 0
            );
        }

        if ("RECONNECT_REQUIRED".equals(
                connection.status())) {

            return new GmailSyncRunResponse(
                    "RECONNECT_REQUIRED",
                    0, 0, 0, 0, 0
            );
        }

        int scanned = 0;
        int imported = 0;
        int duplicates = 0;
        int unsupported = 0;
        int failed = 0;

        try {

            // Decrypt stored refresh token

            String refreshToken =
                    tokenEncryptionService.decrypt(
                            connection.encryptedToken(),
                            userId
                    );

            // Obtain fresh access token

            var tokenResult =
                    googleTokenClient.refreshAccessToken(
                            refreshToken
                    );

            // Preserve a rotated refresh token, if issued

            if (tokenResult.newRefreshToken() != null
                    && !tokenResult.newRefreshToken().isBlank()) {

                String encrypted =
                        tokenEncryptionService.encrypt(
                                tokenResult.newRefreshToken(),
                                userId
                        );

                int updated = jdbcTemplate.update("""
                        UPDATE gmail_connections
                        SET refresh_token_ciphertext = ?,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE user_id = ?
                        AND connection_version = ?
                        """,
                        encrypted,
                        userId,
                        connection.version()
                );

                if (updated == 0) {

                    return new GmailSyncRunResponse(
                            "CANCELLED",
                            0, 0, 0, 0, 0
                    );
                }
            }

            String pageToken = null;

            Set<String> visitedPageTokens =
                    new HashSet<>();

            boolean completed = false;

            // Process Gmail pages

            for (int page = 0; page < MAX_PAGES; page++) {

                if (!isConnectionCurrent(
                        userId, connection.version())) {

                    return new GmailSyncRunResponse(
                            "CANCELLED",
                            scanned,
                            imported,
                            duplicates,
                            unsupported,
                            failed
                    );
                }

                var result =
                        gmailBulkImportService.importTransactions(
                                tokenResult.accessToken(),
                                connection.ownerKey(),
                                PAGE_SIZE,
                                pageToken
                        );

                scanned += result.scanned();

                imported += result.importedForReview();

                duplicates += result.duplicates();

                unsupported += result.unsupported();

                failed += result.failed();

                pageToken = result.nextPageToken();

                if (pageToken == null
                        || pageToken.isBlank()) {

                    completed = true;
                    break;
                }

                if (!visitedPageTokens.add(pageToken)) {
                    break;
                }
            }

            String status = completed && failed == 0
                    ? "SUCCESS"
                    : "PARTIAL";

            return finish(
                    connection,
                    userId,
                    status,
                    scanned,
                    imported,
                    duplicates,
                    unsupported,
                    failed
            );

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
                    failed
            );

        } catch (RuntimeException ex) {

            log.warn(
                    "Gmail sync failed for userId={}, type={}",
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
                    failed
            );
        }
    }


    // 4. Retrieve the user's persistent connection

    private Connection getConnection(Long userId) {

        return jdbcTemplate.query("""
                SELECT
                    u.owner_key,
                    g.refresh_token_ciphertext,
                    g.connection_version,
                    g.last_sync_status
                FROM gmail_connections g
                JOIN app_users u ON u.id = g.user_id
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
                )
                .stream()
                .findFirst()
                .orElse(null);
    }


    // 5. Check whether sync is still enabled

    private boolean isConnectionCurrent(
            Long userId,
            UUID version) {

        Boolean exists = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM gmail_connections
                    WHERE user_id = ?
                    AND connection_version = ?
                    AND last_sync_status
                        <> 'RECONNECT_REQUIRED'
                )
                """,
                Boolean.class,
                userId,
                version
        );

        return Boolean.TRUE.equals(exists);
    }


    // 6. Save result of sync

    private GmailSyncRunResponse finish(

            Connection connection,
            Long userId,
            String status,
            int scanned,
            int imported,
            int duplicates,
            int unsupported,
            int failed) {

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
                failed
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