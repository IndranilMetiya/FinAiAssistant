package com.finagent.backend.service;

import com.finagent.backend.client.StatementClient;
import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.security.Hashes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/** Imports a bank account statement. The file and its password are used once and never stored or logged. */
@Service
@RequiredArgsConstructor
@Slf4j
public class StatementImportService {
    public static final int MAX_BYTES = 5_000_000;

    private final StatementClient client;
    private final TransactionCandidateMapper mapper;
    private final SmartTransactionImportService imports;
    private final JdbcTemplate jdbc;

    /** status: READ, or why the file could not be read. */
    public record Result(String status, String message, String bank, String accountLast4,
                         LocalDate periodFrom, LocalDate periodTo,
                         int added, int autoApproved, int possibleDuplicates, int alreadyRecorded,
                         List<StatementClient.Unread> unread) {}

    public record Imported(Long id, String bank, String accountLast4, LocalDate periodFrom, LocalDate periodTo,
                           int added, int autoApproved, int possibleDuplicates, int alreadyRecorded, int unread,
                           OffsetDateTime importedAt) {}

    public Result importStatement(String owner, byte[] pdf, String password) {
        if (pdf == null || pdf.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a PDF statement");
        }
        if (pdf.length > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The statement must be smaller than 5 MB");
        }
        if (password != null && password.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The password is too long");
        }
        StatementClient.Statement statement;
        try {
            statement = client.read(pdf, password == null || password.isEmpty() ? null : password);
        } catch (RestClientException ex) {
            log.warn("STATEMENT_READ_FAILED: exception={}", ex.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "The extraction service is unavailable. Restart FastAPI and try again.");
        }
        if (!"READ".equals(statement.status())) {
            return new Result(statement.status(), problem(statement.status()), null, null, null, null,
                    0, 0, 0, 0, List.of());
        }

        int added = 0, approved = 0, duplicates = 0, recorded = 0;
        List<StatementClient.Unread> unread = new ArrayList<>(statement.unread());
        for (var row : statement.rows()) {
            String eventId = "stmt-" + row.key();
            // Balance-checked by the parser, so the amount is proven by the statement itself.
            var extracted = new HybridExtractionResponse("RULE_BASED", "EXTRACTED",
                    new HybridExtractionResponse.TransactionData(true, eventId, row.amount(), "INR", row.merchant(),
                            row.transactionDate(), row.transactionType(), row.paymentMethod(), "PDF", "DATE_ONLY",
                            row.upiId(), row.referenceNumber(), statement.accountLast4()),
                    "PASSED", List.of(), "MATCHED", row.category(), "LOCAL_RULE");
            SmartTransactionImportService.ImportResult result;
            try {
                result = imports.importCandidate(owner, mapper.normalize(extracted, eventId, SourceType.PDF), "MATCHED",
                        BankAlertVerificationService.Verification.unverified("STATEMENT_BALANCE_CHECKED"));
            } catch (IllegalArgumentException ex) {
                unread.add(new StatementClient.Unread(OffsetDateTime.parse(row.transactionDate()).toLocalDate(), row.merchant()));
                continue;
            }
            if (result == null || result.linked()) recorded++;
            else if (result.autoApproved()) approved++;
            else if (result.possibleDuplicate()) duplicates++;
            else added++;
        }

        // Each row is saved on its own, so uploading again after an interruption only adds what is missing.
        jdbc.update("""
                INSERT INTO statement_imports (owner_key, file_hash, bank, account_last4, period_from, period_to,
                    added, auto_approved, possible_duplicates, already_recorded, unread)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (owner_key, file_hash) DO UPDATE SET
                    added = statement_imports.added + EXCLUDED.added,
                    auto_approved = statement_imports.auto_approved + EXCLUDED.auto_approved,
                    possible_duplicates = statement_imports.possible_duplicates + EXCLUDED.possible_duplicates,
                    unread = EXCLUDED.unread, imported_at = CURRENT_TIMESTAMP
                """, owner, Hashes.sha256(java.util.Base64.getEncoder().encodeToString(pdf)), statement.bank(),
                statement.accountLast4(), statement.periodFrom(), statement.periodTo(),
                added, approved, duplicates, recorded, unread.size());
        log.info("STATEMENT_IMPORTED: added={}, autoApproved={}, possibleDuplicates={}, alreadyRecorded={}, unread={}",
                added, approved, duplicates, recorded, unread.size());
        return new Result("READ", "Statement read", statement.bank(), statement.accountLast4(),
                statement.periodFrom(), statement.periodTo(), added, approved, duplicates, recorded, unread);
    }

    public List<Imported> list(String owner) {
        return jdbc.query("""
                SELECT * FROM statement_imports WHERE owner_key = ? ORDER BY imported_at DESC, id DESC LIMIT 50
                """, (rs, n) -> new Imported(rs.getLong("id"), rs.getString("bank"), rs.getString("account_last4"),
                rs.getObject("period_from", LocalDate.class), rs.getObject("period_to", LocalDate.class),
                rs.getInt("added"), rs.getInt("auto_approved"), rs.getInt("possible_duplicates"),
                rs.getInt("already_recorded"), rs.getInt("unread"),
                rs.getObject("imported_at", OffsetDateTime.class)), owner);
    }

    private static String problem(String status) {
        return switch (status) {
            case "PASSWORD_REQUIRED" -> "This statement is locked. Enter its password.";
            case "PASSWORD_WRONG" -> "That password did not open the statement. Check the bank's email for the format.";
            case "NO_TEXT" -> "This PDF is a scanned image, which FinPilot cannot read yet.";
            case "TOO_LARGE" -> "This statement is too long. Download a shorter period.";
            case "CARD_STATEMENT" -> "This looks like a credit card statement. Only bank account statements are supported for now.";
            case "NOT_RECOGNIZED" -> "FinPilot could not find transactions with a running balance in this PDF.";
            default -> "This file could not be read as a PDF.";
        };
    }
}
