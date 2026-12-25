package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.GmailBulkImportResponse;
import com.finagent.backend.service.GmailBulkImportService;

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
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.HtmlUtils;

@Profile("local")
@RestController
@RequestMapping("/api/v1/gmail")
@RequiredArgsConstructor
public class GmailBulkImportController {

    private final GmailBulkImportService bulkImportService;


    @PostMapping("/bulk-import")
    public ResponseEntity<ApiResponse<GmailBulkImportResponse>>
    importTransactions(

            @RegisteredOAuth2AuthorizedClient("google")
            OAuth2AuthorizedClient authorizedClient,

            @AuthenticationPrincipal OidcUser user,

            @RequestParam(defaultValue = "10")
            int limit,

            @RequestParam(required = false)
            String pageToken) {

        if (limit < 1 || limit > 20) {

            return ResponseEntity.badRequest()
                    .body(ApiResponse
                            .<GmailBulkImportResponse>builder()
                            .success(false)
                            .message("Limit must be between 1 and 20")
                            .build());
        }

        if (user == null ||
                user.getIdToken().getIssuer() == null ||
                user.getSubject() == null) {

            return ResponseEntity.status(401)
                    .body(ApiResponse
                            .<GmailBulkImportResponse>builder()
                            .success(false)
                            .message("Google login required")
                            .build());
        }

        String ownerKey =
                user.getIdToken().getIssuer().toString()
                        + "|" + user.getSubject();

        String accessToken = authorizedClient
                .getAccessToken()
                .getTokenValue();

        try {

            GmailBulkImportResponse response =
                    bulkImportService.importTransactions(
                            accessToken,
                            ownerKey,
                            limit,
                            pageToken
                    );

            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResponse
                            .<GmailBulkImportResponse>builder()
                            .success(true)
                            .message("Bulk import completed")
                            .data(response)
                            .build());

        } catch (RestClientException ex) {

            return ResponseEntity.status(502)
                    .body(ApiResponse
                            .<GmailBulkImportResponse>builder()
                            .success(false)
                            .message("Gmail retrieval failed")
                            .build());
        }
    }


    @GetMapping(
            value = "/test/bulk-import",
            produces = MediaType.TEXT_HTML_VALUE
    )
    public ResponseEntity<String> importForm(
            CsrfToken csrfToken) {

        String html = """
                <!DOCTYPE html>
                <html>
                <head>
                    <title>FinPilot Bulk Import</title>
                </head>
                <body>

                    <h1>FinPilot Gmail Import</h1>

                    <form method="post"
                          action="/api/v1/gmail/bulk-import">

                        <input type="hidden"
                               name="%s"
                               value="%s">

                        <label>Number of emails:</label>

                        <input type="number"
                               name="limit"
                               value="5"
                               min="1"
                               max="20"
                               required>

                        <br><br>

                        <label>Page token (optional):</label>

                        <input type="text"
                               name="pageToken">

                        <br><br>

                        <button type="submit">
                            Import Transactions
                        </button>

                    </form>

                </body>
                </html>
                """.formatted(
                HtmlUtils.htmlEscape(
                        csrfToken.getParameterName()
                ),
                HtmlUtils.htmlEscape(
                        csrfToken.getToken()
                )
        );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_HTML)
                .body(html);
    }
}