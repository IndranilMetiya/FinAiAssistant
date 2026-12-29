package com.finagent.backend.security;

import com.finagent.backend.entity.AppUser;
import com.finagent.backend.entity.enums.UserRole;
import com.finagent.backend.repository.AppUserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
@RequiredArgsConstructor
public class AdminAuthorization {

    private final AppUserRepository appUserRepository;

    public boolean isSuperAdmin(Authentication authentication) {
        return account(authentication)
                .map(user -> user.getRole() == UserRole.SUPER_ADMIN)
                .orElse(false);
    }

    public boolean hasGmailAccess(Authentication authentication) {
        return account(authentication)
                .map(AppUser::hasGmailAccess)
                .orElse(false);
    }

    private Optional<AppUser> account(Authentication authentication) {

        if (authentication == null ||
                !authentication.isAuthenticated()) {

            return Optional.empty();
        }

        if (!(authentication.getPrincipal() instanceof OidcUser user)) {
            return Optional.empty();
        }

        if (user.getIdToken().getIssuer() == null ||
                user.getSubject() == null) {
            return Optional.empty();
        }

        String ownerKey =
                user.getIdToken().getIssuer().toString()
                        + "|" + user.getSubject();

        return appUserRepository.findByOwnerKey(ownerKey);
    }
}
