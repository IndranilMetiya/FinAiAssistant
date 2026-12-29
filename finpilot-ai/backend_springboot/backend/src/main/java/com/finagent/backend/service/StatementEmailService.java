package com.finagent.backend.service;

import com.finagent.backend.client.GmailAttachmentClient;
import com.finagent.backend.client.GmailAttachmentClient.Mail;
import com.finagent.backend.client.GmailAttachmentClient.Pdf;
import com.finagent.backend.service.StatementImportService.Period;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Finds statement PDFs that banks emailed, imports them, and keeps the ones that need the user's help. */
@Service
@RequiredArgsConstructor
@Slf4j
public class StatementEmailService {
    private static final String QUERY =
            "has:attachment filename:pdf {subject:statement subject:e-statement subject:estatement} -in:sent";
    private static final Pattern STATEMENT = Pattern.compile("statement", Pattern.CASE_INSENSITIVE);
    private static final Pattern SENTENCE = Pattern.compile("[^.!?\\n]*\\bpassword\\b[^!?\\n]{0,250}", Pattern.CASE_INSENSITIVE);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int PAGE = 50, MAX_PAGES = 5;

    private final GmailService gmail;
    private final GmailAttachmentClient attachments;
    private final StatementImportService statements;
    private final JdbcTemplate jdbc;

    /** @param leftOut payments from other months that these statements also list */
    public record Collected(int statements, int payments, int leftOut) {}

    /** A statement the user can act on. */
    public record Alert(long id, String sender, OffsetDateTime receivedAt, String status, String message, String passwordHint) {}

    private record Row(String messageId, String partId) {}

    /** Statements emailed this month: new ones, and locked ones when the profile or a saved password changed. */
    public Collected collect(String owner, String token, BooleanSupplier active) {
        Instant start = GmailHistoryCursor.monthStart(Instant.now());
        Period period = new Period(start.atZone(IST).toLocalDate(), null);
        Set<String> messages = search(token, start, null);
        messages.removeAll(jdbc.queryForList(
                "SELECT DISTINCT message_id FROM statement_emails WHERE owner_key = ?", String.class, owner));
        List<Row> rows = new ArrayList<>(messages.stream().map(id -> new Row(id, null)).toList());
        rows.addAll(due(owner, start));
        return read(owner, token, rows, period, active);
    }

    /**
     * Payments of one past month. Its statement usually arrives in the following month, and one
     * that was already read may still list payments that were left out then.
     */
    public Collected collectMonth(String owner, String token, YearMonth month) {
        Set<String> messages = search(token, month.atDay(1).atStartOfDay(IST).toInstant(),
                month.plusMonths(2).atDay(1).atStartOfDay(IST).toInstant());
        messages.removeAll(jdbc.queryForList("""
                SELECT message_id FROM statement_emails WHERE owner_key = ?
                GROUP BY message_id HAVING BOOL_AND(status = 'IGNORED' OR dismissed_at IS NOT NULL)
                """, String.class, owner));
        return read(owner, token, messages.stream().map(id -> new Row(id, null)).toList(),
                new Period(month.atDay(1), month.atEndOfMonth()), () -> true);
    }

    private Set<String> search(String token, Instant from, Instant before) {
        String query = QUERY + " after:" + (from.getEpochSecond() - 1)
                + (before == null ? "" : " before:" + before.getEpochSecond());
        Set<String> messages = new LinkedHashSet<>();
        String page = null;
        for (int i = 0; i < MAX_PAGES; i++) {
            var list = gmail.getMessages(token, PAGE, query, page);
            if (list.messages() != null) list.messages().forEach(m -> messages.add(m.id()));
            page = list.nextPageToken();
            if (page == null || page.isBlank()) break;
        }
        return messages;
    }

    private Collected read(String owner, String token, List<Row> rows, Period period, BooleanSupplier active) {
        int read = 0, payments = 0, leftOut = 0;
        for (Row row : rows) {
            if (!active.getAsBoolean()) break;
            for (var result : attempt(owner, token, row.messageId(), row.partId(), period)) {
                read++;
                payments += result.added() + result.autoApproved() + result.possibleDuplicates();
                leftOut += result.leftOut();
            }
        }
        log.info("STATEMENT_EMAILS: found={}, read={}, payments={}, leftOut={}", rows.size(), read, payments, leftOut);
        return new Collected(read, payments, leftOut);
    }

    // One email that fails must not stop the others. Nothing is recorded for it, so the next sync tries again.
    private List<StatementImportService.Result> attempt(String owner, String token, String message, String part, Period period) {
        try {
            return process(owner, token, message, part, null, false, period).stream()
                    .filter(r -> "READ".equals(r.status())).toList();
        } catch (ResponseStatusException ex) {
            throw ex; // The extraction service is down; every other statement would fail too.
        } catch (RuntimeException ex) {
            log.warn("STATEMENT_EMAIL_FAILED: exception={}", ex.getClass().getSimpleName());
            return List.of();
        }
    }

    public StatementImportService.Result retry(String owner, String token, long id, String password, boolean remember) {
        Row row = jdbc.query("SELECT message_id, part_id FROM statement_emails WHERE id = ? AND owner_key = ?",
                (rs, n) -> new Row(rs.getString(1), rs.getString(2)), id, owner).stream().findFirst().orElseThrow(StatementEmailService::missing);
        return process(owner, token, row.messageId(), row.partId(), password, remember, Period.ALL).getFirst();
    }

