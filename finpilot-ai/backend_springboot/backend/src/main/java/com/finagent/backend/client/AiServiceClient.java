package com.finagent.backend.client;

import com.finagent.backend.dto.response.ExtractedTransactionResponse;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class AiServiceClient {

    private final RestClient restClient;

    public AiServiceClient(
            RestClient.Builder builder,
            @Value("${finpilot.ai-service.base-url}")
            String baseUrl) {

        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(3000);
        factory.setReadTimeout(10000);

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
                    "Empty response from AI service");
        }

        return response;
    }
}