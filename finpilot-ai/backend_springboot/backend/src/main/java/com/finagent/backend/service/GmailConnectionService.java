package com.finagent.backend.service;

import com.finagent.backend.dto.response.GmailSyncConnectionResponse;
import com.finagent.backend.entity.AppUser;
import com.finagent.backend.repository.AppUserRepository;
import com.finagent.backend.security.TokenEncryptionService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;

@Service
@RequiredArgsConstructor
public class GmailConnectionService {

    private static final String GMAIL_SCOPE =
            "https://www.googleapis.com/auth/gmail.readonly";

    private final JdbcTemplate jdbcTemplate;

    private final AppUserRepository appUserRepository;

    private final TokenEncryptionService tokenEncryptionService;


    // 1. Enable automatic synchronization

    @Transactional
    public GmailSyncConnectionResponse enableSync(
            OidcUser principal,
            OAuth2AuthorizedClient authorizedClient) {

        AppUser user = requireAccount(principal);

        if (authorizedClient == null
                || !"google".equals(
                authorizedClient.getClientRegistration()
                        .getRegistrationId())
                || !principal.getName().equals(
                authorizedClient.getPrincipalName())) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid Google connection"
            );
        }

        if (!authorizedClient.getAccessToken()
                .getScopes().contains(GMAIL_SCOPE)) {

            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Gmail read permission is required"
            );
        }

        if (authorizedClient.getRefreshToken() == null) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Reconnect Google to enable offline access"
            );
        }

        String refreshToken = authorizedClient
                .getRefreshToken()
                .getTokenValue();

        String encryptedToken =
                tokenEncryptionService.encrypt(
                        refreshToken,
                        user.getId()
                );

        jdbcTemplate.update("""
        INSERT INTO gmail_connections (
            user_id,
            refresh_token_ciphertext,
            enabled_at,
            updated_at,
            last_sync_status
        )
        VALUES (
            ?, ?,
            CURRENT_TIMESTAMP,
            CURRENT_TIMESTAMP,
            'NEVER_RUN'
        )
        ON CONFLICT (user_id)
        DO UPDATE SET
            refresh_token_ciphertext =
                EXCLUDED.refresh_token_ciphertext,
            enabled_at = CURRENT_TIMESTAMP,
            updated_at = CURRENT_TIMESTAMP,
            last_sync_status = 'NEVER_RUN',
            connection_version =
                EXCLUDED.connection_version
        """,
                user.getId(),
                encryptedToken
        );

        return resolveStatus(user.getId());
    }


    // 2. Get current synchronization status

    @Transactional(readOnly = true)
    public GmailSyncConnectionResponse getStatus(
            OidcUser principal) {

        AppUser user = requireAccount(principal);

        return resolveStatus(user.getId());
    }


    // 3. Disable automatic synchronization

    @Transactional
    public GmailSyncConnectionResponse disableSync(
            OidcUser principal) {

        AppUser user = requireAccount(principal);

        jdbcTemplate.update("""
                DELETE FROM gmail_connections
                WHERE user_id = ?
                """,
                user.getId()
        );

        return new GmailSyncConnectionResponse(
                false,
                null,
                null
        );
    }


    // 4. Resolve synchronization status

    private GmailSyncConnectionResponse resolveStatus(
            Long userId) {

        return jdbcTemplate.query("""
                SELECT enabled_at, last_sync_at
                FROM gmail_connections
                WHERE user_id = ?
                """,
                        (rs, rowNum) ->
                                new GmailSyncConnectionResponse(
                                        true,
                                        rs.getObject(
                                                "enabled_at",
                                                OffsetDateTime.class
                                        ),
                                        rs.getObject(
                                                "last_sync_at",
                                                OffsetDateTime.class
                                        )
                                ),
                        userId
                )
                .stream()
                .findFirst()
                .orElseGet(() ->
                        new GmailSyncConnectionResponse(
                                false,
                                null,
                                null
                        )
                );
    }


    // 5. Identify the authenticated FinPilot user

    private AppUser requireAccount(OidcUser principal) {

        if (principal == null
                || principal.getIdToken().getIssuer() == null
                || principal.getSubject() == null
                || principal.getSubject().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Google authentication required"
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
}