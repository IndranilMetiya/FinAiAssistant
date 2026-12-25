package com.finagent.backend.controller;

import com.finagent.backend.dto.response.GmailSyncRunResponse;
import com.finagent.backend.service.GmailSyncService;

import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;

@RestController
@RequestMapping("/api/v1/gmail")
@RequiredArgsConstructor
@Profile("local")
public class GmailSyncTestController {

    private final GmailSyncService gmailSyncService;


    @PostMapping("/sync-now")
    public ResponseEntity<GmailSyncRunResponse> syncNow(
            @AuthenticationPrincipal OidcUser principal) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        gmailSyncService.syncCurrentUser(
                                principal
                        )
                );
    }


    @GetMapping(
            value = "/test/sync-now",
            produces = MediaType.TEXT_HTML_VALUE
    )
    public ResponseEntity<String> testPage(CsrfToken csrf) {

        String html = """
                <!DOCTYPE html>
                <html>
                <head>
                    <title>FinPilot Sync Now</title>
                </head>
                <body>
                    <h1>FinPilot - Manual Gmail Sync</h1>

                    <p>
                        Synchronize supported transaction emails
                        using stored Google authorization.
                    </p>

                    <form method="POST"
                          action="/api/v1/gmail/sync-now">

                        <input type="hidden"
                               name="%s"
                               value="%s">

                        <button type="submit">
                            Sync Now
                        </button>
                    </form>
                </body>
                </html>
                """.formatted(
                HtmlUtils.htmlEscape(csrf.getParameterName()),
                HtmlUtils.htmlEscape(csrf.getToken())
        );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_HTML)
                .body(html);
    }
}