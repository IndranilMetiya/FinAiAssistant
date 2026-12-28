package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.request.LedgerEditRequest;
import com.finagent.backend.security.CurrentAccount;
import com.finagent.backend.service.LedgerService;
import com.finagent.backend.service.ReconciliationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Corrections to confirmed transactions, and decisions about possible duplicates. */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class LedgerController {
    private final LedgerService ledger;
    private final ReconciliationService reconciliation;
    private final CurrentAccount account;

    @PutMapping("/transactions/{id}")
    public ResponseEntity<ApiResponse<Boolean>> edit(@AuthenticationPrincipal OidcUser user, @PathVariable long id,
                                                     @Valid @RequestBody LedgerEditRequest request) {
        ledger.edit(account.ownerKey(user), id, request);
        return ok(true);
    }

    @DeleteMapping("/transactions/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@AuthenticationPrincipal OidcUser user, @PathVariable long id,
                                                       @RequestParam Long version) {
        ledger.delete(account.ownerKey(user), id, version);
        return ok(true);
    }

    @GetMapping("/reconciliation/pending")
    public ResponseEntity<ApiResponse<List<ReconciliationService.Review>>> pending(
            @AuthenticationPrincipal OidcUser user) {
        return ok(reconciliation.reviewDetails(account.ownerKey(user)));
    }

    @PostMapping("/reconciliation/pending/{id}/merge")
    public ResponseEntity<ApiResponse<Boolean>> merge(@AuthenticationPrincipal OidcUser user, @PathVariable long id,
                                                      @RequestParam Long version) {
        reconciliation.merge(account.ownerKey(user), id, version);
        return ok(true);
    }

    @PostMapping("/reconciliation/pending/{id}/keep-separate")
    public ResponseEntity<ApiResponse<Boolean>> keepSeparate(@AuthenticationPrincipal OidcUser user,
                                                             @PathVariable long id, @RequestParam Long version) {
        reconciliation.keepSeparate(account.ownerKey(user), id, version);
        return ok(true);
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<T>builder().success(true).message("Completed").data(data).build());
    }
}
