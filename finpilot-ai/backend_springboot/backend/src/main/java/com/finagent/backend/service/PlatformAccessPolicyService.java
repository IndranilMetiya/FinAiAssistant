package com.finagent.backend.service;

import com.finagent.backend.dto.response.PlatformAccessPolicyResponse;
import com.finagent.backend.entity.AppUser;
import com.finagent.backend.repository.AppUserRepository;
import com.finagent.backend.security.AdminAuthorization;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;

@Service
@RequiredArgsConstructor
public class PlatformAccessPolicyService {

    private final JdbcTemplate jdbcTemplate;

    private final AdminAuthorization adminAuthorization;

    private final AppUserRepository appUserRepository;


    public enum AccessMode {

        OPEN_ACCESS,

        MEMBERSHIP_REQUIRED
    }


    public PlatformAccessPolicyResponse getPolicy() {

        return jdbcTemplate.queryForObject("""
                SELECT access_mode,
                       updated_by,
                       updated_at
                FROM platform_access_policy
                WHERE id = 1
                """,
                (rs, rowNum) ->
                        new PlatformAccessPolicyResponse(
                                rs.getString("access_mode"),
                                rs.getObject("updated_by", Long.class),
                                rs.getObject(
                                        "updated_at",
                                        OffsetDateTime.class
                                ).toInstant()
                        )
        );
    }


    @Transactional
    public PlatformAccessPolicyResponse updatePolicy(
            Authentication authentication,
            AccessMode newMode) {

        if (!adminAuthorization.isSuperAdmin(authentication) ||
                !(authentication.getPrincipal() instanceof OidcUser user)) {

            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Super Admin access required"
            );
        }

        String ownerKey =
                user.getIdToken().getIssuer().toString()
                        + "|" + user.getSubject();

        AppUser admin =
                appUserRepository.findByOwnerKey(ownerKey)
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Admin not found"
                                )
                        );

        String previousMode = jdbcTemplate.queryForObject("""
                SELECT access_mode
                FROM platform_access_policy
                WHERE id = 1
                FOR UPDATE
                """,
                String.class
        );

        if (newMode.name().equals(previousMode)) {
            return getPolicy();
        }

        jdbcTemplate.update("""
                UPDATE platform_access_policy
                SET access_mode = ?,
                    updated_by = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = 1
                """,
                newMode.name(),
                admin.getId()
        );

        jdbcTemplate.update("""
                INSERT INTO platform_access_audit (
                    actor_id,
                    previous_mode,
                    new_mode
                )
                VALUES (?, ?, ?)
                """,
                admin.getId(),
                previousMode,
                newMode.name()
        );

        return getPolicy();
    }
}