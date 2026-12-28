package com.finagent.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.repository.AppUserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.regex.Pattern;

@Service
@Slf4j
public class BankAlertVerificationService {
    private static final Pattern ICICI_SENDER = Pattern.compile(
            "(?i)^(?:[^<>@]*<)?credit_cards@icici\\.bank\\.in>?$");
    private final RestClient gmail;
    private final RestClient ai;
    private final AutoApprovalService preferences;
    private final AppUserRepository users;

    public BankAlertVerificationService(RestClient.Builder builder,
                                        AutoApprovalService preferences, AppUserRepository users,
                                        @org.springframework.beans.factory.annotation.Value("${finpilot.ai-service.base-url}") String aiBaseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(20000);
        gmail = builder.clone().baseUrl("https://gmail.googleapis.com").requestFactory(factory).build();
        ai = builder.clone().baseUrl(aiBaseUrl).requestFactory(factory).build();
        this.preferences = preferences;
        this.users = users;
    }

    public Verification verify(String accessToken, String ownerKey,
                               GmailMessageDetailsResponse email,
                               TransactionCandidateResponse candidate, String amountEvidence) {
        var settings = preferences.settingsForOwner(ownerKey);
        if ("OFF".equals(settings.mode())
                || !"MATCHED".equals(amountEvidence)
                || !"ELIGIBLE".equals(preferences.preliminaryReason(candidate, settings.maxAmount()))) {
            return Verification.unverified("NOT_CHECKED");
        }
        if (email.sender() == null || !ICICI_SENDER.matcher(email.sender().strip()).matches()
                || email.receivedAtEpochMillis() == null || email.receivedAtEpochMillis() <= 0) {
            return Verification.unverified("UNSUPPORTED_SENDER");
        }

        try {
            var user = users.findByOwnerKey(ownerKey).orElseThrow();
            String recipient = user.getEmail();
            if (recipient == null || recipient.isBlank()) return Verification.unverified("RECIPIENT_MISSING");

            JsonNode raw = gmail.get().uri(uri -> uri.path("/gmail/v1/users/me/messages/{id}")
                            .queryParam("format", "raw").build(email.id()))
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .retrieve().body(JsonNode.class);
            if (raw == null || !email.id().equals(raw.path("id").asText())
                    || raw.path("internalDate").asLong(-1) != email.receivedAtEpochMillis()
                    || !raw.path("labelIds").isArray()) {
                return Verification.unverified("RAW_MESSAGE_MISMATCH");
            }
            for (JsonNode label : raw.path("labelIds")) {
                if ("SPAM".equals(label.asText()) || "TRASH".equals(label.asText())
                        || "SENT".equals(label.asText()) || "DRAFT".equals(label.asText())) {
                    return Verification.unverified("UNTRUSTED_MAILBOX_LABEL");
                }
            }
            long size = raw.path("sizeEstimate").asLong(-1);
            String encoded = raw.path("raw").asText("");
            if (size <= 0 || size > 250000 || encoded.isBlank() || encoded.length() > 350000) {
                return Verification.unverified("RAW_SIZE_UNSUPPORTED");
            }
            JsonNode result = ai.post().uri("/api/v1/extract/verify-bank-alert")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("raw", encoded, "recipient", recipient,
                            "messageId", email.id(), "receivedAtEpochMillis", email.receivedAtEpochMillis(),
                            "amount", candidate.amount().toPlainString(), "merchant", candidate.merchant(),
                            "transactionDate", candidate.transactionDate().toString()))
                    .retrieve().body(JsonNode.class);

            if (result == null) return Verification.unverified("VERIFICATION_UNAVAILABLE");
            String fingerprint = result.path("fingerprint").asText("");
            if (result.path("verified").asBoolean(false)
                    && "VERIFIED_DKIM".equals(result.path("reason").asText())
                    && fingerprint.matches("[0-9a-f]{64}")) {
                return new Verification("VERIFIED_DKIM", fingerprint);
            }
            String reason = result.path("reason").asText("VERIFICATION_UNAVAILABLE");
            return Verification.unverified(reason.matches("[A-Z_]{1,64}") && !"VERIFIED_DKIM".equals(reason)
                    ? reason : "VERIFICATION_UNAVAILABLE");
        } catch (RuntimeException ex) {
            log.info("BANK_ALERT_UNVERIFIED: exception={}", ex.getClass().getSimpleName());
            return Verification.unverified("VERIFICATION_UNAVAILABLE");
        }
    }

    public record Verification(String status, String fingerprint) {
        public static Verification unverified(String reason) {
            return new Verification(reason, null);
        }
    }
}
