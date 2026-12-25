package com.finagent.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.GmailMessageListResponse;
import com.finagent.backend.service.GmailService;

import lombok.extern.slf4j.Slf4j;

import org.jsoup.Jsoup;

import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

@Service
@Slf4j
public class GmailServiceImpl implements GmailService {

    private static final int MAX_ATTEMPTS = 5;
    private static final long INITIAL_DELAY_MS = 1000;
    private static final long MAX_RETRY_DELAY_MS = 60000;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;


    public GmailServiceImpl(
            RestClient.Builder builder,
            ObjectMapper objectMapper) {

        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(5000);
        factory.setReadTimeout(20000);

        this.restClient = builder.clone()
                .baseUrl("https://gmail.googleapis.com")
                .requestFactory(factory)
                .build();

        this.objectMapper = objectMapper;
    }


    // 1. Retrieve Gmail message details

    @Override
    public GmailMessageDetailsResponse getMessageDetails(
            String accessToken,
            String messageId) {

        JsonNode response = executeWithRetry(
                "GET_MESSAGE_DETAILS",

                () -> restClient.get()

                        .uri(uriBuilder -> uriBuilder
                                .path("/gmail/v1/users/me/messages/{id}")
                                .queryParam("format", "full")
                                .build(messageId))

                        .headers(headers ->
                                headers.setBearerAuth(accessToken))

                        .retrieve()

                        .body(JsonNode.class)
        );

        if (response == null || !response.isObject()) {

            throw new RestClientException(
                    "Empty or invalid Gmail message response"
            );
        }

        JsonNode payload = response.path("payload");

        JsonNode headers = payload.path("headers");

        String emailBody = extractBody(payload);

        // Gmail's internal arrival timestamp
        Long receivedAtEpochMillis =
                extractReceivedTimestamp(response);

        log.debug(
                "GMAIL_MESSAGE_RETRIEVED: body_available={}, "
                        + "body_length={}, received_timestamp_available={}",
                emailBody != null,
                emailBody == null ? 0 : emailBody.length(),
                receivedAtEpochMillis != null
        );

        return new GmailMessageDetailsResponse(
                response.path("id").asText(),
                response.path("threadId").asText(),
                getHeader(headers, "From"),
                getHeader(headers, "Subject"),
                getHeader(headers, "Date"),
                emailBody,
                receivedAtEpochMillis
        );
    }


    // 2. Retrieve message arrival timestamp

    private Long extractReceivedTimestamp(JsonNode response) {

        String value = response.path("internalDate").asText("");

        if (value.isBlank()) {
            return null;
        }

        try {

            long timestamp = Long.parseLong(value);

            return timestamp > 0 ? timestamp : null;

        } catch (NumberFormatException ex) {

            log.warn("GMAIL_RECEIVED_TIMESTAMP_INVALID");

            return null;
        }
    }


    // 3. Search Gmail messages

    @Override
    public GmailMessageListResponse getMessages(
            String accessToken,
            int limit,
            String query,
            String pageToken) {

        GmailMessageListResponse response = executeWithRetry(

                "LIST_MESSAGES",

                () -> restClient.get()

                        .uri(uriBuilder -> {

                            Map<String, Object> variables =
                                    new HashMap<>();

                            uriBuilder
                                    .path("/gmail/v1/users/me/messages")
                                    .queryParam("maxResults", limit);

                            if (query != null && !query.isBlank()) {

                                uriBuilder.queryParam("q", "{query}");

                                variables.put("query", query);
                            }

                            if (pageToken != null
                                    && !pageToken.isBlank()) {

                                uriBuilder.queryParam(
                                        "pageToken",
                                        "{pageToken}"
                                );

                                variables.put(
                                        "pageToken",
                                        pageToken
                                );
                            }

                            return uriBuilder.build(variables);
                        })

                        .headers(headers ->
                                headers.setBearerAuth(accessToken))

                        .retrieve()

                        .body(GmailMessageListResponse.class)
        );

        if (response == null) {

            throw new RestClientException(
                    "Empty Gmail list response"
            );
        }

        log.info(
                "GMAIL_MESSAGES_RETRIEVED: count={}, more_pages={}",
                response.messages() == null
                        ? 0
                        : response.messages().size(),
                response.nextPageToken() != null
                        && !response.nextPageToken().isBlank()
        );

        return response;
    }


