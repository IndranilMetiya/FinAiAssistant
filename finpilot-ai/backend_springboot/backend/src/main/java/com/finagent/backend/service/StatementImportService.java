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

/** Imports a bank account or credit card statement. The file is never stored; a password only when the user asks, encrypted. */
@Service
@RequiredArgsConstructor
@Slf4j
public class StatementImportService {
    public static final int MAX_BYTES = 5_000_000;

    private final StatementClient client;
    private final TransactionCandidateMapper mapper;
    private final SmartTransactionImportService imports;
    private final JdbcTemplate jdbc;
    private final ProfileService profiles;

    /**
     * @param status   READ, or why the file could not be read
     * @param verified the payments agree with the balances or totals the bank printed
     */
    public record Result(String status, String message, boolean card, boolean verified, String bank, String accountLast4,
                         LocalDate periodFrom, LocalDate periodTo,
                         int added, int autoApproved, int possibleDuplicates, int alreadyRecorded,
                         List<StatementClient.Unread> unread, int leftOut) {}

    /** Only payments dated inside it are added; an open end is null. */
    public record Period(LocalDate from, LocalDate to) {
        static final Period ALL = new Period(null, null);
        boolean contains(LocalDate day) {
            return (from == null || !day.isBefore(from)) && (to == null || !day.isAfter(to));
        }
    }

    public record Imported(Long id, boolean card, String bank, String accountLast4, LocalDate periodFrom, LocalDate periodTo,
                           int added, int autoApproved, int possibleDuplicates, int alreadyRecorded, int unread,
                           OffsetDateTime importedAt) {}

