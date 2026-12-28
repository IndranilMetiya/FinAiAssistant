package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.repository.AppUserRepository;
import com.finagent.backend.service.CommunityMerchantService;
import com.finagent.backend.service.MerchantLearningService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

// Same local profile and OIDC ownership pattern as the existing intelligence API.
@Profile("local")
@RestController
@RequestMapping("/api/v1/intelligence/community")
@RequiredArgsConstructor
public class CommunityMerchantController {
    private final CommunityMerchantService community;
    private final MerchantLearningService learning;
    private final AppUserRepository users;

    public record ConsentRequest(Boolean optedIn) {}
    public record ConfirmationRequest(Long version) {}

    @GetMapping("/settings")
    public ResponseEntity<ApiResponse<CommunityMerchantService.Settings>> settings(
            @AuthenticationPrincipal OidcUser principal) {
        return ok(community.settings(owner(principal)));
    }

    @PostMapping("/settings")
    public ResponseEntity<ApiResponse<CommunityMerchantService.Settings>> settings(
            @AuthenticationPrincipal OidcUser principal,@RequestBody ConsentRequest request) {
        String owner=owner(principal);
        if(request==null||request.optedIn()==null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose whether to participate");
        return ok(community.saveSettings(owner,request.optedIn()));
    }

    @GetMapping("/suggestion")
    public ResponseEntity<ApiResponse<MerchantLearningService.CategoryResolution>> suggestion(
            @AuthenticationPrincipal OidcUser principal,
            @RequestParam String merchant,@RequestParam String paymentMethod) {
        String owner=owner(principal);
        if(merchant.isBlank()||merchant.length()>255
                || !Set.of("CREDIT_CARD","DEBIT_CARD","CARD","UPI","OTHER").contains(paymentMethod))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Enter a merchant and payment method");
        return ok(learning.resolve(owner,merchant,"UNCATEGORIZED",paymentMethod));
    }

    @GetMapping("/candidates")
    public ResponseEntity<ApiResponse<List<CommunityMerchantService.Candidate>>> candidates(
            @AuthenticationPrincipal OidcUser principal) {
        return ok(community.candidates(owner(principal)));
    }

    @PostMapping("/confirm/{id}")
    public ResponseEntity<ApiResponse<Boolean>> confirm(
            @AuthenticationPrincipal OidcUser principal,@PathVariable long id,
            @RequestBody ConfirmationRequest request) {
        String owner=owner(principal);
        if(id<1||request==null||request.version()==null||request.version()<0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid transaction/version");
        return ok(community.confirm(owner,id,request.version()));
    }

    @PostMapping("/apply-pending")
    public ResponseEntity<ApiResponse<Integer>> applyPending(@AuthenticationPrincipal OidcUser principal) {
        return ok(learning.applySharedPending(owner(principal)));
    }

    private String owner(OidcUser principal) {
        if(principal==null||principal.getIdToken()==null||principal.getIdToken().getIssuer()==null
                ||principal.getSubject()==null||principal.getSubject().isBlank())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Google login required");
        String key=principal.getIdToken().getIssuer()+"|"+principal.getSubject();
        users.findByOwnerKey(key).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"User account not found"));
        return key;
    }

    private <T> ResponseEntity<ApiResponse<T>> ok(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<T>builder().success(true).message("Completed").data(value).build());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> failure(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.<Void>builder().success(false).message(ex.getReason()).build());
    }
}
