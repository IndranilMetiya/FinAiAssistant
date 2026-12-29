package com.finagent.backend.client;

import com.finagent.backend.dto.response.ExtractedTransactionResponse;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.HybridExtractionResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class AiServiceClient {

    public static final String SYNTHETIC_MESSAGE_ID = "test-010";

    private final RestClient restClient;


    public AiServiceClient(
            RestClient.Builder builder,

            @Value("${finpilot.ai-service.base-url}")
            String baseUrl,

            @Value("${finpilot.ai-service.read-timeout-ms:60000}")
            int readTimeout) {

        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(3000);
        factory.setReadTimeout(readTimeout);

        this.restClient = builder
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }


    public ExtractedTransactionResponse extractTransaction(
            GmailMessageDetailsResponse email) {

        ExtractedTransactionResponse response =
                restClient.post()
                        .uri("/api/v1/extract")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(email)
                        .retrieve()
                        .body(ExtractedTransactionResponse.class);

        if (response == null) {
            throw new RestClientException(
                    "Empty response from AI service"
            );
        }

        return response;
    }


    public HybridExtractionResponse extractHybridTestTransaction() {

        GmailMessageDetailsResponse email =
                new GmailMessageDetailsResponse(
                        SYNTHETIC_MESSAGE_ID,
                        "test-thread-010",
                        "alerts@bank.example",
                        "UPI payment successful",
                        "Sun, 20 Dec 2026 12:30:00 +0530",
                        """
                        INR 1250.00 was debited via UPI to SWIGGY
                        on December 20, 2026 at 12:30 PM IST.
                        Available balance INR 45000.00.
                        """
                );

        HybridExtractionResponse response =
                restClient.post()
                        .uri("/api/v1/extract/hybrid-test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(email)
                        .retrieve()
                        .body(HybridExtractionResponse.class);

        if (response == null) {
            throw new RestClientException(
                    "Empty hybrid response from AI service"
            );
        }

        return response;
    }
}