package com.finagent.backend.service;

import com.finagent.backend.dto.response.FeatureAccessResponse;
import com.finagent.backend.entity.AppUser;
import com.finagent.backend.entity.enums.UserRole;
import com.finagent.backend.repository.AppUserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;

@Service
@RequiredArgsConstructor
public class FeatureGrantService {

    private final JdbcTemplate jdbcTemplate;

    private final AppUserRepository appUserRepository;

    private final PlatformAccessPolicyService platformAccessPolicyService;


    public enum GrantType {
        PRO,
        TESTER
    }


    // Grant Pro or Tester membership

    @Transactional
    public FeatureAccessResponse grantAccess(
            OidcUser principal,
            Long userId,
            GrantType grantType,
            int durationDays) {

        AppUser admin = requireSuperAdmin(principal);

        if (durationDays < 1 || durationDays > 365) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Duration must be between 1 and 365 days"
            );
        }

        validateTargetUser(userId);

        jdbcTemplate.update("""
                INSERT INTO feature_grants (
                    user_id,
                    grant_type,
                    granted_by,
                    granted_at,
                    expires_at
                )
                VALUES (
                    ?,
                    ?,
                    ?,
                    CURRENT_TIMESTAMP,
                    CURRENT_TIMESTAMP + (? * INTERVAL '1 day')
                )
                ON CONFLICT (user_id)
                DO UPDATE SET
                    grant_type = EXCLUDED.grant_type,
                    granted_by = EXCLUDED.granted_by,
                    granted_at = EXCLUDED.granted_at,
                    expires_at = EXCLUDED.expires_at,
                    revoked_at = NULL,
                    revoked_by = NULL
                """,
                userId,
                grantType.name(),
                admin.getId(),
                durationDays
        );

        saveAuditLog(
                admin.getId(),
                userId,
                "GRANT"
        );

        return resolveAccess(userId);
    }


    // Revoke complimentary membership

    @Transactional
    public FeatureAccessResponse revokeAccess(
            OidcUser principal,
            Long userId) {

        AppUser admin = requireSuperAdmin(principal);

        validateTargetUser(userId);

        int updatedRows = jdbcTemplate.update("""
                UPDATE feature_grants
                SET revoked_at = CURRENT_TIMESTAMP,
                    revoked_by = ?
                WHERE user_id = ?
                AND revoked_at IS NULL
                """,
                admin.getId(),
                userId
        );

        if (updatedRows > 0) {

            saveAuditLog(
                    admin.getId(),
                    userId,
                    "REVOKE"
            );
        }

        return resolveAccess(userId);
    }


    // Get authenticated user's feature access

    @Transactional(readOnly = true)
    public FeatureAccessResponse getMyAccess(
            OidcUser principal) {

        AppUser user = requireAccount(principal);

        return resolveAccess(user.getId());
    }


    // Resolve effective membership and feature access

    private FeatureAccessResponse resolveAccess(Long userId) {

        String accessMode = platformAccessPolicyService
                .getPolicy()
                .accessMode();

        boolean openAccess =
                "OPEN_ACCESS".equals(accessMode);

        return jdbcTemplate.query("""
                SELECT grant_type, expires_at
                FROM feature_grants
                WHERE user_id = ?
                AND revoked_at IS NULL
                AND expires_at > CURRENT_TIMESTAMP
                """,
                        (rs, rowNum) -> {

                            String grantType =
                                    rs.getString("grant_type");

                            return new FeatureAccessResponse(
                                    userId,
                                    grantType,
                                    true,
                                    "TESTER".equals(grantType),
                                    rs.getObject(
                                            "expires_at",
                                            OffsetDateTime.class
                                    ).toInstant(),
                                    accessMode
                            );
                        },
                        userId
                ).stream()
                .findFirst()
                .orElseGet(() ->
                        new FeatureAccessResponse(
                                userId,
                                "FREE",
                                openAccess,
                                false,
                                null,
                                accessMode
                        )
                );
    }


    // Save administrative audit record

    private void saveAuditLog(
            Long actorId,
            Long targetUserId,
            String action) {

        jdbcTemplate.update("""
                INSERT INTO admin_audit_logs (
                    actor_id,
                    target_user_id,
                    action_type,
                    grant_type,
                    expires_at
                )
                SELECT ?, user_id, ?, grant_type, expires_at
                FROM feature_grants
                WHERE user_id = ?
                """,
                actorId,
                action,
                targetUserId
        );
    }


    // Validate authenticated user account

    private AppUser requireAccount(OidcUser principal) {

        if (principal == null ||
                principal.getIdToken().getIssuer() == null ||
                principal.getSubject() == null) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Authentication required"
            );
        }

        String ownerKey =
                principal.getIdToken().getIssuer().toString()
                        + "|" + principal.getSubject();

        return appUserRepository.findByOwnerKey(ownerKey)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "User account not found"
                        )
                );
    }


    // Validate Super Admin authorization

    private AppUser requireSuperAdmin(OidcUser principal) {

        AppUser user = requireAccount(principal);

        if (user.getRole() != UserRole.SUPER_ADMIN) {

            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Super Admin access required"
            );
        }

        return user;
    }


    // Validate target user

    private void validateTargetUser(Long userId) {

        if (userId == null ||
                !appUserRepository.existsById(userId)) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Target user not found"
            );
        }
    }
}