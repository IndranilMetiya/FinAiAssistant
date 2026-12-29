package com.finagent.backend.service;

import com.finagent.backend.client.RuleOnlyAiClient;
import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.security.Hashes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Imports one bank SMS for review. The message text is never stored or logged. */
@Service
@RequiredArgsConstructor
@Slf4j
public class SmsImportService {
    private static final int MAX_LENGTH = 2000;

    private final RuleOnlyAiClient extraction;
    private final TransactionCandidateMapper mapper;
    private final SmartTransactionImportService imports;

    public enum Status { IMPORTED, POSSIBLE_DUPLICATE, LINKED, ALREADY_IMPORTED, UNSUPPORTED }

    public record Result(Status status, Long pendingId, String message) {}

    /** @param receivedAt arrival time, or null when unknown (for example, pasted text) */
    public Result importMessage(String owner, String sender, String body, Instant receivedAt, String messageId) {
        String text = body == null ? "" : body.strip();
        if (text.isEmpty() || text.length() > MAX_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a message of up to 2000 characters");
        }
        if (sender != null && sender.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sender name is too long");
        }
        if (receivedAt != null && receivedAt.isAfter(Instant.now().plus(5, ChronoUnit.MINUTES))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Received time cannot be in the future");
        }

        // A retry of the same message must not create a second entry.
        String identity = messageId != null && !messageId.isBlank() ? "id|" + messageId.strip()
                : "text|" + text.replaceAll("\\s+", " ") + "|"
                + (receivedAt == null ? "" : receivedAt.truncatedTo(ChronoUnit.MINUTES));
        String eventId = "sms-" + Hashes.sha256(identity);

        HybridExtractionResponse extracted;
        try {
            extracted = extraction.extractSmsCandidate(eventId,
                    sender == null || sender.isBlank() ? null : sender.strip(), text,
                    receivedAt == null ? null : receivedAt.toEpochMilli());
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 422) return unsupported();
            log.warn("SMS_EXTRACTION_FAILED: httpStatus={}", ex.getStatusCode().value());
            throw unavailable();
        } catch (RestClientException ex) {
            log.warn("SMS_EXTRACTION_FAILED: exception={}", ex.getClass().getSimpleName());
            throw unavailable();
        }

        com.finagent.backend.dto.response.TransactionCandidateResponse candidate;
        try {
            candidate = mapper.normalize(extracted, eventId, SourceType.SMS);
        } catch (IllegalArgumentException ex) {
            return unsupported();
        }
        var result = imports.importCandidate(owner, candidate, extracted.amountEvidenceStatus(),
                BankAlertVerificationService.Verification.unverified("SMS_NOT_VERIFIED"));
        if (result == null) {
            return new Result(Status.ALREADY_IMPORTED, null, "This message was already imported.");
        }
        if (result.linked()) {
            return new Result(Status.LINKED, result.pendingId(),
                    "This payment was already recorded, so the message was linked to it.");
        }
        if (result.possibleDuplicate()) {
            return new Result(Status.POSSIBLE_DUPLICATE, result.pendingId(),
                    "Added for review. It may match a payment you already have.");
        }
        return new Result(Status.IMPORTED, result.pendingId(), "Added for review.");
    }

    private static Result unsupported() {
        return new Result(Status.UNSUPPORTED, null, "This is not a bank transaction message FinPilot recognizes.");
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "The extraction service is unavailable. Start FastAPI and try again.");
    }
}
