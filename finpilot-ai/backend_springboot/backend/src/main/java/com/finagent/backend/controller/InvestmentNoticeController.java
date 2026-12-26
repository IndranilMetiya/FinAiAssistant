package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.service.GmailService;
import com.finagent.backend.service.InvestmentNoticeService;
import com.finagent.backend.repository.AppUserRepository;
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

@Profile("local")
@RestController
@RequestMapping("/api/v1/investment-notices")
@RequiredArgsConstructor
public class InvestmentNoticeController {
    private final GmailService gmailService;
    private final InvestmentNoticeService notices;
    private final AppUserRepository users;

    // Scan one page only. This endpoint never creates a ledger transaction or touches the sync checkpoint.
    @PostMapping("/backfill")
    public ResponseEntity<ApiResponse<BackfillResponse>> backfill(
            @AuthenticationPrincipal OidcUser principal,
            @RegisteredOAuth2AuthorizedClient("google") OAuth2AuthorizedClient client,
            @RequestParam(required = false) String pageToken) {
        if (principal == null || principal.getIdToken().getIssuer() == null || principal.getSubject() == null
                || client == null || !"google".equals(client.getClientRegistration().getRegistrationId())
                || !principal.getName().equals(client.getPrincipalName())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google connection required");
        }
        if (pageToken != null && pageToken.length() > 2048) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid page token");
        }
        String ownerKey = principal.getIdToken().getIssuer() + "|" + principal.getSubject();
        users.findByOwnerKey(ownerKey).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "User account not found"));
        String accessToken = client.getAccessToken().getTokenValue();
        var page = gmailService.getMessages(accessToken, 20,
                "{subject:SIP subject:\"mutual fund\" subject:redemption subject:allotment} -in:sent newer_than:90d",
                pageToken);
        if (page == null) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Gmail response unavailable");

        int scanned = 0, captured = 0, duplicates = 0, skipped = 0, failed = 0;
        if (page.messages() != null) for (var message : page.messages()) {
            scanned++;
            try {
                if (message == null || message.id() == null || message.id().isBlank()) { failed++; continue; }
                if (notices.alreadyCaptured(ownerKey, message.id())) { duplicates++; continue; }
                var email = gmailService.getMessageDetails(accessToken, message.id());
                if (email == null || !message.id().equals(email.id())) { failed++; continue; }
                var notice = notices.classify(email);
                if (notice == null) { skipped++; continue; }
                if (notices.capture(ownerKey, email, notice)) captured++;
                else duplicates++;
            } catch (RuntimeException exception) {
                failed++;
            }
        }
        // Retrying a partial page is idempotent. Do not silently advance over failures.
        var result = new BackfillResponse(scanned, captured, duplicates, skipped, failed,
                failed > 0 ? pageToken : page.nextPageToken(), failed > 0);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<BackfillResponse>builder().success(true)
                        .message("Investment notice page checked").data(result).build());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> error(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.<Void>builder().success(false).message(e.getReason()).build());
    }

    public record BackfillResponse(int scanned, int captured, int duplicates, int skipped,
                                   int failed, String nextPageToken, boolean retryPage) {}
}
