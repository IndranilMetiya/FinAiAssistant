package com.finagent.backend.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.finagent.backend.service.GmailHistoryCursor;
import com.finagent.backend.service.GmailTransactionFilter;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;


@Component
public class GmailHistoryClient {

    private final RestClient client;


    public GmailHistoryClient(RestClient.Builder builder) {

        var factory = new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(5000);

        factory.setReadTimeout(20000);


        this.client = builder.clone()

                .baseUrl("https://gmail.googleapis.com")

                .requestFactory(factory)

                .build();
    }


    // 1. Retrieve current Gmail history checkpoint

    public String getMailboxHistoryId(
            String accessToken) {

        JsonNode response = client.get()

                .uri(
                        "/gmail/v1/users/me/profile?fields=historyId"
                )

                .headers(headers ->
                        headers.setBearerAuth(accessToken)
                )

                .retrieve()

                .body(JsonNode.class);


        return historyId(

                requireBody(response)

                        .path("historyId")

                        .asText(null)
        );
    }


    public record HistoryPage(

            List<String> addedMessageIds,

            String lastRecordId,

            String nextPageToken,

            String mailboxHistoryId

    ) {
    }


    // 2. Retrieve newly added Gmail messages

    public HistoryPage getAddedMessages(

            String accessToken,

            String startHistoryId,

            String pageToken) {


        GmailHistoryCursor.requireId(startHistoryId);


        JsonNode response;


        try {

            response = client.get()

                    .uri(uri -> {

                        uri.path(
                                        "/gmail/v1/users/me/history"
                                )

                                .queryParam(
                                        "startHistoryId",
                                        "{start}"
                                )

                                .queryParam(
                                        "historyTypes",
                                        "messageAdded"
                                )

                                .queryParam(
                                        "maxResults",
                                        100
                                )

                                .queryParam(
                                        "fields",
                                        "history(id,messagesAdded(message(id))),"
                                                + "nextPageToken,historyId"
                                );


                        if (
                                pageToken != null

                                        && !pageToken.isBlank()
                        ) {

                            return uri.queryParam(
                                            "pageToken",
                                            "{page}"
                                    )

                                    .build(Map.of(

                                            "start",
                                            startHistoryId,

                                            "page",
                                            pageToken
                                    ));
                        }


                        return uri.build(
                                Map.of("start", startHistoryId)
                        );
                    })

                    .headers(headers ->
                            headers.setBearerAuth(accessToken)
                    )

                    .retrieve()

                    .body(JsonNode.class);


        } catch (HttpClientErrorException.NotFound ex) {

            throw new HistoryExpiredException();
        }


        JsonNode body = requireBody(response);


        String mailboxId = historyId(

                body.path("historyId").asText(null)
        );


        JsonNode records = body.path("history");


        if (
                !records.isMissingNode()

                        && !records.isArray()
        ) {

            throw new RestClientException(
                    "Invalid Gmail history response"
            );
        }


        String previous = startHistoryId;

        String lastRecordId = null;


        Set<String> ids = new LinkedHashSet<>();


        for (JsonNode record : records) {


            String recordId = historyId(

                    record.path("id").asText(null)
            );


            if (

                    GmailHistoryCursor.compare(
                            recordId,
                            previous
                    ) <= 0

                            || GmailHistoryCursor.compare(
                            recordId,
                            mailboxId
                    ) > 0
            ) {

                throw new RestClientException(
                        "Invalid Gmail history order"
                );
            }


            previous = recordId;

            lastRecordId = recordId;


            JsonNode additions =

                    record.path("messagesAdded");


            if (

                    !additions.isMissingNode()

                            && !additions.isArray()
            ) {

                throw new RestClientException(
                        "Invalid Gmail history additions"
                );
            }


            for (JsonNode addition : additions) {

                String id = addition.path("message")

                        .path("id")

                        .asText("");


                if (id.isBlank()) {

                    throw new RestClientException(
                            "Invalid Gmail message ID"
                    );
                }


                ids.add(id);
            }
        }


        String next = body.path("nextPageToken")

                .asText(null);


        if (next != null && next.isBlank()) {

            next = null;
        }


        return new HistoryPage(

                List.copyOf(ids),

                lastRecordId,

                next,

                mailboxId
        );
    }


    // 3. Inspect metadata without downloading full email

    public boolean isSupportedMessage(

            String accessToken,

            String messageId) {


        JsonNode message;


        try {

            message = client.get()

                    .uri(uri -> uri

                            .path(
                                    "/gmail/v1/users/me/messages/{id}"
                            )

                            .queryParam(
                                    "format",
                                    "metadata"
                            )

                            .queryParam(
                                    "metadataHeaders",
                                    "From",
                                    "Subject"
                            )

                            .queryParam(
                                    "fields",
                                    "id,labelIds,payload(headers)"
                            )

                            .build(messageId)
                    )

                    .headers(headers ->
                            headers.setBearerAuth(accessToken)
                    )

                    .retrieve()

                    .body(JsonNode.class);


        } catch (HttpClientErrorException.NotFound ex) {

            return false;
        }


        JsonNode body = requireBody(message);


        if (
                !messageId.equals(
                        body.path("id").asText()
                )
        ) {

            throw new RestClientException(
                    "Invalid Gmail metadata response"
            );
        }


        for (JsonNode label : body.path("labelIds")) {

            String value = label.asText();

            if (

                    "SPAM".equals(value)

                            || "TRASH".equals(value)

                            || "SENT".equals(value)
            ) {

                return false;
            }
        }


        JsonNode headers = body.path("payload")

                .path("headers");


        if (!headers.isArray()) {

            throw new RestClientException(
                    "Invalid Gmail metadata headers"
            );
        }


        String from = null;

        String subject = null;


        for (JsonNode header : headers) {

            String name = header.path("name").asText();

            String value = header.path("value").asText("");


            if ("From".equalsIgnoreCase(name)) {

                from = value;
            }


            if ("Subject".equalsIgnoreCase(name)) {

                subject = value;
            }
        }


        // Common multi-bank filter.
        // No fixed ICICI sender restriction.

        return GmailTransactionFilter.isCandidate(

                from,

                subject
        );
    }


    private static JsonNode requireBody(JsonNode body) {

        if (body == null || !body.isObject()) {

            throw new RestClientException(
                    "Empty or invalid Gmail response"
            );
        }

        return body;
    }


    private static String historyId(String id) {

        try {

            return GmailHistoryCursor.requireId(id);

        } catch (IllegalArgumentException ex) {

            throw new RestClientException(
                    "Invalid Gmail history ID"
            );
        }
    }


    public static class HistoryExpiredException
            extends RuntimeException {

        public HistoryExpiredException() {

            super("Gmail history checkpoint unavailable");
        }
    }
}