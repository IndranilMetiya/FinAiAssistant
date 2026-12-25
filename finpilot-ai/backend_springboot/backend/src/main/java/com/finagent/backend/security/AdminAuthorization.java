package com.finagent.backend.security;

import com.finagent.backend.entity.enums.UserRole;
import com.finagent.backend.repository.AppUserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AdminAuthorization {

    private final AppUserRepository appUserRepository;

    public boolean isSuperAdmin(Authentication authentication) {

        if (authentication == null ||
                !authentication.isAuthenticated()) {

            return false;
        }

        if (!(authentication.getPrincipal() instanceof OidcUser user)) {
            return false;
        }

        if (user.getIdToken().getIssuer() == null ||
                user.getSubject() == null) {
            return false;
        }

        String ownerKey =
                user.getIdToken().getIssuer().toString()
                        + "|" + user.getSubject();

        return appUserRepository.findByOwnerKey(ownerKey)
                .map(appUser ->
                        appUser.getRole() == UserRole.SUPER_ADMIN)
                .orElse(false);
    }
}