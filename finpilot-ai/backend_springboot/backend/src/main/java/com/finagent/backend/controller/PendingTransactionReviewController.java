package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.request.PendingTransactionEditRequest;
import com.finagent.backend.dto.response.PendingTransactionResponse;
import com.finagent.backend.dto.response.TransactionApprovalResponse;
import com.finagent.backend.service.PendingTransactionReviewService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Profile("local")
@RestController
@RequestMapping("/api/v1/pending-transactions")
@RequiredArgsConstructor
public class PendingTransactionReviewController {

    private final PendingTransactionReviewService reviewService;


    // 1. Get CSRF token
    @GetMapping("/csrf")
    public ResponseEntity<CsrfToken> csrf(CsrfToken token) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(token);
    }


    // 2. Create local test fixture
    @PostMapping("/review-test")
    public ResponseEntity<ApiResponse<PendingTransactionResponse>>
    createReviewTest(

            @RequestParam String scenario,

            @AuthenticationPrincipal OidcUser user) {

        PendingTransactionResponse response =
                reviewService.createReviewFixture(
                        scenario,
                        user
                );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse
                                .<PendingTransactionResponse>builder()
                                .success(true)
                                .message("Synthetic review transaction available")
                                .data(response)
                                .build()
                );
    }


    // 3. Edit pending transaction
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<PendingTransactionResponse>>
    editTransaction(

            @PathVariable Long id,

            @Valid @RequestBody
            PendingTransactionEditRequest request,

            @AuthenticationPrincipal OidcUser user) {

        PendingTransactionResponse response =
                reviewService.editTransaction(
                        id,
                        request,
                        user
                );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse
                                .<PendingTransactionResponse>builder()
                                .success(true)
                                .message("Transaction updated successfully")
                                .data(response)
                                .build()
                );
    }


    // 4. Approve pending transaction
    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResponse<TransactionApprovalResponse>>
    approveTransaction(

            @PathVariable Long id,

            @RequestParam Long version,

            @AuthenticationPrincipal OidcUser user) {

        TransactionApprovalResponse response =
                reviewService.approveTransaction(
                        id,
                        version,
                        user
                );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse
                                .<TransactionApprovalResponse>builder()
                                .success(true)
                                .message("Transaction approved successfully")
                                .data(response)
                                .build()
                );
    }


    // 5. Reject pending transaction
    @PostMapping("/{id}/reject")
    public ResponseEntity<ApiResponse<PendingTransactionResponse>>
    rejectTransaction(

            @PathVariable Long id,

            @RequestParam Long version,

            @AuthenticationPrincipal OidcUser user) {

        PendingTransactionResponse response =
                reviewService.rejectTransaction(
                        id,
                        version,
                        user
                );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse
                                .<PendingTransactionResponse>builder()
                                .success(true)
                                .message("Transaction rejected successfully")
                                .data(response)
                                .build()
                );
    }


    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> handleReviewException(
            ResponseStatusException exception) {

        return ResponseEntity
                .status(exception.getStatusCode())
                .body(
                        ApiResponse.<Void>builder()
                                .success(false)
                                .message(exception.getReason())
                                .build()
                );
    }


    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationException(
            MethodArgumentNotValidException exception) {

        String message = exception.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(error ->
                        error.getField() + ": " +
                                error.getDefaultMessage()
                )
                .findFirst()
                .orElse("Invalid transaction details");

        return ResponseEntity.badRequest()
                .body(
                        ApiResponse.<Void>builder()
                                .success(false)
                                .message(message)
                                .build()
                );
    }


    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDatabaseConflict() {

        return ResponseEntity.status(409)
                .body(
                        ApiResponse.<Void>builder()
                                .success(false)
                                .message("Database conflict. Review operation failed.")
                                .build()
                );
    }
}