    /**
     * @param remember keep the typed password, encrypted, if it opens the file
     * @param sender   the bank's name in the email, or null for an upload
     * @param period   payments outside it are counted as leftOut and not added
     * @param trusted  false when the email was not confirmed to come from the bank, so everything needs review
     */
    public Result importStatement(String owner, byte[] pdf, String password, boolean remember, String sender,
                                  boolean trusted, Period period) {
        if (pdf == null || pdf.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a PDF statement");
        }
        if (pdf.length > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The statement must be smaller than 5 MB");
        }
        if (password != null && password.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The password is too long");
        }
        boolean typed = password != null && !password.isEmpty();
        List<String> passwords = new ArrayList<>();
        if (typed) passwords.add(password);
        for (String known : profiles.passwords(owner)) if (!passwords.contains(known)) passwords.add(known);
        StatementClient.Statement statement;
        try {
            statement = client.read(pdf, passwords);
        } catch (RestClientException ex) {
            log.warn("STATEMENT_READ_FAILED: exception={}", ex.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "The extraction service is unavailable. Restart FastAPI and try again.");
        }
        if (typed && remember && Integer.valueOf(0).equals(statement.passwordIndex())) {
            profiles.remember(owner, statement.bank() != null ? statement.bank()
                    : sender != null ? sender : "Bank statement", password);
        }
        if (!"READ".equals(statement.status())) {
            return failed(!typed && "PASSWORD_WRONG".equals(statement.status()) ? "PASSWORD_REQUIRED" : statement.status());
        }

        boolean card = "CARD".equals(statement.type());
        String bank = statement.bank() != null ? statement.bank() : sender;
        String evidence = statement.verified() ? "MATCHED" : "NOT_CHECKED";
        int added = 0, approved = 0, duplicates = 0, recorded = 0, leftOut = 0;
        List<StatementClient.Unread> unread = new ArrayList<>(
                statement.unread().stream().filter(row -> period.contains(row.date())).toList());
        for (var row : statement.rows()) {
            if (!period.contains(OffsetDateTime.parse(row.transactionDate()).toLocalDate())) {
                leftOut++;
                continue;
            }
            String eventId = "stmt-" + row.key();
            // When verified, the statement's own balances or totals prove the amounts.
            var extracted = new HybridExtractionResponse("RULE_BASED", "EXTRACTED",
                    new HybridExtractionResponse.TransactionData(true, eventId, row.amount(), "INR", row.merchant(),
                            row.transactionDate(), row.transactionType(), row.paymentMethod(), "PDF", "DATE_ONLY",
                            row.upiId(), row.referenceNumber(),
                            row.accountLast4() != null ? row.accountLast4() : statement.accountLast4()),
                    "PASSED", List.of(), evidence, row.category(), "LOCAL_RULE");
            SmartTransactionImportService.ImportResult result;
            try {
                result = imports.importCandidate(owner, mapper.normalize(extracted, eventId, SourceType.PDF), evidence,
                        BankAlertVerificationService.Verification.unverified(statement.verified()
                                ? "STATEMENT_BALANCE_CHECKED" : "STATEMENT_NOT_CHECKED"), trusted && statement.verified());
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
                    added, auto_approved, possible_duplicates, already_recorded, unread, card)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (owner_key, file_hash) DO UPDATE SET
                    added = statement_imports.added + EXCLUDED.added,
                    auto_approved = statement_imports.auto_approved + EXCLUDED.auto_approved,
                    possible_duplicates = statement_imports.possible_duplicates + EXCLUDED.possible_duplicates,
                    unread = EXCLUDED.unread, imported_at = CURRENT_TIMESTAMP
                """, owner, Hashes.sha256(java.util.Base64.getEncoder().encodeToString(pdf)), bank,
                statement.accountLast4(), statement.periodFrom(), statement.periodTo(),
                added, approved, duplicates, recorded, unread.size(), card);
        log.info("STATEMENT_IMPORTED: added={}, autoApproved={}, possibleDuplicates={}, alreadyRecorded={}, unread={}",
                added, approved, duplicates, recorded, unread.size());
        return new Result("READ", statement.verified() ? "Statement read"
                : "Statement read, but its payments do not add up to the printed totals. Compare the amounts before approving.",
                card, statement.verified(), bank, statement.accountLast4(),
                statement.periodFrom(), statement.periodTo(), added, approved, duplicates, recorded, unread, leftOut);
    }

    /** A file the user chose is read completely. */
    public Result upload(String owner, byte[] pdf, String password, boolean remember) {
        return importStatement(owner, pdf, password, remember, null, true, Period.ALL);
    }

    public List<Imported> list(String owner) {
        return jdbc.query("""
                SELECT * FROM statement_imports WHERE owner_key = ? ORDER BY imported_at DESC, id DESC LIMIT 50
                """, (rs, n) -> new Imported(rs.getLong("id"), rs.getBoolean("card"), rs.getString("bank"), rs.getString("account_last4"),
                rs.getObject("period_from", LocalDate.class), rs.getObject("period_to", LocalDate.class),
                rs.getInt("added"), rs.getInt("auto_approved"), rs.getInt("possible_duplicates"),
                rs.getInt("already_recorded"), rs.getInt("unread"),
                rs.getObject("imported_at", OffsetDateTime.class)), owner);
    }

    static Result failed(String status) {
        return new Result(status, problem(status), false, false, null, null, null, null, 0, 0, 0, 0, List.of(), 0);
    }

    static String problem(String status) {
        return switch (status) {
            case "PASSWORD_REQUIRED" -> "This statement is locked and your profile did not open it. Enter its password.";
            case "PASSWORD_WRONG" -> "That password did not open the statement. Check the bank's email for the format.";
            case "EMAIL_DELETED" -> "This email is no longer in Gmail. Upload the PDF in Connections instead.";
            case "NO_TEXT" -> "This PDF is a scanned image, which FinPilot cannot read yet.";
            case "TOO_LARGE" -> "This statement is too long. Download a shorter period.";
            case "CARD_STATEMENT" -> "The card statement opened, but FinPilot could not find its payments. This bank's layout is not supported yet.";
            case "NOT_RECOGNIZED" -> "FinPilot could not find transactions with a running balance in this PDF.";
            default -> "This file could not be read as a PDF.";
        };
    }
}
