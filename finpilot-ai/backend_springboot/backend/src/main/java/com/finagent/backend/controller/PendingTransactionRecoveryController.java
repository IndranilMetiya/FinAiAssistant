package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.PendingTransactionRecoveryResponse;
import com.finagent.backend.service.PendingTransactionRecoveryService;

import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Profile("local")
@RestController
@RequestMapping("/api/v1/pending-transactions")
@RequiredArgsConstructor
public class PendingTransactionRecoveryController {

    private final PendingTransactionRecoveryService recoveryService;


    @PostMapping("/recover")
    public ResponseEntity<ApiResponse<PendingTransactionRecoveryResponse>>
    recoverTransactions(

            @AuthenticationPrincipal
            OidcUser principal,

            @RegisteredOAuth2AuthorizedClient("google")
            OAuth2AuthorizedClient authorizedClient,

            @RequestParam(defaultValue = "0")
            long afterId,

            @RequestParam(defaultValue = "20")
            int limit) {

        PendingTransactionRecoveryResponse response =
                recoveryService.recover(
                        principal,
                        authorizedClient,
                        afterId,
                        limit
                );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse
                                .<PendingTransactionRecoveryResponse>builder()
                                .success(true)
                                .message("Transaction recovery batch completed")
                                .data(response)
                                .build()
                );
    }


    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> handleRecoveryError(
            ResponseStatusException exception) {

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