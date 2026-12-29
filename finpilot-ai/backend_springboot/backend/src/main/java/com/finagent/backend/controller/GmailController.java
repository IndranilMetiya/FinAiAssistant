package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.GmailMessageListResponse;
import com.finagent.backend.service.GmailService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import com.finagent.backend.client.AiServiceClient;
import com.finagent.backend.dto.response.ExtractedTransactionResponse;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;

import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

@RestController
@RequestMapping("/api/v1/gmail")
@RequiredArgsConstructor
public class GmailController {

    private final GmailService gmailService;
    private final AiServiceClient aiServiceClient;

    @GetMapping("/messages")
    public ApiResponse<GmailMessageListResponse> getMessages(
            @RegisteredOAuth2AuthorizedClient("google")
            OAuth2AuthorizedClient authorizedClient,

            @RequestParam(defaultValue = "5") int limit,

            @RequestParam(name = "q", required = false)
            String query,

            @RequestParam(required = false)
            String pageToken) {

        if (limit < 1 || limit > 500) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Limit must be between 1 and 500"
            );
        }

        String accessToken = authorizedClient
                .getAccessToken()
                .getTokenValue();

        GmailMessageListResponse response =
                gmailService.getMessages(
                        accessToken,
                        limit,
                        query,
                        pageToken
                );

        return ApiResponse.<GmailMessageListResponse>builder()
                .success(true)
                .message("Gmail messages retrieved successfully")
                .data(response)
                .build();
    }

    @GetMapping("/messages/{messageId}")
    public ApiResponse<GmailMessageDetailsResponse> getMessageDetails(
            @RegisteredOAuth2AuthorizedClient("google")
            OAuth2AuthorizedClient authorizedClient,

            @PathVariable String messageId) {

        String accessToken = authorizedClient
                .getAccessToken()
                .getTokenValue();

        GmailMessageDetailsResponse response =
                gmailService.getMessageDetails(
                        accessToken,
                        messageId
                );

        return ApiResponse
                .<GmailMessageDetailsResponse>builder()
                .success(true)
                .message("Email details retrieved successfully")
                .data(response)
                .build();
    }

    @GetMapping("/messages/{messageId}/transaction-preview")
    public ResponseEntity<ApiResponse<ExtractedTransactionResponse>>
    previewTransaction(

            @RegisteredOAuth2AuthorizedClient("google")
            OAuth2AuthorizedClient authorizedClient,

            @PathVariable String messageId) {

        String accessToken = authorizedClient
                .getAccessToken()
                .getTokenValue();

        GmailMessageDetailsResponse email =
                gmailService.getMessageDetails(
                        accessToken,
                        messageId
                );

        try {

            ExtractedTransactionResponse transaction =
                    aiServiceClient.extractTransaction(email);

            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResponse
                            .<ExtractedTransactionResponse>builder()
                            .success(true)
                            .message("Transaction extracted successfully")
                            .data(transaction)
                            .build());

        } catch (HttpClientErrorException.UnprocessableEntity ex) {

            return ResponseEntity.status(422)
                    .body(ApiResponse
                            .<ExtractedTransactionResponse>builder()
                            .success(false)
                            .message("Unsupported transaction email")
                            .build());

        } catch (RestClientException ex) {

            return ResponseEntity.status(502)
                    .body(ApiResponse
                            .<ExtractedTransactionResponse>builder()
                            .success(false)
                            .message("Transaction extraction service unavailable or returned an error")
                            .build());
        }
    }
}