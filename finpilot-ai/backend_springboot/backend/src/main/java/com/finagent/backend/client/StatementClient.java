package com.finagent.backend.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.LocalDate;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads a statement PDF with the local Python service. Never log the request: it holds the password. */
@Component
public class StatementClient {
    private final RestClient python;

    public StatementClient(RestClient.Builder builder, @Value("${finpilot.ai-service.base-url}") String baseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(60000);
        python = builder.clone().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public record Row(String key, String amount, String merchant, String transactionDate, String transactionType,
                      String paymentMethod, String upiId, String referenceNumber, String category,
                      String accountLast4) {
        public Row(String key, String amount, String merchant, String transactionDate, String transactionType,
                   String paymentMethod, String upiId, String referenceNumber, String category) {
            this(key, amount, merchant, transactionDate, transactionType, paymentMethod, upiId, referenceNumber, category, null);
        }
    }
    public record Unread(LocalDate date, String description) {}
    /**
     * @param type     ACCOUNT or CARD
     * @param verified the rows agree with the balances or totals the bank printed
     */
    public record Statement(String status, String type, boolean verified, Integer passwordIndex, String bank, String accountLast4, LocalDate periodFrom, LocalDate periodTo,
                            List<Row> rows, List<Unread> unread) {}

    /** The reply says which password opened the file, by position. */
    public Statement read(byte[] pdf, List<String> passwords) {
        Map<String, Object> request = new HashMap<>();
        request.put("pdf", Base64.getEncoder().encodeToString(pdf));
        request.put("passwords", passwords);
        Statement statement = python.post().uri("/api/v1/extract/statement")
                .contentType(MediaType.APPLICATION_JSON).body(request).retrieve().body(Statement.class);
        if (statement == null || statement.status() == null) throw new RestClientException("Empty statement response");
        return statement;
    }
}
