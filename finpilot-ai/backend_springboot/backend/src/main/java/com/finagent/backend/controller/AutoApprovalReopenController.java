package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.service.SmartTransactionImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Profile("local")
@RestController
@RequestMapping("/api/v1/auto-approval")
@RequiredArgsConstructor
public class AutoApprovalReopenController {
    private final SmartTransactionImportService imports;

    @PostMapping("/reopen/{transactionId}")
    public ResponseEntity<ApiResponse<Boolean>> reopen(@PathVariable Long transactionId,
                                                       @AuthenticationPrincipal OidcUser principal) {
        if (principal == null || principal.getIdToken().getIssuer() == null || principal.getSubject() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google login required");
        }
        String ownerKey = principal.getIdToken().getIssuer() + "|" + principal.getSubject();
        imports.reopenAutoApproved(ownerKey, transactionId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<Boolean>builder().success(true)
                        .message("Transaction returned to manual review").data(true).build());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> error(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(ApiResponse.<Void>builder().success(false).message(e.getReason()).build());
    }
}
