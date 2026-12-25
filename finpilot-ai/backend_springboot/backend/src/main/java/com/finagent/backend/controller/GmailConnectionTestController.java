package com.finagent.backend.controller;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/gmail/test")
@Profile("local")
public class GmailConnectionTestController {

    @GetMapping("/connection")
    public ResponseEntity<Map<String, Object>> checkConnection(

            @RegisteredOAuth2AuthorizedClient("google")
            OAuth2AuthorizedClient authorizedClient
    ) {

        boolean refreshTokenAvailable =
                authorizedClient.getRefreshToken() != null;

        boolean gmailReadPermission =
                authorizedClient.getAccessToken()
                        .getScopes()
                        .contains(
                                "https://www.googleapis.com/auth/gmail.readonly"
                        );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Map.of(
                        "connected", true,
                        "refreshTokenAvailable",
                        refreshTokenAvailable,
                        "gmailReadPermission",
                        gmailReadPermission,
                        "offlineAuthorizationAvailable",
                        refreshTokenAvailable && gmailReadPermission
                ));
    }
}