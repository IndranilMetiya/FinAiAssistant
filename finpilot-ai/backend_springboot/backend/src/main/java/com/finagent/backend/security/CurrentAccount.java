package com.finagent.backend.security;

import com.finagent.backend.repository.AppUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Resolves the signed-in Google user to the key that owns their data. */
@Component
@RequiredArgsConstructor
public class CurrentAccount {
    private final AppUserRepository users;

    public String ownerKey(OidcUser principal) {
        if (principal == null || principal.getIdToken() == null || principal.getIdToken().getIssuer() == null
                || principal.getSubject() == null || principal.getSubject().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google login required");
        }
        String key = principal.getIdToken().getIssuer() + "|" + principal.getSubject();
        users.findByOwnerKey(key).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "User account not found"));
        return key;
    }
}
