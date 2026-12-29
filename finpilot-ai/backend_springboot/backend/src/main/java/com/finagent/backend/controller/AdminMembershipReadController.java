package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.security.AdminAuthorization;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminMembershipReadController {

    private final NamedParameterJdbcTemplate jdbc;
    private final AdminAuthorization adminAuthorization;

    // Active complimentary grants, not effective paid access.
    public record Membership(Long userId, String grantType, Instant expiresAt) {}
    public record MembershipSummary(long activePro, long activeTester) {}
    public record GrantAudit(Long id, Long actorId, Long targetUserId,
                             String actionType, String grantType,
                             Instant expiresAt, Instant createdAt) {}

    @GetMapping("/memberships")
    public ResponseEntity<ApiResponse<List<Membership>>> memberships(
            Authentication authentication,
            @RequestParam List<Long> userIds) {
        requireAdmin(authentication);
        if (userIds.isEmpty() || userIds.size() > 100 ||
                userIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Provide between 1 and 100 valid user IDs");
        }
        List<Membership> result = jdbc.query("""
                SELECT u.id AS user_id, g.grant_type, g.expires_at
                FROM app_users u
                LEFT JOIN feature_grants g ON g.user_id = u.id
                    AND g.revoked_at IS NULL
                    AND g.expires_at > CURRENT_TIMESTAMP
                WHERE u.id IN (:userIds)
                ORDER BY u.id
                """,
                Map.of("userIds", userIds),
                (rs, rowNum) -> new Membership(
                        rs.getLong("user_id"),
                        rs.getString("grant_type"),
                        instant(rs, "expires_at")));
        return ok(result, "Active complimentary grants retrieved");
    }

    @GetMapping("/membership-summary")
    public ResponseEntity<ApiResponse<MembershipSummary>> membershipSummary(
            Authentication authentication) {
        requireAdmin(authentication);
        MembershipSummary result = jdbc.queryForObject("""
                SELECT COUNT(*) FILTER (WHERE g.grant_type = 'PRO') AS active_pro,
                       COUNT(*) FILTER (WHERE g.grant_type = 'TESTER') AS active_tester
                FROM feature_grants g
                JOIN app_users u ON u.id = g.user_id
                WHERE g.revoked_at IS NULL
                    AND g.expires_at > CURRENT_TIMESTAMP
                """, Map.of(), (rs, rowNum) -> new MembershipSummary(
                rs.getLong("active_pro"), rs.getLong("active_tester")));
        return ok(result, "Membership summary retrieved");
    }

    @GetMapping("/grant-audit")
    public ResponseEntity<ApiResponse<List<GrantAudit>>> grantAudit(
            Authentication authentication,
            @RequestParam(defaultValue = "50") int limit) {
        requireAdmin(authentication);
        if (limit < 1 || limit > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Limit must be between 1 and 100");
        }
        List<GrantAudit> result = jdbc.query("""
                SELECT id, actor_id, target_user_id, action_type,
                       grant_type, expires_at, created_at
                FROM admin_audit_logs
                ORDER BY id DESC
                LIMIT :limit
                """, Map.of("limit", limit),
                (rs, rowNum) -> new GrantAudit(rs.getLong("id"),
                        rs.getLong("actor_id"), rs.getLong("target_user_id"),
                        rs.getString("action_type"), rs.getString("grant_type"),
                        instant(rs, "expires_at"), instant(rs, "created_at")));
        return ok(result, "Grant audit retrieved");
    }

    private void requireAdmin(Authentication authentication) {
        if (authentication == null || !adminAuthorization.isSuperAdmin(authentication)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Super Admin access required");
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(T data, String message) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<T>builder().success(true).message(message).data(data).build());
    }
}
