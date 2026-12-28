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

import java.util.HashMap;
import java.util.Map;

@Component
public class RuleOnlyAiClient {

    private final RestClient restClient;

    public RuleOnlyAiClient(
            RestClient.Builder builder,
            @Value("${finpilot.ai-service.base-url}") String baseUrl) {

        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(3000);
        factory.setReadTimeout(10000);

        this.restClient = builder.clone()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }


    public ExtractedTransactionResponse extractTransaction(
            GmailMessageDetailsResponse email) {

        ExtractedTransactionResponse response =
                restClient.post()
                        .uri("/api/v1/extract/rule-only")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(email)
                        .retrieve()
                        .body(ExtractedTransactionResponse.class);

        if (response == null) {
            throw new RestClientException(
                    "Empty response from extraction service"
            );
        }

        return response;
    }


    public HybridExtractionResponse extractRuleCandidate(
            GmailMessageDetailsResponse email) {

        HybridExtractionResponse response =
                restClient.post()
                        .uri("/api/v1/extract/rule-candidate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(email)
                        .retrieve()
                        .body(HybridExtractionResponse.class);

        if (response == null) {
            throw new RestClientException(
                    "Empty candidate extraction response"
            );
        }

        return response;
    }


    public HybridExtractionResponse extractSmsCandidate(
            String id, String sender, String body, Long receivedAtEpochMillis) {

        Map<String, Object> request = new HashMap<>();
        request.put("id", id);
        request.put("sender", sender);
        request.put("body", body);
        request.put("receivedAtEpochMillis", receivedAtEpochMillis);

        HybridExtractionResponse response =
                restClient.post()
                        .uri("/api/v1/extract/sms-candidate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(request)
                        .retrieve()
                        .body(HybridExtractionResponse.class);

        if (response == null) {
            throw new RestClientException("Empty SMS extraction response");
        }

        return response;
    }
}
