package com.finagent.backend.client;

import com.fasterxml.jackson.databind.JsonNode;
import org.jsoup.Jsoup;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/** Reads PDF attachments of one email. Nothing here is logged. */
@Component
public class GmailAttachmentClient {
    private final RestClient gmail;

    public GmailAttachmentClient(RestClient.Builder builder) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(30000);
        gmail = builder.clone().baseUrl("https://gmail.googleapis.com").requestFactory(factory).build();
    }

    /** Gmail gives a new attachment ID on every read; the part ID stays the same. */
    public record Pdf(String partId, long size, String attachmentId, String data) {}

    /** @param authenticated Google confirmed that the sender's domain really sent this email (DMARC) */
    public record Mail(String sender, String subject, Instant receivedAt, boolean authenticated, String text, List<Pdf> pdfs) {
        @Override public String toString() { return "Mail[REDACTED]"; }
    }

    /** Returns null when the email no longer exists. */
    public Mail read(String token, String messageId) {
        JsonNode raw;
        try {
            raw = gmail.get().uri(u -> u.path("/gmail/v1/users/me/messages/{id}").queryParam("format", "full").build(messageId))
                    .headers(h -> h.setBearerAuth(token)).retrieve().body(JsonNode.class);
        } catch (HttpClientErrorException.NotFound ex) {
            return null;
        }
        if (raw == null || !messageId.equals(raw.path("id").asText())) throw new RestClientException("Invalid Gmail message");
        return parse(raw);
    }

    static Mail parse(JsonNode raw) {
        JsonNode payload = raw.path("payload");
        String sender = null, subject = null, authentication = null;
        for (JsonNode header : payload.path("headers")) {
            String value = header.path("value").asText("");
            switch (header.path("name").asText("").toLowerCase(Locale.ROOT)) {
                case "from" -> sender = value;
                case "subject" -> subject = value;
                // Google adds its own result on top; anything below may come from the sender.
                case "authentication-results" -> { if (authentication == null) authentication = value; }
                default -> { }
            }
        }
        List<Pdf> pdfs = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        collect(payload, pdfs, text, 0);
        long received = raw.path("internalDate").asLong(0);
        return new Mail(sender, subject, received > 0 ? Instant.ofEpochMilli(received) : null,
                authentication != null && authentication.strip().startsWith("mx.google.com")
                        && authentication.matches("(?is).*\\bdmarc=pass\\b.*"),
                text.toString(), pdfs);
    }

    public byte[] download(String token, String messageId, Pdf pdf) {
        String data = pdf.data();
        if (data == null) {
            JsonNode response = gmail.get().uri(u -> u.path("/gmail/v1/users/me/messages/{message}/attachments/{attachment}")
                    .build(messageId, pdf.attachmentId())).headers(h -> h.setBearerAuth(token)).retrieve().body(JsonNode.class);
            data = response == null ? "" : response.path("data").asText("");
        }
        if (data.isEmpty()) throw new RestClientException("Empty Gmail attachment");
        return Base64.getUrlDecoder().decode(data);
    }

    private static void collect(JsonNode part, List<Pdf> pdfs, StringBuilder text, int depth) {
        String type = part.path("mimeType").asText("").toLowerCase(Locale.ROOT);
        // Never follow a forwarded email.
        if (depth > 20 || pdfs.size() >= 10 || "message/rfc822".equals(type)) return;
        String name = part.path("filename").asText("").toLowerCase(Locale.ROOT);
        JsonNode body = part.path("body");
        if ("application/pdf".equals(type) || name.endsWith(".pdf")) {
            pdfs.add(new Pdf(part.path("partId").asText(""), body.path("size").asLong(0),
                    body.path("attachmentId").asText(null), body.path("data").asText(null)));
            return;
        }
        if (name.isEmpty() && type.startsWith("text/") && text.length() < 100_000) {
            String content = new String(Base64.getUrlDecoder().decode(body.path("data").asText("")), StandardCharsets.UTF_8);
            text.append(type.equals("text/html") ? Jsoup.parse(content).text() : content).append("\n");
        }
        for (JsonNode child : part.path("parts")) collect(child, pdfs, text, depth + 1);
    }
}
