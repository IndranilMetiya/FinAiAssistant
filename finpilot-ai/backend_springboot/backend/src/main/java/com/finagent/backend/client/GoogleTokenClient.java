package com.finagent.backend.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.util.Arrays;

@Component
public class GoogleTokenClient {

    private static final String GMAIL_SCOPE =
            "https://www.googleapis.com/auth/gmail.readonly";

    private final RestClient restClient;
    private final ClientRegistrationRepository registrations;
    private final ObjectMapper objectMapper;

    public GoogleTokenClient(
            RestClient.Builder builder,
            ClientRegistrationRepository registrations,
            ObjectMapper objectMapper) {

        var factory = new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(5000);
        factory.setReadTimeout(20000);

        this.restClient = builder.clone()
                .requestFactory(factory)
                .build();

        this.registrations = registrations;
        this.objectMapper = objectMapper;
    }

    public RefreshResult refreshAccessToken(
            String refreshToken) {

        var google = registrations.findByRegistrationId(
                "google"
        );

        if (google == null) {
            throw new IllegalStateException(
                    "Google OAuth configuration missing"
            );
        }

        var form = new LinkedMultiValueMap<String, String>();

        form.add("client_id", google.getClientId());
        form.add("client_secret", google.getClientSecret());
        form.add("refresh_token", refreshToken);
        form.add("grant_type", "refresh_token");

        JsonNode response;

        try {

            response = restClient.post()
                    .uri("https://oauth2.googleapis.com/token")
                    .contentType(
                            MediaType.APPLICATION_FORM_URLENCODED
                    )
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class);

        } catch (RestClientResponseException ex) {

            if (isInvalidGrant(ex)) {
                throw new ReconnectRequiredException();
            }

            throw new IllegalStateException(
                    "Google token refresh failed"
            );

        } catch (RestClientException ex) {

            throw new IllegalStateException(
                    "Google authentication service unavailable"
            );
        }

        if (response == null
                || response.path("access_token")
                .asText("").isBlank()
                || !"Bearer".equalsIgnoreCase(
                response.path("token_type").asText(""))) {

            throw new IllegalStateException(
                    "Invalid Google token response"
            );
        }

        String scope = response.path("scope").asText("");

        if (!scope.isBlank()
                && Arrays.stream(scope.split("\\s+"))
                .noneMatch(GMAIL_SCOPE::equals)) {

            throw new ReconnectRequiredException();
        }

        return new RefreshResult(
                response.path("access_token").asText(),
                response.path("refresh_token").asText(null)
        );
    }

    private boolean isInvalidGrant(
            RestClientResponseException ex) {

        try {

            JsonNode body = objectMapper.readTree(
                    ex.getResponseBodyAsByteArray()
            );

            return body != null
                    && "invalid_grant".equals(
                    body.path("error").asText()
            );

        } catch (IOException exception) {

            return false;
        }
    }

    public record RefreshResult(
            String accessToken,
            String newRefreshToken
    ) {
        @Override
        public String toString() {
            return "RefreshResult[REDACTED]";
        }
    }

    public static class ReconnectRequiredException
            extends RuntimeException {

        public ReconnectRequiredException() {
            super("Google reconnection required");
        }
    }
}