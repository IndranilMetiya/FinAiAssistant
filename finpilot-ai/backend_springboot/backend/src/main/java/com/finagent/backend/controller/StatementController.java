package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.security.CurrentAccount;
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

    // The password travels in the request body, never in the URL.
    @PostMapping
    public ResponseEntity<ApiResponse<StatementImportService.Result>> upload(
            @AuthenticationPrincipal OidcUser user, @RequestPart("file") MultipartFile file,
            @RequestPart(value = "password", required = false) String password) throws IOException {
        var result = statements.importStatement(account.ownerKey(user), file.getBytes(), password);
        return ok(result.message(), result);
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<StatementImportService.Imported>>> list(@AuthenticationPrincipal OidcUser user) {
        return ok("Statements", statements.list(account.ownerKey(user)));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<T>builder().success(true).message(message).data(data).build());
    }
}