    // 4. Execute requests with retries

    private <T> T executeWithRetry(
            String operation,
            Supplier<T> request) {

        for (int attempt = 1; ; attempt++) {

            try {

                T result = request.get();

                if (attempt > 1) {

                    log.info(
                            "GMAIL_RETRY_SUCCESS: operation={}, attempt={}",
                            operation,
                            attempt
                    );
                }

                return result;

            } catch (RestClientResponseException ex) {

                GoogleError error = extractGoogleError(ex);

                int httpStatus = ex.getStatusCode().value();

                log.warn(
                        "GMAIL_API_ERROR: operation={}, httpStatus={}, "
                                + "reason={}, googleStatus={}, attempt={}",
                        operation,
                        httpStatus,
                        error.reason(),
                        error.googleStatus(),
                        attempt
                );

                if (!isRetryable(httpStatus, error.reason())) {

                    throw ex;
                }

                if (attempt >= MAX_ATTEMPTS) {

                    log.warn(
                            "GMAIL_RETRY_EXHAUSTED: operation={}, attempts={}, "
                                    + "httpStatus={}, reason={}",
                            operation,
                            attempt,
                            httpStatus,
                            error.reason()
                    );

                    throw ex;
                }

                long delay = Math.max(
                        calculateDelay(attempt),
                        extractRetryAfterMillis(ex)
                );

                if (delay > MAX_RETRY_DELAY_MS) {

                    log.warn(
                            "GMAIL_RETRY_DEFERRED: operation={}, "
                                    + "reason=RETRY_AFTER_TOO_LONG",
                            operation
                    );

                    throw ex;
                }

                log.warn(
                        "GMAIL_RETRY_SCHEDULED: operation={}, "
                                + "next_attempt={}, delay_ms={}, reason={}",
                        operation,
                        attempt + 1,
                        delay,
                        error.reason()
                );

                pauseBeforeRetry(delay);

            } catch (ResourceAccessException ex) {

                log.warn(
                        "GMAIL_NETWORK_ERROR: operation={}, attempt={}, "
                                + "exception={}",
                        operation,
                        attempt,
                        ex.getClass().getSimpleName()
                );

                if (attempt >= MAX_ATTEMPTS
                        || Thread.currentThread().isInterrupted()) {

                    throw ex;
                }

                long delay = calculateDelay(attempt);

                log.warn(
                        "GMAIL_RETRY_SCHEDULED: operation={}, "
                                + "next_attempt={}, delay_ms={}, "
                                + "reason=NETWORK_ERROR",
                        operation,
                        attempt + 1,
                        delay
                );

                pauseBeforeRetry(delay);

            } catch (RestClientException ex) {

                log.warn(
                        "GMAIL_CLIENT_ERROR: operation={}, exception={}",
                        operation,
                        ex.getClass().getSimpleName()
                );

                throw ex;
            }
        }
    }


    // 5. Determine retryable errors

    private boolean isRetryable(
            int httpStatus,
            String reason) {

        if (httpStatus == 429) {
            return true;
        }

        if (httpStatus == 500
                || httpStatus == 502
                || httpStatus == 503
                || httpStatus == 504) {

            return true;
        }

        if (httpStatus == 403) {

            String normalized = reason == null
                    ? ""
                    : reason.replace("_", "")
                    .toLowerCase(Locale.ROOT);

            return "ratelimitexceeded".equals(normalized)
                    || "userratelimitexceeded".equals(normalized);
        }

        return false;
    }


    // 6. Calculate backoff

    private long calculateDelay(int attempt) {

        long exponentialDelay =
                INITIAL_DELAY_MS * (1L << (attempt - 1));

        long jitter =
                ThreadLocalRandom.current().nextLong(1000);

        return Math.min(
                exponentialDelay + jitter,
                MAX_RETRY_DELAY_MS
        );
    }


    // 7. Read Retry-After

