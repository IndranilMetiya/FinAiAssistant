package com.finagent.backend.controller;

import com.finagent.backend.client.AiServiceClient;
import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.service.TransactionCandidateMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientException;

@Profile("local")
@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
public class AiTestController {

    private final AiServiceClient aiServiceClient;

    private final TransactionCandidateMapper transactionCandidateMapper;


    // 1. Existing hybrid extraction test
    @GetMapping("/hybrid-test")
    public ResponseEntity<ApiResponse<HybridExtractionResponse>>
    testHybridExtraction() {

        try {

            HybridExtractionResponse response =
                    aiServiceClient.extractHybridTestTransaction();

            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            ApiResponse
                                    .<HybridExtractionResponse>builder()
                                    .success(true)
                                    .message("Hybrid extraction completed")
                                    .data(response)
                                    .build()
                    );

        } catch (RestClientException exception) {

            return ResponseEntity.status(502)
                    .cacheControl(CacheControl.noStore())
                    .body(
                            ApiResponse
                                    .<HybridExtractionResponse>builder()
                                    .success(false)
                                    .message("Hybrid extraction service unavailable")
                                    .build()
                    );
        }
    }


    // 2. New normalized transaction test
    @GetMapping("/normalized-test")
    public ResponseEntity<ApiResponse<TransactionCandidateResponse>>
    testNormalizedTransaction() {

        try {

            HybridExtractionResponse extraction =
                    aiServiceClient.extractHybridTestTransaction();

            TransactionCandidateResponse candidate =
                    transactionCandidateMapper.normalize(
                            extraction,
                            AiServiceClient.SYNTHETIC_MESSAGE_ID
                    );

            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            ApiResponse
                                    .<TransactionCandidateResponse>builder()
                                    .success(true)
                                    .message("Transaction normalized successfully")
                                    .data(candidate)
                                    .build()
                    );

        } catch (IllegalArgumentException exception) {

            return ResponseEntity.status(422)
                    .cacheControl(CacheControl.noStore())
                    .body(
                            ApiResponse
                                    .<TransactionCandidateResponse>builder()
                                    .success(false)
                                    .message(exception.getMessage())
                                    .build()
                    );

        } catch (RestClientException exception) {

            return ResponseEntity.status(502)
                    .cacheControl(CacheControl.noStore())
                    .body(
                            ApiResponse
                                    .<TransactionCandidateResponse>builder()
                                    .success(false)
                                    .message("Hybrid extraction service unavailable")
                                    .build()
                    );
        }
    }
}