    public List<Alert> alerts(String owner) {
        return jdbc.query("""
                SELECT * FROM statement_emails
                WHERE owner_key = ? AND status NOT IN ('READ', 'IGNORED') AND dismissed_at IS NULL
                ORDER BY received_at DESC NULLS LAST, id DESC LIMIT 50
                """, (rs, n) -> new Alert(rs.getLong("id"), rs.getString("sender"),
                rs.getObject("received_at", OffsetDateTime.class), rs.getString("status"),
                StatementImportService.problem(rs.getString("status")), rs.getString("password_hint")), owner);
    }

    public void dismiss(String owner, long id) {
        if (jdbc.update("UPDATE statement_emails SET dismissed_at = CURRENT_TIMESTAMP WHERE id = ? AND owner_key = ?", id, owner) == 0) {
            throw missing();
        }
    }

    private List<Row> due(String owner, Instant receivedSince) {
        return jdbc.query("""
                SELECT e.message_id, e.part_id FROM statement_emails e JOIN app_users u ON u.owner_key = e.owner_key
                WHERE e.owner_key = ? AND e.status IN ('PASSWORD_REQUIRED', 'PASSWORD_WRONG') AND e.dismissed_at IS NULL
                  AND e.received_at >= ?
                  AND (EXISTS (SELECT 1 FROM user_profiles p WHERE p.user_id = u.id AND p.updated_at > e.checked_at)
                    OR EXISTS (SELECT 1 FROM statement_passwords s WHERE s.user_id = u.id AND s.created_at > e.checked_at))
                ORDER BY e.id
                """, (rs, n) -> new Row(rs.getString(1), rs.getString(2)), owner, receivedSince.atOffset(ZoneOffset.UTC));
    }

    private List<StatementImportService.Result> process(String owner, String token, String message, String onlyPart,
                                                        String password, boolean remember, Period period) {
        Mail mail = attachments.read(token, message);
        if (mail == null) {
            if (onlyPart == null) return List.of();
            save(owner, message, onlyPart, null, "EMAIL_DELETED");
            return List.of(StatementImportService.failed("EMAIL_DELETED"));
        }
        if (!BankSenders.isBank(mail.sender()) || mail.pdfs().isEmpty()
                || mail.subject() == null || !STATEMENT.matcher(mail.subject()).find()) {
            save(owner, message, "", mail, "IGNORED");
            return onlyPart == null ? List.of() : List.of(StatementImportService.failed("UNREADABLE"));
        }

        List<StatementImportService.Result> results = new ArrayList<>();
        for (Pdf pdf : mail.pdfs()) {
            if (onlyPart != null && !onlyPart.equals(pdf.partId())) continue;
            StatementImportService.Result result;
            if (pdf.size() > StatementImportService.MAX_BYTES) result = StatementImportService.failed("TOO_LARGE");
            else result = statements.importStatement(owner, attachments.download(token, message, pdf),
                        password, remember, label(mail.sender()), mail.authenticated(), period);
            save(owner, message, pdf.partId(), mail, result.status());
            results.add(result);
        }
        if (results.isEmpty()) {
            save(owner, message, onlyPart, mail, "UNREADABLE");
            return List.of(StatementImportService.failed("UNREADABLE"));
        }
        // Banks often attach terms or a leaflet next to the statement.
        jdbc.update("""
                UPDATE statement_emails e SET status = 'IGNORED'
                WHERE owner_key = ? AND message_id = ? AND status IN ('NOT_RECOGNIZED', 'NO_TEXT', 'TOO_LARGE')
                  AND EXISTS (SELECT 1 FROM statement_emails r
                              WHERE r.owner_key = e.owner_key AND r.message_id = e.message_id AND r.status = 'READ')
                """, owner, message);
        return results;
    }

    private void save(String owner, String message, String part, Mail mail, String status) {
        jdbc.update("""
                INSERT INTO statement_emails (owner_key, message_id, part_id, sender, received_at, status, password_hint)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (owner_key, message_id, part_id) DO UPDATE SET
                    status = EXCLUDED.status, checked_at = clock_timestamp()
                """, owner, message, part, mail == null ? null : label(mail.sender()),
                mail == null || mail.receivedAt() == null ? null : mail.receivedAt().atOffset(ZoneOffset.UTC),
                status, mail == null || "IGNORED".equals(status) ? null : hint(mail.text()));
    }

    /** "State Bank of India <x@sbi.bank.in>" becomes "State Bank of India". */
    static String label(String sender) {
        if (sender == null) return null;
        int address = sender.indexOf('<');
        String name = address < 0 ? "" : sender.substring(0, address).replace("\"", "").strip();
        if (name.isEmpty()) name = sender.substring(sender.indexOf('@') + 1).replace(">", "").strip();
        return name.substring(0, Math.min(80, name.length()));
    }

    /** The sentence in which the bank explains its password format. */
    static String hint(String text) {
        if (text == null) return null;
        var match = SENTENCE.matcher(text.replaceAll("[\\t\\u00a0 ]+", " "));
        String best = null;
        while (match.find()) {
            String found = match.group().strip();
            // Prefer the format over "never share your password".
            if (best == null || (!best.matches("(?is).*(digit|birth|dob|letter|customer id|crn).*")
                    && found.matches("(?is).*(digit|birth|dob|letter|customer id|crn).*"))) best = found;
        }
        return best == null || best.isEmpty() ? null : best.substring(0, Math.min(400, best.length()));
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Statement not found");
    }
}
