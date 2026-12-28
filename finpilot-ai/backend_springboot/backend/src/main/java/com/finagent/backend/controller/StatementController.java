package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.security.CurrentAccount;
import com.finagent.backend.service.GmailSyncService;
import com.finagent.backend.service.StatementEmailService;
import com.finagent.backend.service.StatementImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/v1/statements")
@RequiredArgsConstructor
public class StatementController {
    private final StatementImportService statements;
    private final CurrentAccount account;
    private final StatementEmailService emails;
    private final GmailSyncService gmail;

    public record Retry(String password, boolean remember) {
        @Override public String toString() { return "Retry[REDACTED]"; }
    }

    // The password travels in the request body, never in the URL.
    @PostMapping
    public ResponseEntity<ApiResponse<StatementImportService.Result>> upload(
            @AuthenticationPrincipal OidcUser user, @RequestPart("file") MultipartFile file,
            @RequestPart(value = "password", required = false) String password,
            @RequestParam(defaultValue = "false") boolean remember) throws IOException {
        var result = statements.upload(account.ownerKey(user), file.getBytes(), password, remember);
        return ok(result.message(), result);
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<StatementImportService.Imported>>> list(@AuthenticationPrincipal OidcUser user) {
        return ok("Statements", statements.list(account.ownerKey(user)));
    }

    /** Statements found in Gmail that could not be read. */
    @GetMapping("/emails")
    public ResponseEntity<ApiResponse<List<StatementEmailService.Alert>>> alerts(@AuthenticationPrincipal OidcUser user) {
        return ok("Statements that need attention", emails.alerts(account.ownerKey(user)));
    }

    @PostMapping("/emails/{id}/retry")
    public ResponseEntity<ApiResponse<StatementImportService.Result>> retry(
            @AuthenticationPrincipal OidcUser user, @PathVariable long id, @RequestBody Retry body) {
        String owner = account.ownerKey(user);
        var result = gmail.withAccess(owner, token -> emails.retry(owner, token, id, body.password(), body.remember()));
        return ok(result.message(), result);
    }

    @PostMapping("/emails/{id}/dismiss")
    public ResponseEntity<ApiResponse<Boolean>> dismiss(@AuthenticationPrincipal OidcUser user, @PathVariable long id) {
        emails.dismiss(account.ownerKey(user), id);
        return ok("Dismissed", true);
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<T>builder().success(true).message(message).data(data).build());
    }
}
