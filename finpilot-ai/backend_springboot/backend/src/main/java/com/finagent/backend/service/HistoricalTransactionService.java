package com.finagent.backend.service;

import com.finagent.backend.client.RuleOnlyAiClient;
import com.finagent.backend.dto.response.TransactionCandidateResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class HistoricalTransactionService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final Set<String> AMOUNT_STATUSES = Set.of("MATCHED","MISMATCH","AMBIGUOUS","NOT_FOUND","NOT_CHECKED");
    private final JdbcTemplate jdbc;
    private final GmailService gmailService;
    private final RuleOnlyAiClient ruleOnlyAiClient;
    private final TransactionCandidateMapper mapper;
    private final BankAlertVerificationService bankVerifier;
    private final MerchantLearningService learning;
    private final AutoApprovalService preferences;
    private final ReconciliationService reconciliation;

    private record Existing(Long id, Long version, String sourceMessageId, String merchant,
                            BigDecimal amount, String category, String status, String paymentMethod,
                            String transactionType, OffsetDateTime date, String timeSource) {}

    private List<Existing> entries(String owner, long after, int limit) {
        return jdbc.query("""
                SELECT id, version, source_message_id, merchant, amount, category, status,
                       payment_method, transaction_type, transaction_date, transaction_time_source
                FROM pending_transactions
                WHERE owner_key=? AND synthetic=false AND source='GMAIL'
                  AND status IN ('REVIEW_REQUIRED','APPROVED') AND id>?
                ORDER BY id LIMIT ?
                """, (rs,n) -> new Existing(rs.getLong("id"), rs.getObject("version",Long.class),
                rs.getString("source_message_id"), rs.getString("merchant"), rs.getBigDecimal("amount"),
                rs.getString("category"), rs.getString("status"), rs.getString("payment_method"),
                rs.getString("transaction_type"), rs.getObject("transaction_date",OffsetDateTime.class),
                rs.getString("transaction_time_source")), owner, after, limit);
    }

    // A bounded read/analysis pass, not an import or approval. Approved records are diagnostics only.
    public Page analyze(String owner, String accessToken, long after, int limit) {
        if (after < 0 || limit < 1 || limit > 5) throw bad("Invalid scan page");
        List<Existing> list = entries(owner, after, limit + 1);
        List<Result> results = new ArrayList<>();
        for (Existing row : list.subList(0, Math.min(limit,list.size()))) {
            Result result;
            try {
                var email = gmailService.getMessageDetails(accessToken, row.sourceMessageId());
                if (email == null || !row.sourceMessageId().equals(email.id()) ||
                        email.body() == null || email.body().isBlank() || email.body().length()>50000) {
                    result = failure(row,"UNSUPPORTED");
                } else {
                    var extraction = ruleOnlyAiClient.extractRuleCandidate(email);
                    if (extraction == null || extraction.data() == null ||
                            !"PASSED".equals(extraction.validationStatus()) ||
                            !"RULE_BASED".equals(extraction.method()) ||
                            !"EXTRACTED".equals(extraction.status()) ||
                            !Boolean.TRUE.equals(extraction.data().isTransaction()) ||
                            !row.sourceMessageId().equals(extraction.data().sourceMessageId())) {
                        result = failure(row,"UNSUPPORTED");
                    } else {
                        var candidate = mapper.normalize(extraction,row.sourceMessageId());
                        String evidence = extraction.amountEvidenceStatus();
                        if (evidence == null || !AMOUNT_STATUSES.contains(evidence)) evidence = "NOT_CHECKED";
                        result = compare(row,candidate,evidence,owner,accessToken,email);
                    }
                }
            } catch (RestClientResponseException ex) {
                result = failure(row,ex.getStatusCode().value()==422 ? "UNSUPPORTED" : "FAILED");
            } catch (RuntimeException ex) {
                result = failure(row,"FAILED");
            }
            // A concurrent edit invalidates this snapshot. Never write it over a newer version.
            int saved = jdbc.update("""
                    INSERT INTO historical_transaction_checks (
                        pending_id,owner_key,checked_version,check_status,amount_evidence_status,
                        source_verification_status,signed_message_fingerprint,proposed_merchant,
                        proposed_category,proposed_date,proposed_time_source,checked_at)
                    SELECT id,owner_key,version,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP
                    FROM pending_transactions
                    WHERE id=? AND owner_key=? AND version IS NOT DISTINCT FROM ? AND status=?
                    ON CONFLICT(pending_id) DO UPDATE SET
                        checked_version=EXCLUDED.checked_version,check_status=EXCLUDED.check_status,
                        amount_evidence_status=EXCLUDED.amount_evidence_status,
                        source_verification_status=EXCLUDED.source_verification_status,
                        signed_message_fingerprint=EXCLUDED.signed_message_fingerprint,
                        proposed_merchant=EXCLUDED.proposed_merchant,proposed_category=EXCLUDED.proposed_category,
                        proposed_date=EXCLUDED.proposed_date,proposed_time_source=EXCLUDED.proposed_time_source,
                        checked_at=CURRENT_TIMESTAMP
                    WHERE historical_transaction_checks.owner_key=EXCLUDED.owner_key
                    """, result.checkStatus(),result.amountEvidenceStatus(),result.sourceVerificationStatus(),
                    result.signatureFingerprint(),result.proposedMerchant(),result.proposedCategory(),
                    result.proposedDate(),result.proposedTimeSource(),row.id(),owner,row.version(),row.status());
            if (saved==0) result=failure(row,"CHANGED");
            // The signature fingerprint is persisted on the server only.
            results.add(new Result(result.id(),result.version(),result.merchant(),result.amount(),result.status(),
                    result.checkStatus(),result.amountEvidenceStatus(),result.sourceVerificationStatus(),null,
                    result.proposedMerchant(),result.proposedCategory(),result.proposedDate(),result.proposedTimeSource(),
                    result.applyAvailable()));
        }
        Long next = list.size()>limit ? list.get(limit-1).id() : null;
        return new Page(results,next);
    }

    private Result compare(Existing row, TransactionCandidateResponse candidate, String evidence,
                           String owner,String token,com.finagent.backend.dto.response.GmailMessageDetailsResponse email) {
        boolean compatible = row.amount().compareTo(candidate.amount()) == 0
                && row.transactionType().equals(candidate.transactionType().name())
                && row.paymentMethod().equals(candidate.paymentMethod().name())
                && row.date().atZoneSameInstant(IST).toLocalDate().equals(candidate.transactionDate().atZoneSameInstant(IST).toLocalDate());
        if (!compatible) return new Result(row.id(),row.version(),row.merchant(),row.amount(),row.status(),
                "STORED_FIELDS_DIFFER",evidence,"NOT_CHECKED",null,null,null,null,null,false);
        // Same payment, so older entries can gain the UPI ID, reference and account digits.
        reconciliation.fillIdentifiers(owner,row.id(),null,candidate.upiId(),
                candidate.referenceNumber(),candidate.accountLast4());
        var verification = bankVerifier.verify(token,owner,email,candidate,evidence);
        String merchant = null, category = null, timeSource = null;
        OffsetDateTime date = null;
        // Only incomplete fields are proposed. An explicit user-entered date or known merchant is never overwritten.
        if ("REVIEW_REQUIRED".equals(row.status()) && "MATCHED".equals(evidence)) {
            // Allow existing pending card alerts to join the community system after
            // rechecking the original mail; never infer identity from a manual edit.
            if ("DEBIT".equals(row.transactionType())) {
                learning.registerHistorical(owner,row.id(),row.version(),row.merchant(),
                        candidate.merchant(),row.paymentMethod());
            }
            if (MerchantLearningService.key(row.merchant()) == null &&
                    ("UNKNOWN MERCHANT".equalsIgnoreCase(row.merchant()) || "UNKNOWN".equalsIgnoreCase(row.merchant()))
                    && MerchantLearningService.key(candidate.merchant()) != null) merchant = candidate.merchant();
            String effective = merchant == null ? row.merchant() : merchant;
            String learnedCategory = learning.apply(owner,effective,"UNCATEGORIZED");
            String proposed = ! "UNCATEGORIZED".equals(learnedCategory) ? learnedCategory :
                    (Objects.equals(MerchantLearningService.key(effective),MerchantLearningService.key(candidate.merchant()))
                            ? candidate.category() : "UNCATEGORIZED");
            if ("UNCATEGORIZED".equals(row.category()) && "DEBIT".equals(row.transactionType())
                    && MerchantLearningService.key(effective)!=null
                    && MerchantLearningService.EXPENSE_CATEGORIES.contains(proposed)) category=proposed;
            if (Set.of("UNKNOWN","DATE_ONLY").contains(row.timeSource())
                    && Set.of("BANK_REPORTED","EMAIL_RECEIVED").contains(candidate.transactionTimeSource().name())) {
                date = candidate.transactionDate();
                timeSource = candidate.transactionTimeSource().name();
            }
        }
        return new Result(row.id(),row.version(),row.merchant(),row.amount(),row.status(),"CHECKED",
                evidence,verification.status(),verification.fingerprint(),merchant,category,date,timeSource,
                merchant!=null||category!=null||date!=null);
    }

    private Result failure(Existing row,String status) {
        return new Result(row.id(),row.version(),row.merchant(),row.amount(),row.status(),status,
                "NOT_CHECKED","NOT_CHECKED",null,null,null,null,null,false);
    }

    // Explicit confirmation; lock and check the same version again. No changes to amount/type/payment/status.
    @Transactional
    public boolean apply(String owner, long id, Long version) {
        preferences.lockOwner(owner);
        int changed = jdbc.update("""
                UPDATE pending_transactions p SET
                    merchant=COALESCE(h.proposed_merchant,p.merchant),
                    category=COALESCE(h.proposed_category,p.category),
                    transaction_date=COALESCE(h.proposed_date,p.transaction_date),
                    transaction_time_source=COALESCE(h.proposed_time_source,p.transaction_time_source),
                    version=COALESCE(p.version,0)+1
                FROM historical_transaction_checks h
                WHERE p.id=? AND p.owner_key=? AND p.synthetic=false AND p.status='REVIEW_REQUIRED'
                  AND p.version IS NOT DISTINCT FROM ? AND h.pending_id=p.id AND h.owner_key=p.owner_key
                  AND h.checked_version IS NOT DISTINCT FROM p.version AND h.check_status='CHECKED'
                  AND h.amount_evidence_status='MATCHED'
                  AND (h.proposed_merchant IS NOT NULL OR h.proposed_category IS NOT NULL OR h.proposed_date IS NOT NULL)
                  AND (h.proposed_merchant IS NULL OR UPPER(p.merchant) IN ('UNKNOWN','UNKNOWN MERCHANT'))
                  AND (h.proposed_category IS NULL OR p.category='UNCATEGORIZED')
                  AND (h.proposed_date IS NULL OR p.transaction_time_source IN ('UNKNOWN','DATE_ONLY'))
                """,id,owner,version);
        if (changed!=1) throw new ResponseStatusException(HttpStatus.CONFLICT,"Transaction changed or no suggestion is available. Scan again.");
        jdbc.update("""
                UPDATE historical_transaction_checks SET check_status='APPLIED',
                   proposed_merchant=NULL,proposed_category=NULL,proposed_date=NULL,proposed_time_source=NULL
                WHERE pending_id=? AND owner_key=?
                """, id,owner);
        return true;
    }

    public record Page(List<Result> results,Long nextAfterId) {}
    public record Result(Long id,Long version,String merchant,BigDecimal amount,String status,
                         String checkStatus,String amountEvidenceStatus,String sourceVerificationStatus,
                         @com.fasterxml.jackson.annotation.JsonIgnore String signatureFingerprint,
                         String proposedMerchant,String proposedCategory,OffsetDateTime proposedDate,
                         String proposedTimeSource,boolean applyAvailable) {}
    private ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST,message); }
}
