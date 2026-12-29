package com.finagent.backend.service;

import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionType;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class CommunityMerchantService {
    private final JdbcTemplate jdbc;
    private static final Set<String> CARD_METHODS = Set.of("CREDIT_CARD", "DEBIT_CARD", "CARD");

    public record Settings(boolean optedIn) {}
    public record Suggestion(String category, String source) {}
    public record Candidate(long id, Long version, String merchant, String category, boolean contributed) {}
    public record Binding(long id, Long version, String merchant, String category, String paymentMethod) {}
    private record Alias(long merchantId, String key) {}

    private void lockOwner(String owner) {
        jdbc.queryForObject("SELECT id FROM app_users WHERE owner_key=? FOR UPDATE", Long.class, owner);
    }

    public Settings settings(String owner) {
        return new Settings(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM merchant_community_consents
                              WHERE owner_key=? AND opted_in)
                """, Boolean.class, owner)));
    }

    @Transactional
    public Settings saveSettings(String owner, boolean enabled) {
        lockOwner(owner);
        jdbc.update("""
                INSERT INTO merchant_community_consents(owner_key,opted_in,updated_at)
                VALUES (?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT(owner_key) DO UPDATE SET
                    opted_in=EXCLUDED.opted_in, updated_at=CURRENT_TIMESTAMP
                """, owner, enabled);
        if (!enabled) {
            jdbc.update("DELETE FROM merchant_category_votes WHERE owner_key=?", owner);
        }
        return new Settings(enabled);
    }

    private static boolean card(String method) {
        return method != null && CARD_METHODS.contains(method);
    }

    private Alias alias(String merchant, String method) {
        String key = MerchantLearningService.key(merchant);
        if (!card(method) || key == null) return null;
        return jdbc.query("""
                SELECT a.merchant_id,a.alias_key
                FROM merchant_aliases a JOIN merchant_master m ON m.id=a.merchant_id
                WHERE a.alias_key=? AND m.active
                """, (rs,n)->new Alias(rs.getLong(1),rs.getString(2)), key)
                .stream().findFirst().orElse(null);
    }

    // No contributor identity, vote counts, or insufficient-consensus data returned.
    public Suggestion suggest(String merchant, String method) {
        String key = MerchantLearningService.key(merchant);
        if (!card(method) || key == null) return null;
        return jdbc.query("""
                SELECT COALESCE(m.verified_category,c.category) AS category,
                       CASE WHEN m.verified_category IS NOT NULL THEN 'MASTER'
                            ELSE 'COMMUNITY' END AS source
                FROM merchant_aliases a JOIN merchant_master m ON m.id=a.merchant_id
                LEFT JOIN merchant_community_categories c ON c.merchant_id=m.id
                WHERE a.alias_key=? AND m.active
                  AND COALESCE(m.verified_category,c.category) IS NOT NULL
                """, (rs,n)->new Suggestion(rs.getString(1),rs.getString(2)), key)
                .stream().filter(s->MerchantLearningService.EXPENSE_CATEGORIES.contains(s.category()))
                .findFirst().orElse(null);
    }

    // Caller holds the account lock and a transaction. Identity is bound before any manual edit.
    public void registerImport(PendingTransaction p, String evidence, String source) {
        if (p.isSynthetic() || p.getSource()!=SourceType.GMAIL
                || p.getTransactionType()!=TransactionType.DEBIT
                || p.getPaymentMethod()==null || !"RULE_BASED".equals(p.getExtractionMethod())) return;
        Alias a=alias(p.getMerchant(),p.getPaymentMethod().name());
        if(a==null)return;
        jdbc.update("""
                INSERT INTO merchant_community_imports(pending_id,merchant_id,alias_key,vote_eligible,category_source)
                VALUES (?,?,?,?,?)
                ON CONFLICT(pending_id) DO NOTHING
                """,p.getId(),a.merchantId(),a.key(),"MATCHED".equals(evidence),source);
    }

    // Historical re-check: callers already compared actual email amount, type, payment and date.
    // Only an exact, unchanged original descriptor and a current pending version can be bound.
    @Transactional
    public void registerHistorical(String owner, long id, Long version, String storedMerchant,
                                   String extractedMerchant, String method) {
        Alias a=alias(extractedMerchant,method);
        if(a==null || !a.key().equals(MerchantLearningService.key(storedMerchant)))return;
        lockOwner(owner);
        jdbc.update("""
                INSERT INTO merchant_community_imports(pending_id,merchant_id,alias_key,vote_eligible,category_source)
                SELECT p.id,?,?,TRUE,'LOCAL_RULE'
                FROM pending_transactions p
                WHERE p.id=? AND p.owner_key=? AND p.version IS NOT DISTINCT FROM ?
                  AND p.merchant=? AND p.payment_method=? AND p.synthetic=false
                  AND p.source='GMAIL' AND p.transaction_type='DEBIT'
                  AND p.status='REVIEW_REQUIRED' AND p.extraction_method='RULE_BASED'
                ON CONFLICT(pending_id) DO UPDATE SET vote_eligible=TRUE
                WHERE merchant_community_imports.merchant_id=EXCLUDED.merchant_id
                  AND merchant_community_imports.alias_key=EXCLUDED.alias_key
                """, a.merchantId(),a.key(),id,owner,version,storedMerchant,method);
    }

    public boolean sharedOrigin(long id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM merchant_community_imports
                              WHERE pending_id=? AND category_source IN ('MASTER','COMMUNITY'))
                """,Boolean.class,id));
    }

    // Caller holds the same account lock used by consent changes and imports.
    // The only vote source is an explicit action on the authenticated user's own
    // real, eligible pending card debit. No vote is generated by automatic categorization or approval.
    public boolean recordCorrection(PendingTransaction p) {
        if(p.isSynthetic() || p.getSource()!=SourceType.GMAIL
                || p.getTransactionType()!=TransactionType.DEBIT || p.getPaymentMethod()==null) return false;
        return recordVote(p.getOwnerKey(),p.getId(),p.getVersion(),p.getMerchant(),p.getCategory(),
                p.getPaymentMethod().name());
    }

    private boolean recordVote(String owner,long id,Long version,String merchant,String category,String method) {
        if(category==null || !MerchantLearningService.EXPENSE_CATEGORIES.contains(category)
                || !card(method))return false;
        Alias a=alias(merchant,method);
        if(a==null)return false;
        int changed=jdbc.update("""
                INSERT INTO merchant_category_votes(merchant_id,owner_key,category,updated_at)
                SELECT i.merchant_id,p.owner_key,p.category,CURRENT_TIMESTAMP
                FROM pending_transactions p
                JOIN merchant_community_imports i ON i.pending_id=p.id
                JOIN merchant_community_consents c ON c.owner_key=p.owner_key AND c.opted_in
                JOIN merchant_master m ON m.id=i.merchant_id AND m.active
                JOIN merchant_aliases a ON a.alias_key=i.alias_key AND a.merchant_id=i.merchant_id
                WHERE p.id=? AND p.owner_key=? AND p.version IS NOT DISTINCT FROM ?
                  AND p.merchant=? AND p.category=? AND p.payment_method=?
                  AND i.merchant_id=? AND i.alias_key=? AND i.vote_eligible
                  AND p.synthetic=false AND p.status='REVIEW_REQUIRED'
                  AND p.source='GMAIL' AND p.transaction_type='DEBIT'
                  AND p.extraction_method='RULE_BASED'
                ON CONFLICT(merchant_id,owner_key) DO UPDATE SET
                    category=EXCLUDED.category, updated_at=CURRENT_TIMESTAMP
                """,id,owner,version,merchant,category,method,a.merchantId(),a.key());
        return changed==1;
    }

    // Eligible owned rows. Java uses exactly the same descriptor normalization as imports.
    private List<BoundRow> boundRows(String owner) {
        return jdbc.query("""
                SELECT p.id,p.version,p.merchant,p.category,p.payment_method,i.alias_key,
                    v.category AS voted_category
                FROM pending_transactions p
                JOIN merchant_community_imports i ON i.pending_id=p.id AND i.vote_eligible
                JOIN merchant_master m ON m.id=i.merchant_id AND m.active
                JOIN merchant_aliases a ON a.alias_key=i.alias_key AND a.merchant_id=i.merchant_id
                LEFT JOIN merchant_category_votes v ON v.owner_key=p.owner_key AND v.merchant_id=i.merchant_id
                WHERE p.owner_key=? AND p.synthetic=false AND p.source='GMAIL'
                  AND p.transaction_type='DEBIT' AND p.status='REVIEW_REQUIRED'
                  AND p.extraction_method='RULE_BASED'
                ORDER BY p.id DESC
                """,(rs,n)->new BoundRow(rs.getLong("id"),rs.getObject("version",Long.class),
                        rs.getString("merchant"),rs.getString("category"),rs.getString("payment_method"),
                        rs.getString("alias_key"),rs.getString("voted_category")),owner)
                .stream().filter(r->card(r.method()) && r.aliasKey().equals(MerchantLearningService.key(r.merchant())))
                .toList();
    }
    private record BoundRow(long id,Long version,String merchant,String category,String method,String aliasKey,String votedCategory) {}

    public List<Candidate> candidates(String owner) {
        if(!settings(owner).optedIn())return List.of();
        return boundRows(owner).stream()
                .filter(r->r.category()!=null && MerchantLearningService.EXPENSE_CATEGORIES.contains(r.category()))
                .map(r->new Candidate(r.id(),r.version(),r.merchant(),r.category(),Objects.equals(r.category(),r.votedCategory())))
                .limit(50).toList();
    }

    // For someone who agrees with a preselected category, an optional explicit confirmation.
    @Transactional
    public boolean confirm(String owner,long id,Long version) {
        lockOwner(owner);
        if(!settings(owner).optedIn())throw new ResponseStatusException(HttpStatus.CONFLICT,"Enable community contributions first");
        BoundRow row=boundRows(owner).stream().filter(r->r.id()==id && Objects.equals(r.version(),version))
                .findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.CONFLICT,"Entry is not eligible or changed. Refresh and try again."));
        if(!recordVote(owner,id,version,row.merchant(),row.category(),row.method()))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Select a supported expense category first");
        return true;
    }

    public List<Binding> uncategorizedBindings(String owner) {
        return boundRows(owner).stream().filter(r->"UNCATEGORIZED".equals(r.category()))
                .map(r->new Binding(r.id(),r.version(),r.merchant(),r.category(),r.method())).toList();
    }

    // Caller holds account lock. Never change a categorized, approved, or stale row.
    public boolean applyDefault(String owner, Binding r, String category, String source) {
        if(category==null || !MerchantLearningService.EXPENSE_CATEGORIES.contains(category))return false;
        int changed=jdbc.update("""
                UPDATE pending_transactions SET category=?,version=COALESCE(version,0)+1
                WHERE id=? AND owner_key=? AND version IS NOT DISTINCT FROM ?
                  AND merchant=? AND payment_method=? AND category='UNCATEGORIZED'
                  AND synthetic=false AND source='GMAIL' AND transaction_type='DEBIT'
                  AND status='REVIEW_REQUIRED'
                """,category,r.id(),owner,r.version(),r.merchant(),r.paymentMethod());
        if(changed==1)jdbc.update("UPDATE merchant_community_imports SET category_source=? WHERE pending_id=?",source,r.id());
        return changed==1;
    }
}
