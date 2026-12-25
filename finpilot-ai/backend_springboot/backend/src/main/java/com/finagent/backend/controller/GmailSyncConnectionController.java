package com.finagent.backend.controller;

import com.finagent.backend.dto.response.GmailSyncConnectionResponse;
import com.finagent.backend.service.GmailConnectionService;

import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;

@RestController
@RequestMapping("/api/v1/gmail")
@RequiredArgsConstructor
@Profile("local")
public class GmailSyncConnectionController {

    private final GmailConnectionService
            gmailConnectionService;


    @GetMapping("/sync-connection")
    public ResponseEntity<GmailSyncConnectionResponse>
    getStatus(
            @AuthenticationPrincipal OidcUser principal) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        gmailConnectionService
                                .getStatus(principal)
                );
    }


    @PostMapping("/sync-connection/enable")
    public ResponseEntity<GmailSyncConnectionResponse>
    enableSync(

            @AuthenticationPrincipal OidcUser principal,

            @RegisteredOAuth2AuthorizedClient("google")
            OAuth2AuthorizedClient authorizedClient) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        gmailConnectionService.enableSync(
                                principal,
                                authorizedClient
                        )
                );
    }


    @PostMapping("/sync-connection/disable")
    public ResponseEntity<GmailSyncConnectionResponse>
    disableSync(
            @AuthenticationPrincipal OidcUser principal) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        gmailConnectionService
                                .disableSync(principal)
                );
    }


    // Temporary browser testing page

    @GetMapping(
            value = "/test/sync-connection",
            produces = MediaType.TEXT_HTML_VALUE
    )
    public ResponseEntity<String> testPage(CsrfToken csrf) {

        String csrfInput = """
                <input type="hidden" name="%s" value="%s">
                """.formatted(
                HtmlUtils.htmlEscape(csrf.getParameterName()),
                HtmlUtils.htmlEscape(csrf.getToken())
        );

        String html = """
                <!DOCTYPE html>
                <html>
                <head>
                    <title>FinPilot Gmail Sync</title>
                </head>
                <body>

                    <h1>FinPilot - Gmail Synchronization</h1>

                    <p>
                        Allow FinPilot to check supported
                        transaction emails in the background.
                    </p>

                    <form method="POST"
                    action="/api/v1/gmail/sync-connection/enable">
                        %s
                        <button type="submit">
                            Enable Automatic Sync
                        </button>
                    </form>

                    <br>

                    <form method="POST"
                    action="/api/v1/gmail/sync-connection/disable">
                        %s
                        <button type="submit">
                            Disable Automatic Sync
                        </button>
                    </form>

                    <br>

                    <a href="/api/v1/gmail/sync-connection">
                        Check Sync Status
                    </a>

                    <br><br>

                    <a href="/oauth2/authorization/google?reconnect=true">
                        Reconnect Google
                    </a>

                </body>
                </html>
                """.formatted(csrfInput, csrfInput);

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_HTML)
                .body(html);
    }
}