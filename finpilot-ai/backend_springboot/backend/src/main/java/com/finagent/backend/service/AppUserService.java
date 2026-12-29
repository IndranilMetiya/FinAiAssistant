package com.finagent.backend.service;

import com.finagent.backend.entity.AppUser;
import com.finagent.backend.repository.AppUserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class AppUserService {

    private final AppUserRepository appUserRepository;

    @Transactional
    public AppUser registerOrUpdateUser(OidcUser user) {

        if (user == null ||
                user.getIdToken().getIssuer() == null ||
                user.getSubject() == null ||
                user.getEmail() == null) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid authenticated user"
            );
        }

        String ownerKey =
                user.getIdToken().getIssuer().toString()
                        + "|" + user.getSubject();

        appUserRepository.upsertUser(
                ownerKey,
                user.getEmail(),
                user.getFullName(),
                user.getPicture()
        );

        return appUserRepository
                .findByOwnerKey(ownerKey)
                .orElseThrow(() ->
                        new IllegalStateException(
                                "Unable to register user"
                        )
                );
    }
}