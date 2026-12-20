package com.finagent.backend.service.impl;

import com.finagent.backend.dto.response.GmailMessageListResponse;
import com.finagent.backend.service.GmailService;

import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import java.util.Map;
import java.util.HashMap;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import org.jsoup.Jsoup;

import com.fasterxml.jackson.databind.JsonNode;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;

@Service
public class GmailServiceImpl implements GmailService {

    private final RestClient restClient;

    public GmailServiceImpl(RestClient.Builder builder) {

        this.restClient = builder
                .baseUrl("https://gmail.googleapis.com")
                .build();
    }



    @Override
    public GmailMessageDetailsResponse getMessageDetails(
            String accessToken,
            String messageId) {

        JsonNode response = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/gmail/v1/users/me/messages/{id}")
                        .queryParam("format", "full")
                        .build(messageId))
                .headers(headers ->
                        headers.setBearerAuth(accessToken))
                .retrieve()
                .body(JsonNode.class);

        JsonNode payload = response.path("payload");
        JsonNode headers = payload.path("headers");

        String emailBody = extractBody(payload);

        return new GmailMessageDetailsResponse(
                response.path("id").asText(),
                response.path("threadId").asText(),
                getHeader(headers, "From"),
                getHeader(headers, "Subject"),
                getHeader(headers, "Date"),
                emailBody
        );
    }

    @Override
    public GmailMessageListResponse getMessages(
            String accessToken,
            int limit,
            String query,
            String pageToken) {

        return restClient.get()
                .uri(uriBuilder -> {

                    Map<String, Object> variables = new HashMap<>();

                    uriBuilder
                            .path("/gmail/v1/users/me/messages")
                            .queryParam("maxResults", limit);

                    if (query != null && !query.isBlank()) {

                        uriBuilder.queryParam("q", "{query}");
                        variables.put("query", query);
                    }

                    if (pageToken != null && !pageToken.isBlank()) {

                        uriBuilder.queryParam(
                                "pageToken", "{pageToken}");
                        variables.put("pageToken", pageToken);
                    }

                    return uriBuilder.build(variables);
                })
                .headers(headers ->
                        headers.setBearerAuth(accessToken))
                .retrieve()
                .body(GmailMessageListResponse.class);
    }









    //Helpers

    private String getHeader(JsonNode headers, String name) {

        for (JsonNode header : headers) {

            if (name.equalsIgnoreCase(
                    header.path("name").asText())) {

                return header.path("value").asText();
            }
        }

        return null;
    }

    private String extractBody(JsonNode payload) {

        String plainText = findBody(payload, "text/plain");

        if (plainText != null && !plainText.isBlank()) {
            return plainText;
        }

        String html = findBody(payload, "text/html");

        if (html != null && !html.isBlank()) {
            return Jsoup.parse(html).text();
        }

        return null;
    }

    private String findBody(JsonNode part, String targetMimeType) {

        // Ignore file attachments
        if (!part.path("filename").asText().isEmpty()) {
            return null;
        }

        String mimeType = part.path("mimeType").asText();

        if (targetMimeType.equalsIgnoreCase(mimeType)) {

            String data = part.path("body")
                    .path("data")
                    .asText("");

            if (!data.isBlank()) {

                byte[] decoded = Base64.getUrlDecoder()
                        .decode(data);

                return new String(
                        decoded,
                        StandardCharsets.UTF_8
                );
            }
        }

        // Recursively search nested MIME parts
        for (JsonNode child : part.path("parts")) {

            String result = findBody(child, targetMimeType);

            if (result != null && !result.isBlank()) {
                return result;
            }
        }

        return null;
    }
}