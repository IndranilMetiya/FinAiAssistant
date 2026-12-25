package com.finagent.backend.client;

import com.finagent.backend.dto.response.ExtractedTransactionResponse;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.HybridExtractionResponse;

import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class RuleOnlyAiClient {

    private final RestClient restClient;

    public RuleOnlyAiClient(RestClient.Builder builder) {

        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(3000);
        factory.setReadTimeout(10000);

        this.restClient = builder.clone()
                .baseUrl("http://127.0.0.1:8000")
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
}