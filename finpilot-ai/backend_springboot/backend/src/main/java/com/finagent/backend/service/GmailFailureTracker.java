package com.finagent.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Sync stops at the first failed email and retries it next time. An email that can never be
 * processed would therefore block every later one, so it is skipped after a few attempts.
 */
@Component
@RequiredArgsConstructor
public class GmailFailureTracker {
    static final int MAX_ATTEMPTS = 3;

    private final JdbcTemplate jdbc;

    /** Outages affect every email, so they never count against one of them. */
    static boolean isOutage(String reason) {
        return reason == null || reason.endsWith("_NETWORK_ERROR") || reason.endsWith("_DATABASE_ERROR")
                || reason.matches(".*_HTTP_(401|403|408|429|502|503|504)")
                || reason.matches("GMAIL_FETCH_HTTP_5\\d\\d");
    }

    /** Records the failure and returns true when the email should now be skipped. */
    public boolean shouldSkip(String owner, String messageId, String reason) {
        if (messageId == null || messageId.isBlank() || isOutage(reason)) return false;
        Integer attempts = jdbc.queryForObject("""
                INSERT INTO gmail_message_failures (owner_key, message_id, last_reason) VALUES (?, ?, ?)
                ON CONFLICT (owner_key, message_id) DO UPDATE SET
                    attempts = gmail_message_failures.attempts + 1,
                    last_reason = EXCLUDED.last_reason, last_failed_at = CURRENT_TIMESTAMP
                RETURNING attempts
                """, Integer.class, owner, messageId, reason.substring(0, Math.min(128, reason.length())));
        return attempts != null && attempts >= MAX_ATTEMPTS;
    }
}
