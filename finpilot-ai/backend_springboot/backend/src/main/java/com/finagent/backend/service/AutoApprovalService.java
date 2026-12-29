package com.finagent.backend.service;

import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.entity.AppUser;
import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.enums.PendingTransactionStatus;
import com.finagent.backend.repository.AppUserRepository;
import com.finagent.backend.repository.PendingTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AutoApprovalService {
    private final JdbcTemplate jdbcTemplate;
    private final AppUserRepository appUserRepository;
    private final PendingTransactionRepository pendingTransactionRepository;

    @Value("${finpilot.auto-approval.enabled:false}")
    private boolean automaticPostingEnabled;

    private static final BigDecimal DEFAULT_LIMIT = new BigDecimal("2000.00");
    private static final BigDecimal MAX_LIMIT = new BigDecimal("10000.00");

    @Transactional(readOnly = true)
    public Settings getSettings(OidcUser principal) {
        return loadSettings(requireAccount(principal).getId());
    }

    // Shared row lock for settings changes and the final import decision.
    public Long lockOwner(String ownerKey) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM app_users WHERE owner_key = ? FOR UPDATE", Long.class, ownerKey);
    }

    @Transactional
    public Settings saveSettings(OidcUser principal, String mode, String maxAmount) {
        AppUser user = requireAccount(principal);
        if (mode == null || !java.util.Set.of("OFF", "PREVIEW", "AUTOMATIC").contains(mode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid automatic approval mode");
        }
        lockOwner(user.getOwnerKey());
        if ("AUTOMATIC".equals(mode) && !available(user.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Automatic posting requires the server switch and a successful genuine bank signature check");
        }
        BigDecimal limit = validateAmount(maxAmount);
        jdbcTemplate.update("""
                INSERT INTO auto_approval_preferences(user_id, mode, max_amount, updated_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (user_id) DO UPDATE SET mode = EXCLUDED.mode,
                    max_amount = EXCLUDED.max_amount, updated_at = CURRENT_TIMESTAMP
                """, user.getId(), mode, limit);
        return loadSettings(user.getId());
    }

    /** Separate from the mode above, which is about verified alerts from stores never seen before. */
    @Transactional
    public Settings trustKnownMerchants(OidcUser principal, boolean enabled) {
        AppUser user = requireAccount(principal);
        lockOwner(user.getOwnerKey());
        jdbcTemplate.update("""
                INSERT INTO auto_approval_preferences(user_id, mode, max_amount, trust_known_merchants, updated_at)
                VALUES (?, 'OFF', ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (user_id) DO UPDATE SET trust_known_merchants = EXCLUDED.trust_known_merchants,
                    updated_at = CURRENT_TIMESTAMP
                """, user.getId(), DEFAULT_LIMIT, enabled);
        return loadSettings(user.getId());
    }

    public Settings settingsForOwner(String ownerKey) {
        return loadSettings(appUserRepository.findByOwnerKey(ownerKey)
                .orElseThrow(() -> new IllegalArgumentException("Unknown account")).getId());
    }

    private boolean available(Long userId) {
        if (!automaticPostingEnabled) return false;
        Boolean verified = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM historical_transaction_checks h
                    JOIN app_users u ON u.owner_key=h.owner_key
                    WHERE u.id=? AND h.check_status IN ('CHECKED','APPLIED')
                      AND h.amount_evidence_status='MATCHED' AND h.source_verification_status='VERIFIED_DKIM'
                      AND h.signed_message_fingerprint IS NOT NULL
                    UNION ALL
                    SELECT 1 FROM transaction_import_evidence e
                    JOIN app_users u ON u.owner_key=e.owner_key
                    WHERE u.id=? AND e.amount_evidence_status='MATCHED'
                      AND e.source_verification_status='VERIFIED_DKIM' AND e.signed_message_fingerprint IS NOT NULL
                )
                """, Boolean.class, userId, userId);
        return Boolean.TRUE.equals(verified);
    }

    public Settings loadSettings(Long userId) {
        boolean allowed = available(userId);
        return jdbcTemplate.query("""
                SELECT mode, max_amount, trust_known_merchants FROM auto_approval_preferences WHERE user_id = ?
                """, (rs, n) -> new Settings(rs.getString("mode"), rs.getBigDecimal("max_amount"),
                        allowed, rs.getBoolean("trust_known_merchants")), userId)
                .stream().findFirst()
                .orElseGet(() -> new Settings("OFF", DEFAULT_LIMIT, allowed, true));
    }

    public String preliminaryReason(TransactionCandidateResponse c, BigDecimal max) {
        return reason(c.source().name(), c.extractionMethod(), c.merchant(), c.category(),
                c.currency(), c.transactionType().name(), c.paymentMethod().name(),
                c.amount(), c.transactionTimeSource().name(), max);
    }

    private String reason(String source, String method, String merchant, String category,
                          String currency, String type, String payment,
                          BigDecimal amount, String time, BigDecimal max) {
        if (!"GMAIL".equals(source)) return "UNSUPPORTED_SOURCE";
        if (!"RULE_BASED".equals(method)) return "UNSUPPORTED_EXTRACTION";
        if (MerchantLearningService.key(merchant) == null) return "UNKNOWN_MERCHANT";
        if (!MerchantLearningService.EXPENSE_CATEGORIES.contains(category)) return "CATEGORY_UNKNOWN";
        if (!"INR".equals(currency)) return "UNSUPPORTED_CURRENCY";
        if (!"DEBIT".equals(type)) return "UNSUPPORTED_TYPE";
        // The independently verified source pilot supports one credit-card format.
        if (!"CREDIT_CARD".equals(payment)) return "UNSUPPORTED_PAYMENT";
        if (amount == null || amount.signum() <= 0 || amount.compareTo(max) > 0) return "AMOUNT_OUTSIDE_LIMIT";
        if (!"BANK_REPORTED".equals(time)) return "TIME_NOT_BANK_REPORTED";
        return "ELIGIBLE";
    }

    @Transactional(readOnly = true)
    public Preview preview(OidcUser principal) {
        AppUser user = requireAccount(principal);
        Settings settings = loadSettings(user.getId());
        if ("OFF".equals(settings.mode())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Enable preview mode first");
        }
        Map<Long, Evidence> evidence = new HashMap<>();
        jdbcTemplate.query("""
                SELECT pending_id, amount_evidence_status, source_verification_status, decision_reason
                FROM transaction_import_evidence WHERE owner_key = ?
                """, (rs) -> {
            evidence.put(rs.getLong("pending_id"), new Evidence(rs.getString("amount_evidence_status"),
                    rs.getString("source_verification_status"), rs.getString("decision_reason")));
        }, user.getOwnerKey());

        Map<String, Long> counts = new LinkedHashMap<>();
        long total = 0, preliminary = 0, eligible = 0;
        for (PendingTransaction p : pendingTransactionRepository
                .findAllByOwnerKeyAndStatusOrderByCreatedAtDesc(user.getOwnerKey(), PendingTransactionStatus.REVIEW_REQUIRED)) {
            if (p.isSynthetic()) continue;
            total++;
            String check = reason(p.getSource().name(), p.getExtractionMethod(), p.getMerchant(), p.getCategory(),
                    p.getCurrency(), p.getTransactionType().name(), p.getPaymentMethod().name(),
                    p.getAmount(), p.getTransactionTimeSource().name(), settings.maxAmount());
            if ("ELIGIBLE".equals(check) && !Long.valueOf(0).equals(p.getVersion())) check = "PREVIOUSLY_EDITED";
            if ("ELIGIBLE".equals(check)) {
                preliminary++;
                Evidence e = evidence.get(p.getId());
                if (e == null) check = "SOURCE_EVIDENCE_UNAVAILABLE";
                else if (!"MATCHED".equals(e.amount())) check = "AMOUNT_EVIDENCE_REQUIRED";
                else if (!"VERIFIED_DKIM".equals(e.source())) check = "SOURCE_NOT_VERIFIED";
                else if ("POSSIBLE_DUPLICATE".equals(e.decision())) check = "POSSIBLE_DUPLICATE";
                else if ("LEARNED_CATEGORY_CHANGED".equals(e.decision())) check = "LEARNED_CATEGORY_CHANGED";
                else if (!"ELIGIBLE".equals(e.decision())) check = "IMPORT_DECISION_REVIEW";
                else eligible++;
            }
            counts.merge(check, 1L, Long::sum);
        }
        // This is a read-only snapshot of historical decisions, not a command to approve old rows.
        return new Preview(settings.mode(), settings.maxAmount(), total, preliminary, eligible, counts);
    }

    private BigDecimal validateAmount(String value) {
        if (value == null || !value.matches("[0-9]{1,5}(\\.[0-9]{1,2})?")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid maximum transaction amount");
        }
        BigDecimal amount = new BigDecimal(value);
        if (amount.signum() <= 0 || amount.compareTo(MAX_LIMIT) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount must be between 0.01 and 10000");
        }
        return amount.setScale(2);
    }

    private AppUser requireAccount(OidcUser principal) {
        if (principal == null || principal.getIdToken().getIssuer() == null
                || principal.getSubject() == null || principal.getSubject().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google authentication required");
        }
        String key = principal.getIdToken().getIssuer() + "|" + principal.getSubject();
        return appUserRepository.findByOwnerKey(key).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "User account not found"));
    }

    public record Settings(String mode, BigDecimal maxAmount, boolean automaticPostingAvailable,
                           boolean trustKnownMerchants) {}
    public record Preview(String mode, BigDecimal maxAmount, long totalPending, long preliminaryPassed,
                          long eligibleForAutomaticApproval, Map<String, Long> reasonCounts) {}
    private record Evidence(String amount, String source, String decision) {}
}
