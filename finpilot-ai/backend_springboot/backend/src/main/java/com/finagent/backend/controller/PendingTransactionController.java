package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.PendingTransactionResponse;
import com.finagent.backend.service.PendingTransactionService;

import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientException;

import java.util.List;

@Profile("local")
@RestController
@RequestMapping("/api/v1/pending-transactions")
@RequiredArgsConstructor
public class PendingTransactionController {

    private final PendingTransactionService pendingTransactionService;


    // 1. Create synthetic pending transaction
    @PostMapping("/test")
    public ResponseEntity<ApiResponse<PendingTransactionResponse>>
    createTestTransaction() {

        try {

            PendingTransactionResponse response =
                    pendingTransactionService
                            .createSyntheticPendingTransaction();

            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            ApiResponse
                                    .<PendingTransactionResponse>builder()
                                    .success(true)
                                    .message("Pending transaction available")
                                    .data(response)
                                    .build()
                    );

        } catch (IllegalArgumentException exception) {

            return ResponseEntity.status(422)
                    .body(
                            ApiResponse
                                    .<PendingTransactionResponse>builder()
                                    .success(false)
                                    .message(exception.getMessage())
                                    .build()
                    );

        } catch (RestClientException exception) {

            return ResponseEntity.status(502)
                    .body(
                            ApiResponse
                                    .<PendingTransactionResponse>builder()
                                    .success(false)
                                    .message("AI service unavailable")
                                    .build()
                    );
        }
    }


    // 2. Get all pending transactions
    @GetMapping
    public ResponseEntity<ApiResponse<List<PendingTransactionResponse>>>
    getPendingTransactions() {

        List<PendingTransactionResponse> response =
                pendingTransactionService.getPendingTransactions();

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse
                                .<List<PendingTransactionResponse>>builder()
                                .success(true)
                                .message("Pending transactions retrieved")
                                .data(response)
                                .build()
                );
    }
}