    private long extractRetryAfterMillis(
            RestClientResponseException exception) {

        HttpHeaders headers = exception.getResponseHeaders();

        if (headers == null) {
            return 0;
        }

        String value = headers.getFirst("Retry-After");

        if (value == null || value.isBlank()) {
            return 0;
        }

        value = value.strip();

        if (value.matches("\\d+")) {

            try {

                long seconds = Long.parseLong(value);

                if (seconds > MAX_RETRY_DELAY_MS / 1000) {

                    return MAX_RETRY_DELAY_MS + 1;
                }

                return seconds * 1000;

            } catch (NumberFormatException ex) {

                return MAX_RETRY_DELAY_MS + 1;
            }
        }

        try {

            Instant retryAt = ZonedDateTime.parse(
                    value,
                    DateTimeFormatter.RFC_1123_DATE_TIME
            ).toInstant();

            return Math.max(
                    0,
                    Duration.between(
                            Instant.now(),
                            retryAt
                    ).toMillis()
            );

        } catch (DateTimeParseException ex) {

            return 0;

        } catch (ArithmeticException ex) {

            return MAX_RETRY_DELAY_MS + 1;
        }
    }


    // 8. Wait before retrying

    private void pauseBeforeRetry(long delayMillis) {

        try {

            Thread.sleep(delayMillis);

        } catch (InterruptedException ex) {

            Thread.currentThread().interrupt();

            throw new RestClientException(
                    "Gmail request retry interrupted",
                    ex
            );
        }
    }


    // 9. Extract Google error information safely

    private GoogleError extractGoogleError(
            RestClientResponseException exception) {

        String reason = "UNKNOWN";
        String googleStatus = "UNKNOWN";

        try {

            JsonNode root = objectMapper.readTree(
                    exception.getResponseBodyAsByteArray()
            );

            if (root != null) {

                JsonNode error = root.path("error");

                googleStatus = safeErrorCode(
                        error.path("status").asText("UNKNOWN")
                );

                for (JsonNode item : error.path("errors")) {

                    String candidate = safeErrorCode(
                            item.path("reason").asText("UNKNOWN")
                    );

                    if (!"UNKNOWN".equals(candidate)) {

                        reason = candidate;

                        break;
                    }
                }

                if ("UNKNOWN".equals(reason)) {

                    for (JsonNode detail : error.path("details")) {

                        String candidate = safeErrorCode(
                                detail.path("reason").asText("UNKNOWN")
                        );

                        if (!"UNKNOWN".equals(candidate)) {

                            reason = candidate;

                            break;
                        }
                    }
                }
            }

        } catch (IOException | RuntimeException ex) {

            log.debug(
                    "Unable to parse Google error metadata: type={}",
                    ex.getClass().getSimpleName()
            );
        }

        return new GoogleError(reason, googleStatus);
    }


    private String safeErrorCode(String value) {

        if (value == null
                || !value.matches("[A-Za-z][A-Za-z0-9_]{0,63}")) {

            return "UNKNOWN";
        }

        return value;
    }


    // 10. Extract email headers

    private String getHeader(JsonNode headers, String name) {

        for (JsonNode header : headers) {

            if (name.equalsIgnoreCase(
                    header.path("name").asText())) {

                return header.path("value").asText();
            }
        }

        return null;
    }


    // 11. Extract email body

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


    // 12. Inspect nested MIME parts

    private String findBody(
            JsonNode part,
            String targetMimeType) {

        if (!part.path("filename").asText().isEmpty()) {

            return null;
        }

        String mimeType = part.path("mimeType").asText();

        if (targetMimeType.equalsIgnoreCase(mimeType)) {

            String data = part.path("body")
                    .path("data")
                    .asText("");

            if (!data.isBlank()) {

                byte[] decoded =
                        Base64.getUrlDecoder().decode(data);

                return new String(
                        decoded,
                        StandardCharsets.UTF_8
                );
            }
        }

        for (JsonNode child : part.path("parts")) {

            String result = findBody(child, targetMimeType);

            if (result != null && !result.isBlank()) {

                return result;
            }
        }

        return null;
    }


    private record GoogleError(
            String reason,
            String googleStatus
    ) {}
}