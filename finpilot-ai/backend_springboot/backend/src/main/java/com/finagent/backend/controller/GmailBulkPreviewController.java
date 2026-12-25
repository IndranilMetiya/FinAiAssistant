package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.GmailBulkPreviewResponse;
import com.finagent.backend.service.GmailBulkPreviewService;

import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientException;

@Profile("local")
@RestController
@RequestMapping("/api/v1/gmail")
@RequiredArgsConstructor
public class GmailBulkPreviewController {

    private final GmailBulkPreviewService bulkPreviewService;

    @GetMapping("/bulk-preview")
    public ResponseEntity<ApiResponse<GmailBulkPreviewResponse>>
    preview(

            @RegisteredOAuth2AuthorizedClient("google")
            OAuth2AuthorizedClient authorizedClient,

            @AuthenticationPrincipal
            OidcUser user,

            @RequestParam(defaultValue = "10")
            int limit,

            @RequestParam(required = false)
            String pageToken) {

        if (limit < 1 || limit > 20) {

            return ResponseEntity.badRequest()
                    .body(ApiResponse
                            .<GmailBulkPreviewResponse>builder()
                            .success(false)
                            .message("Limit must be between 1 and 20")
                            .build());
        }

        try {

            String accessToken = authorizedClient
                    .getAccessToken()
                    .getTokenValue();

            GmailBulkPreviewResponse response =
                    bulkPreviewService.preview(
                            accessToken,
                            user,
                            limit,
                            pageToken
                    );

            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResponse
                            .<GmailBulkPreviewResponse>builder()
                            .success(true)
                            .message("Bulk preview completed")
                            .data(response)
                            .build());

        } catch (RestClientException ex) {

            return ResponseEntity.status(502)
                    .body(ApiResponse
                            .<GmailBulkPreviewResponse>builder()
                            .success(false)
                            .message("Unable to retrieve Gmail messages")
                            .build());
        }
    }
}