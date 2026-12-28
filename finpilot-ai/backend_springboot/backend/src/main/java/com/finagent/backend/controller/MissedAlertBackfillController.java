package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.repository.AppUserRepository;
import com.finagent.backend.service.GmailBulkImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Explicit, bounded recovery of previously missed Gmail alerts.
 * Does not reset history or post expenses automatically.
 */
@Profile("local")
@RestController
@RequestMapping("/api/v1/intelligence")
@RequiredArgsConstructor
public class MissedAlertBackfillController {
    private final GmailBulkImportService imports;
    private final AppUserRepository users;

    public record RecoveryPage(int scanned, int importedForReview, int duplicates,
                               int unsupported, int failed, String nextPageToken,
                               boolean hasMore, boolean retryPage) {}

    @PostMapping("/missed-alerts")
    public ResponseEntity<ApiResponse<RecoveryPage>> recover(
            @AuthenticationPrincipal OidcUser principal,
            @RegisteredOAuth2AuthorizedClient("google") OAuth2AuthorizedClient client,
            @RequestParam(defaultValue="AXIS_CARD") String scope,
            @RequestParam(required=false) String pageToken) {
        if (principal == null || principal.getIdToken().getIssuer() == null
                || principal.getSubject() == null || principal.getSubject().isBlank()
                || client == null || client.getAccessToken() == null
                || !"google".equals(client.getClientRegistration().getRegistrationId())
                || !principal.getName().equals(client.getPrincipalName())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Reconnect Google");
        }
        if (!"AXIS_CARD".equals(scope) && !"ALL".equals(scope))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid recovery scope");
        if (pageToken != null && pageToken.length() > 2048)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid page token");
        String owner = principal.getIdToken().getIssuer() + "|" + principal.getSubject();
        users.findByOwnerKey(owner).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "User account not found"));
        var result = imports.findMissedForReview(client.getAccessToken().getTokenValue(), owner,
                10, pageToken, "AXIS_CARD".equals(scope));
        boolean retry = result.failed() > 0;
        // Retry a failed page safely; prior successfully imported IDs are deduplicated.
        String next = retry ? pageToken : result.nextPageToken();
        var data = new RecoveryPage(result.scanned(), result.importedForReview(),
                result.duplicates(), result.unsupported(), result.failed(), next,
                retry || (next != null && !next.isBlank()), retry);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<RecoveryPage>builder().success(true)
                        .message("Missed alert page checked; new candidates require review")
                        .data(data).build());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> error(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.<Void>builder().success(false).message(ex.getReason()).build());
    }
}
