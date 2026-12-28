package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.service.AutoApprovalService;

import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Profile("local")
@RestController
@RequestMapping("/api/v1/auto-approval")
@RequiredArgsConstructor
public class AutoApprovalController {

    private final AutoApprovalService autoApprovalService;


    // 1. Get current approval settings

    @GetMapping("/settings")
    public ResponseEntity<
            ApiResponse<AutoApprovalService.Settings>>
    getSettings(
            @AuthenticationPrincipal OidcUser user) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse
                                .<AutoApprovalService.Settings>builder()
                                .success(true)
                                .message("Approval settings retrieved")
                                .data(
                                        autoApprovalService
                                                .getSettings(user)
                                )
                                .build()
                );
    }


    // 2. Update approval settings

    @PostMapping("/settings")
    public ResponseEntity<
            ApiResponse<AutoApprovalService.Settings>>
    saveSettings(

            @AuthenticationPrincipal OidcUser user,

            @RequestParam("mode")
            String mode,

            @RequestParam("maxAmount")
            String maxAmount) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse
                                .<AutoApprovalService.Settings>builder()
                                .success(true)
                                .message("Approval settings saved")
                                .data(
                                        autoApprovalService.saveSettings(
                                                user,
                                                mode,
                                                maxAmount
                                        )
                                )
                                .build()
                );
    }


    @PostMapping("/known-merchants")
    public ResponseEntity<ApiResponse<AutoApprovalService.Settings>> knownMerchants(
            @AuthenticationPrincipal OidcUser user, @RequestParam boolean enabled) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.<AutoApprovalService.Settings>builder()
                        .success(true)
                        .message("Approval settings saved")
                        .data(autoApprovalService.trustKnownMerchants(user, enabled))
                        .build());
    }


    // 3. Preview approval eligibility

    @GetMapping("/preview")
    public ResponseEntity<
            ApiResponse<AutoApprovalService.Preview>>
    preview(
            @AuthenticationPrincipal OidcUser user) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse
                                .<AutoApprovalService.Preview>builder()
                                .success(true)
                                .message("Approval preview completed")
                                .data(
                                        autoApprovalService.preview(user)
                                )
                                .build()
                );
    }


    // 4. Handle business validation errors

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>>
    handleException(ResponseStatusException exception) {

        return ResponseEntity
                .status(exception.getStatusCode())
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse.<Void>builder()
                                .success(false)
                                .message(exception.getReason())
                                .build()
                );
    }
}