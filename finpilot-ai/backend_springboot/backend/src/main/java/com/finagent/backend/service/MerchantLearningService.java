package com.finagent.backend.service;

import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.enums.TransactionType;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class MerchantLearningService {
    private final JdbcTemplate jdbcTemplate;
    private final CommunityMerchantService community;

    public static final Set<String> EXPENSE_CATEGORIES = Set.of(
            "GROCERIES", "FOOD_AND_DINING", "SHOPPING", "FUEL", "TRANSPORT",
            "TRAVEL", "ENTERTAINMENT", "UTILITIES", "HEALTHCARE", "ELECTRONICS",
            "EDUCATION", "PERSONAL_CARE", "OTHER"
    );

    public static String key(String merchant) {
        if (merchant == null || merchant.contains("@") || merchant.contains("**")) {
            return null;
        }

        String value = merchant.toUpperCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();

        if (value.length() < 2 || value.length() > 255
                || Set.of("UNKNOWN", "UNKNOWN MERCHANT", "NA", "N A", "OTHER",
                "TEST MERCHANT").contains(value)
                || value.codePoints().noneMatch(Character::isLetter)) {
            return null;
        }

        return value;
    }

    // Same account row and lock ordering as AutoApprovalService.lockOwner().
    // Call inside an active transaction, before loading or locking pending rows.
    public void lockOwner(String ownerKey) {
        jdbcTemplate.queryForObject(
                "SELECT id FROM app_users WHERE owner_key = ? FOR UPDATE",
                Long.class, ownerKey
        );
    }

    public String apply(String ownerKey, String merchant, String currentCategory) {
        String normalized = key(merchant);
        if (normalized == null || currentCategory == null
                || !(EXPENSE_CATEGORIES.contains(currentCategory)
                || "UNCATEGORIZED".equals(currentCategory))) {
            return currentCategory;
        }

        return jdbcTemplate.query("""
                SELECT category FROM merchant_category_preferences
                WHERE owner_key = ? AND merchant_key = ?
                """, (rs, n) -> rs.getString(1), ownerKey, normalized)
                .stream().filter(EXPENSE_CATEGORIES::contains)
                .findFirst().orElse(currentCategory);
    }

    public record CategoryResolution(String category, String source) {}

    // Preserve existing personal-only apply(...) API for callers without payment context.
    // Shared categorization is safe only for an eligible registered card descriptor.
    public CategoryResolution resolve(String ownerKey, String merchant, String currentCategory, String paymentMethod) {
        return resolve(ownerKey, merchant, currentCategory, paymentMethod, null);
    }

    // A UPI ID identifies one payee; a display name can be shared by unrelated shops.
    private static String upiKey(String upiId) {
        return upiId == null || upiId.isBlank() ? null : "UPI:" + upiId.strip().toLowerCase(Locale.ROOT);
    }

    private String personal(String ownerKey, String merchantKey) {
        return merchantKey == null ? null : jdbcTemplate.query("""
                SELECT category FROM merchant_category_preferences
                WHERE owner_key=? AND merchant_key=?
                """, (rs, n) -> rs.getString(1), ownerKey, merchantKey)
                .stream().filter(EXPENSE_CATEGORIES::contains).findFirst().orElse(null);
    }

    public CategoryResolution resolve(String ownerKey, String merchant, String currentCategory,
                                      String paymentMethod, String upiId) {
        if (currentCategory == null || !(EXPENSE_CATEGORIES.contains(currentCategory)
                || "UNCATEGORIZED".equals(currentCategory))) {
            return new CategoryResolution(currentCategory, "LOCAL_RULE");
        }

        String byUpiId = personal(ownerKey, upiKey(upiId));
        if (byUpiId != null) return new CategoryResolution(byUpiId, "PERSONAL");
        String normalized = key(merchant);
        if (normalized != null) {
            String personal = jdbcTemplate.query("""
                    SELECT category FROM merchant_category_preferences
                    WHERE owner_key=? AND merchant_key=?
                    """,(rs,n)->rs.getString(1),ownerKey,normalized)
                    .stream().filter(EXPENSE_CATEGORIES::contains).findFirst().orElse(null);

            if (personal != null) return new CategoryResolution(personal,"PERSONAL");

            var shared = community.suggest(merchant,paymentMethod);
            if (shared != null) return new CategoryResolution(shared.category(),shared.source());
        }
        return new CategoryResolution(currentCategory,
                "UNCATEGORIZED".equals(currentCategory) ? "UNCATEGORIZED" : "LOCAL_RULE");
    }

    public void registerImport(PendingTransaction pending, String evidence, String source) {
        community.registerImport(pending,evidence,source);
    }

    public void registerHistorical(String owner,long id,Long version,String storedMerchant,
                                   String extractedMerchant,String method) {
        community.registerHistorical(owner,id,version,storedMerchant,extractedMerchant,method);
    }

    @Transactional
    public int applySharedPending(String owner) {
        lockOwner(owner);
        int updated=0;
        for (var row:community.uncategorizedBindings(owner)) {
            var category=resolve(owner,row.merchant(),row.category(),row.paymentMethod());
            if (EXPENSE_CATEGORIES.contains(category.category())
                    && community.applyDefault(owner,row,category.category(),category.source())) updated++;
        }
        return updated;
    }

    // Called after a user actually changes a pending expense category.
    // Must run in the caller's account-locked review transaction.
    public void learnEdited(PendingTransaction pending) {
        if (pending.isSynthetic()
                || pending.getTransactionType() != TransactionType.DEBIT) {
            return;
        }

        learnExplicit(pending.getOwnerKey(), pending.getMerchant(),
                pending.getCategory(), pending.getUpiId());
        // A correction is an explicit vote only for eligible imported card debits
        // and only after the account has opted in. Approval/manual expenses never vote.
        community.recordCorrection(pending);
    }

    // Approving an entry is not an explicit change to an existing merchant rule.
    // In particular, approving an old UNCATEGORIZED row cannot delete a rule.
    public void learnApproved(PendingTransaction pending) {
        if (pending.isSynthetic()
                || pending.getTransactionType() != TransactionType.DEBIT) {
            return;
        }

        // A suggested category must not silently become a permanent private preference.
        if (community.sharedOrigin(pending.getId())) return;

        String normalized = pending.getUpiId() != null
                ? upiKey(pending.getUpiId()) : key(pending.getMerchant());
        String category = expenseCategory(pending.getCategory());

        if (normalized == null || category == null) {
            return;
        }

        jdbcTemplate.update("""
                INSERT INTO merchant_category_preferences
                    (owner_key, merchant_key, category, updated_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (owner_key, merchant_key) DO NOTHING
                """, pending.getOwnerKey(), normalized, category);
    }

    // Used by explicit category corrections and manually entered expenses.
    // Both callers hold the account lock and have an active transaction.
    public void learnExplicit(String ownerKey, String merchant, String category) {
        learnExplicit(ownerKey, merchant, category, null);
    }

    public void learnExplicit(String ownerKey, String merchant, String category, String upiId) {
        String normalized = upiId != null ? upiKey(upiId) : key(merchant);
        String canonical = expenseCategory(category);

        if (normalized == null || canonical == null) {
            return;
        }

        jdbcTemplate.update("""
                INSERT INTO merchant_category_preferences
                    (owner_key, merchant_key, category, updated_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (owner_key, merchant_key) DO UPDATE SET
                    category = EXCLUDED.category,
                    updated_at = CURRENT_TIMESTAMP
                """, ownerKey, normalized, canonical);

        applyToUncategorizedPending(ownerKey, normalized, canonical);
    }

    private static String expenseCategory(String category) {
        if (category == null) {
            return null;
        }

        String canonical = category.strip().toUpperCase(Locale.ROOT);

        return EXPENSE_CATEGORIES.contains(canonical) ? canonical : null;
    }

    // Only fill empty categories on matching real pending debits.
    // No approved/rejected rows or manually chosen non-empty categories are changed.
    // Match in Java to use exactly the same Unicode-aware normalization as imports.
    private void applyToUncategorizedPending(
            String ownerKey, String merchantKey, String category) {

        var rows = jdbcTemplate.query("""
                SELECT id, merchant, upi_id, version
                FROM pending_transactions
                WHERE owner_key = ?
                  AND synthetic = false
                  AND status = 'REVIEW_REQUIRED'
                  AND transaction_type = 'DEBIT'
                  AND category = 'UNCATEGORIZED'
                ORDER BY id
                """, (rs, n) -> new PendingMatch(
                rs.getLong("id"),
                rs.getString("merchant"),
                rs.getString("upi_id"),
                rs.getObject("version", Long.class)
        ), ownerKey);

        for (PendingMatch row : rows) {
            if (!merchantKey.equals(row.upiId() != null ? upiKey(row.upiId()) : key(row.merchant()))) {
                continue;
            }

            // Guard against concurrent changes and invalidate stale UI snapshots.
            jdbcTemplate.update("""
                    UPDATE pending_transactions
                    SET category = ?, version = COALESCE(version, 0) + 1
                    WHERE id = ? AND owner_key = ?
                      AND merchant = ?
                      AND version IS NOT DISTINCT FROM ?
                      AND synthetic = false
                      AND status = 'REVIEW_REQUIRED'
                      AND transaction_type = 'DEBIT'
                      AND category = 'UNCATEGORIZED'
                    """, category, row.id(), ownerKey, row.merchant(), row.version());
        }
    }

    private record PendingMatch(long id, String merchant, String upiId, Long version) {}
}
