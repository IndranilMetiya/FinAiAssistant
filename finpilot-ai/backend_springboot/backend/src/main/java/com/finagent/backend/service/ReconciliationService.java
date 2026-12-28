package com.finagent.backend.service;

import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.SourceType;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * One payment can produce several alerts (SMS, email). This keeps it one transaction.
 *
 * Alerts are linked automatically by a shared bank reference. A statement lists every
 * payment of its account exactly once, so an alert for that account with the same day,
 * amount and direction is one of its rows. Anything weaker is flagged for the user.
 */
@Service
@RequiredArgsConstructor
public class ReconciliationService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int SEARCH_DAYS = 3;

    private final JdbcTemplate jdbc;

    public enum Kind { NEW, SAME_PAYMENT, POSSIBLE_DUPLICATE }

    public record Target(Long pendingId, Long transactionId, String status, String merchant,
                         OffsetDateTime date, String timeSource, Set<String> references,
                         String accountLast4, boolean hasSameSource, boolean onStatement) {}

    public record Decision(Kind kind, Target target) {}

    public record Review(Long pendingId, String sources, Duplicate duplicate) {}

    public record Duplicate(String merchant, BigDecimal amount, OffsetDateTime transactionDate,
                            String source, boolean confirmed) {}

    public boolean eventKnown(String owner, SourceType type, String eventId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM transaction_sources
                               WHERE owner_key = ? AND source_type = ? AND source_event_id = ?)
                """, Boolean.class, owner, type.name(), eventId));
    }

    /** The caller holds the account lock. */
    public Decision decide(String owner, TransactionCandidateResponse c) {
        boolean statementRow = c.source() == SourceType.PDF;
        // Two rows of a statement are never the same payment.
        List<Target> targets = findTargets(owner, c).stream()
                .filter(t -> !(statementRow && t.onStatement())).toList();

        if (c.referenceNumber() != null) {
            var same = targets.stream().filter(t -> t.references().contains(c.referenceNumber()))
                    .min(Comparator.comparing((Target t) -> "REJECTED".equals(t.status())));
            if (same.isPresent()) return new Decision(Kind.SAME_PAYMENT, same.get());
        }

        var onStatement = targets.stream()
                .filter(t -> !"REJECTED".equals(t.status()))
                .filter(t -> !t.hasSameSource() && (statementRow || t.onStatement()))
                .filter(t -> sameAccount(t, c) && sameDay(t, c) && !differentReferences(t, c))
                .min(Comparator.comparing(t -> Duration.between(t.date(), c.transactionDate()).abs()));
        if (onStatement.isPresent()) return new Decision(Kind.SAME_PAYMENT, onStatement.get());

        return targets.stream()
                .filter(t -> !"REJECTED".equals(t.status()))
                .filter(t -> mayBeSame(t, c))
                .min(Comparator.comparing(Target::hasSameSource)
                        .thenComparing(t -> Duration.between(t.date(), c.transactionDate()).abs()))
                .map(t -> new Decision(Kind.POSSIBLE_DUPLICATE, t))
                .orElseGet(() -> new Decision(Kind.NEW, null));
    }

    private static boolean mayBeSame(Target t, TransactionCandidateResponse c) {
        if (differentReferences(t, c)) return false;
        if (t.accountLast4() != null && c.accountLast4() != null && !sameAccount(t, c)) return false;

        Duration gap = Duration.between(t.date(), c.transactionDate()).abs();
        // A card statement can show the day after the alert, so ask instead of adding it twice.
        if (!t.hasSameSource() && c.paymentMethod() == PaymentMethod.CREDIT_CARD && sameAccount(t, c)
                && (c.source() == SourceType.PDF || t.onStatement()) && daysApart(t, c) <= 1) return true;
        if (t.hasSameSource()) {
            // The same bank rarely repeats an alert, so ask only when nearly everything agrees.
            String merchant = MerchantLearningService.key(c.merchant());
            return merchant != null && merchant.equals(MerchantLearningService.key(t.merchant()))
                    && gap.compareTo(Duration.ofMinutes(10)) <= 0;
        }
        if ("BANK_REPORTED".equals(t.timeSource()) && "BANK_REPORTED".equals(c.transactionTimeSource().name())) {
            return gap.compareTo(Duration.ofMinutes(5)) <= 0;
        }
        return sameDay(t, c);
    }

    // Two different 12-digit UPI/IMPS references are two different payments.
    private static boolean differentReferences(Target t, TransactionCandidateResponse c) {
        return isBankReference(c.referenceNumber()) && !t.references().contains(c.referenceNumber())
                && t.references().stream().anyMatch(ReconciliationService::isBankReference);
    }

    // Some alerts print only the last three digits.
    private static boolean sameAccount(Target t, TransactionCandidateResponse c) {
        return t.accountLast4() != null && c.accountLast4() != null
                && (t.accountLast4().endsWith(c.accountLast4()) || c.accountLast4().endsWith(t.accountLast4()));
    }

    private static boolean sameDay(Target t, TransactionCandidateResponse c) {
        return daysApart(t, c) == 0;
    }

    private static long daysApart(Target t, TransactionCandidateResponse c) {
        return Math.abs(ChronoUnit.DAYS.between(t.date().atZoneSameInstant(IST).toLocalDate(),
                c.transactionDate().atZoneSameInstant(IST).toLocalDate()));
    }

    private static boolean isBankReference(String value) {
        return value != null && value.matches("[0-9]{12}");
    }

    private List<Target> findTargets(String owner, TransactionCandidateResponse c) {
        OffsetDateTime from = c.transactionDate().minusDays(SEARCH_DAYS);
        OffsetDateTime to = c.transactionDate().plusDays(SEARCH_DAYS);
        return jdbc.query("""
                SELECT p.id AS pending_id, NULL::bigint AS transaction_id, p.status, p.merchant,
                       p.transaction_date AS happened_at, p.transaction_time_source, p.account_last4,
                       CONCAT_WS(',', p.reference_number, (SELECT STRING_AGG(s.reference_number, ',')
                           FROM transaction_sources s WHERE s.pending_id = p.id)) AS refs,
                       EXISTS (SELECT 1 FROM transaction_sources s
                               WHERE s.pending_id = p.id AND s.source_type = ?) AS same_source,
                       EXISTS (SELECT 1 FROM transaction_sources s
                               WHERE s.pending_id = p.id AND s.source_type = 'PDF') AS on_statement
                FROM pending_transactions p
                WHERE p.owner_key = ? AND p.synthetic = FALSE AND p.amount = ?
                  AND p.transaction_type = ? AND p.transaction_date BETWEEN ? AND ?
                UNION ALL
                SELECT NULL, t.id, 'APPROVED', t.merchant,
                       t.transaction_date AT TIME ZONE 'Asia/Kolkata', t.transaction_time_source, t.account_last4,
                       CONCAT_WS(',', t.reference_number, (SELECT STRING_AGG(s.reference_number, ',')
                           FROM transaction_sources s WHERE s.transaction_id = t.id)),
                       EXISTS (SELECT 1 FROM transaction_sources s
                               WHERE s.transaction_id = t.id AND s.source_type = ?),
                       EXISTS (SELECT 1 FROM transaction_sources s
                               WHERE s.transaction_id = t.id AND s.source_type = 'PDF')
                FROM transactions t
                WHERE t.owner_key = ? AND t.synthetic = FALSE AND t.amount = ?
                  AND t.transaction_type = ?
                  AND t.transaction_date AT TIME ZONE 'Asia/Kolkata' BETWEEN ? AND ?
                  AND NOT EXISTS (SELECT 1 FROM pending_transactions p WHERE p.approved_transaction_id = t.id)
                """, (rs, n) -> new Target(
                        rs.getObject("pending_id", Long.class), rs.getObject("transaction_id", Long.class),
                        rs.getString("status"), rs.getString("merchant"),
                        rs.getObject("happened_at", OffsetDateTime.class), rs.getString("transaction_time_source"),
                        Arrays.stream(rs.getString("refs").split(",")).filter(r -> !r.isBlank())
                                .collect(Collectors.toSet()),
                        rs.getString("account_last4"), rs.getBoolean("same_source"),
                        rs.getBoolean("on_statement")),
                c.source().name(), owner, c.amount(), c.transactionType().name(), from, to,
                c.source().name(), owner, c.amount(), c.transactionType().name(), from, to);
    }

    public void registerPending(String owner, Long pendingId, TransactionCandidateResponse c) {
        addSource(owner, pendingId, null, c);
    }

    /** Record another alert for a payment that is already known. No new transaction is created. */
    public void attach(String owner, Target target, TransactionCandidateResponse c) {
        addSource(owner, target.pendingId(), target.transactionId(), c);
        fillIdentifiers(owner, target.pendingId(), target.transactionId(),
                c.upiId(), c.referenceNumber(), c.accountLast4());
    }

    private void addSource(String owner, Long pendingId, Long transactionId, TransactionCandidateResponse c) {
        jdbc.update("""
                INSERT INTO transaction_sources
                    (owner_key, pending_id, transaction_id, source_type, source_event_id, reference_number)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (owner_key, source_type, source_event_id) DO NOTHING
                """, owner, pendingId, transactionId, c.source().name(), c.sourceMessageId(), c.referenceNumber());
    }

    /** Only fills blanks; identifiers already stored are never replaced. */
    public void fillIdentifiers(String owner, Long pendingId, Long transactionId,
                                String upiId, String reference, String last4) {
        if (upiId == null && reference == null && last4 == null) return;
        jdbc.update("""
                UPDATE pending_transactions SET upi_id = COALESCE(upi_id, ?),
                    reference_number = COALESCE(reference_number, ?), account_last4 = COALESCE(account_last4, ?)
                WHERE id = ? AND owner_key = ?
                """, upiId, reference, last4, pendingId, owner);
        jdbc.update("""
                UPDATE transactions SET upi_id = COALESCE(upi_id, ?),
                    reference_number = COALESCE(reference_number, ?), account_last4 = COALESCE(account_last4, ?)
                WHERE owner_key = ? AND (id = ? OR id = (
                    SELECT approved_transaction_id FROM pending_transactions WHERE id = ? AND owner_key = ?))
                """, upiId, reference, last4, owner, transactionId, pendingId, owner);
    }

    /** Extra details for the review page: which alerts back each entry, and any possible duplicate. */
    public List<Review> reviewDetails(String owner) {
        return jdbc.query("""
                SELECT p.id,
                       (SELECT STRING_AGG(DISTINCT s.source_type, ',') FROM transaction_sources s
                        WHERE s.pending_id = p.id) AS sources,
                       COALESCE(d.id, t.id) AS duplicate_id,
                       COALESCE(d.merchant, t.merchant) AS merchant, COALESCE(d.amount, t.amount) AS amount,
                       COALESCE(d.transaction_date, t.transaction_date AT TIME ZONE 'Asia/Kolkata') AS happened_at,
                       COALESCE(d.source, t.source) AS source,
                       COALESCE(d.status = 'APPROVED', TRUE) AS confirmed
                FROM pending_transactions p
                LEFT JOIN pending_transactions d ON d.id = p.duplicate_of_pending_id AND d.status <> 'REJECTED'
                LEFT JOIN transactions t ON t.id = p.duplicate_of_transaction_id
                WHERE p.owner_key = ? AND p.synthetic = FALSE AND p.status = 'REVIEW_REQUIRED'
                """, (rs, n) -> new Review(rs.getLong("id"), rs.getString("sources"),
                rs.getObject("duplicate_id") == null ? null : new Duplicate(rs.getString("merchant"),
                        rs.getBigDecimal("amount"), rs.getObject("happened_at", OffsetDateTime.class),
                        rs.getString("source"), rs.getBoolean("confirmed"))), owner);
    }

    public boolean hasOpenDuplicate(Long pendingId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM pending_transactions p
                    LEFT JOIN pending_transactions d ON d.id = p.duplicate_of_pending_id
                    WHERE p.id = ? AND (p.duplicate_of_transaction_id IS NOT NULL OR d.status <> 'REJECTED'))
                """, Boolean.class, pendingId));
    }

    private record Flagged(Long version, String status, Long pendingTarget, Long transactionTarget,
                           String upiId, String reference, String last4) {}

    private Flagged lockFlagged(String owner, long pendingId, Long version) {
        jdbc.queryForObject("SELECT id FROM app_users WHERE owner_key = ? FOR UPDATE", Long.class, owner);
        Flagged row = jdbc.query("""
                SELECT version, status, duplicate_of_pending_id, duplicate_of_transaction_id,
                       upi_id, reference_number, account_last4
                FROM pending_transactions WHERE id = ? AND owner_key = ? AND synthetic = FALSE FOR UPDATE
                """, (rs, n) -> new Flagged(rs.getObject(1, Long.class), rs.getString(2),
                rs.getObject(3, Long.class), rs.getObject(4, Long.class),
                rs.getString(5), rs.getString(6), rs.getString(7)), pendingId, owner).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Pending transaction not found"));
        if (!"REVIEW_REQUIRED".equals(row.status()) || !Objects.equals(row.version(), version)
                || (row.pendingTarget() == null && row.transactionTarget() == null)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Transaction has changed. Refresh before continuing.");
        }
        return row;
    }

    /** The user confirmed both alerts are one payment: keep the earlier entry and close this one. */
    @Transactional
    public void merge(String owner, long pendingId, Long version) {
        Flagged row = lockFlagged(owner, pendingId, version);
        if (!hasOpenDuplicate(pendingId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The other entry was rejected. Keep this one as a separate payment instead.");
        }
        jdbc.update("""
                UPDATE transaction_sources SET pending_id = ?, transaction_id = ?
                WHERE pending_id = ? AND owner_key = ?
                """, row.pendingTarget(), row.transactionTarget(), pendingId, owner);
        fillIdentifiers(owner, row.pendingTarget(), row.transactionTarget(),
                row.upiId(), row.reference(), row.last4());
        jdbc.update("""
                UPDATE pending_transactions
                SET duplicate_of_pending_id = ?, duplicate_of_transaction_id = ?, version = COALESCE(version, 0) + 1
                WHERE duplicate_of_pending_id = ? AND owner_key = ? AND id IS DISTINCT FROM ?
                """, row.pendingTarget(), row.transactionTarget(), pendingId, owner, row.pendingTarget());
        jdbc.update("""
                UPDATE pending_transactions
                SET status = 'REJECTED', reviewed_at = CURRENT_TIMESTAMP, version = COALESCE(version, 0) + 1,
                    duplicate_of_pending_id = NULL, duplicate_of_transaction_id = NULL
                WHERE id = ? AND owner_key = ?
                """, pendingId, owner);
    }

    /** The user confirmed these are two different payments. */
    @Transactional
    public void keepSeparate(String owner, long pendingId, Long version) {
        lockFlagged(owner, pendingId, version);
        jdbc.update("""
                UPDATE pending_transactions
                SET duplicate_of_pending_id = NULL, duplicate_of_transaction_id = NULL,
                    version = COALESCE(version, 0) + 1
                WHERE id = ? AND owner_key = ?
                """, pendingId, owner);
    }
}
