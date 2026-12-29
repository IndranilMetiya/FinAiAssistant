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

    // Money moves both ways between people, so these also describe what they send back.
    private static final Set<String> TRANSFERS = Set.of("TRANSFER", "SELF_TRANSFER");

    // Recognized from the bank's own wording. A choice for the same name must not hide them.
    private static final Set<String> BANK_WORDING =
            Set.of("SELF_TRANSFER", "CARD_BILL_PAYMENT", "INVESTMENT_PURCHASE", "INVESTMENT_REDEMPTION");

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
                .stream().filter(category -> rememberable(category) != null).findFirst().orElse(null);
    }

    /** The user reviewed this exact payee before. A shared display name is not enough for a UPI ID. */
    public boolean isKnown(String ownerKey, String merchant, String upiId) {
        return personal(ownerKey, upiId != null ? upiKey(upiId) : key(merchant)) != null;
    }

    public CategoryResolution resolve(String ownerKey, String merchant, String currentCategory,
                                      String paymentMethod, String upiId) {
        if (currentCategory == null || BANK_WORDING.contains(currentCategory)) {
            return new CategoryResolution(currentCategory, "LOCAL_RULE");
        }

        String byUpiId = personal(ownerKey, upiKey(upiId));
        if (byUpiId != null) return new CategoryResolution(byUpiId, "PERSONAL");
        String normalized = key(merchant);
        if (normalized != null) {
            String personal = personal(ownerKey, normalized);

            if (personal != null) return new CategoryResolution(personal,"PERSONAL");

            if ("TRANSFER".equals(currentCategory)) return new CategoryResolution(currentCategory, "LOCAL_RULE");

            var shared = community.suggest(merchant,paymentMethod);
            if (shared != null) return new CategoryResolution(shared.category(),shared.source());
        }
        return new CategoryResolution(currentCategory,
                "UNCATEGORIZED".equals(currentCategory) ? "UNCATEGORIZED" : "LOCAL_RULE");
    }

    /** Money received from someone the user marked as a transfer. Other categories do not carry over. */
    public CategoryResolution resolveReceived(String ownerKey, String merchant, String currentCategory, String upiId) {
        if ("UNCATEGORIZED".equals(currentCategory)) {
            String known = personal(ownerKey, upiKey(upiId));
            if (known == null) known = personal(ownerKey, key(merchant));
            if (known != null && TRANSFERS.contains(known)) return new CategoryResolution(known, "PERSONAL");
        }
        return new CategoryResolution(currentCategory, "LOCAL_RULE");
    }

    // A category on received money is remembered only when it is a transfer:
    // a spending category there means a refund, not what the payee sells.
    private static boolean teaches(PendingTransaction pending) {
        return !pending.isSynthetic() && (pending.getTransactionType() == TransactionType.DEBIT
                || (pending.getCategory() != null && TRANSFERS.contains(pending.getCategory())));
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
        if (!teaches(pending)) {
            return;
        }

        learnExplicit(pending.getOwnerKey(), pending.getMerchant(),
                pending.getCategory(), pending.getUpiId());
        // A correction is an explicit vote only for eligible imported card debits
        // and only after the account has opted in. Approval/manual expenses never vote.
        if (pending.getTransactionType() == TransactionType.DEBIT) community.recordCorrection(pending);
    }

    // Approving an entry is not an explicit change to an existing merchant rule.
    // In particular, approving an old UNCATEGORIZED row cannot delete a rule.
    public void learnApproved(PendingTransaction pending) {
        if (!teaches(pending)) {
            return;
        }

        // A suggested category must not silently become a permanent private preference.
        if (community.sharedOrigin(pending.getId())) return;

        String normalized = pending.getUpiId() != null
                ? upiKey(pending.getUpiId()) : key(pending.getMerchant());
        String category = rememberable(pending.getCategory());

        if (normalized == null || category == null) {
            return;
        }

        if (remember(pending.getOwnerKey(), normalized, category, false)) {
            if (TRANSFERS.contains(category)) {
                String name = key(pending.getMerchant());
                if (name != null) remember(pending.getOwnerKey(), name, category, false);
            }
            applyToWaiting(pending.getOwnerKey(), normalized, key(pending.getMerchant()), category, null);
        }
    }

    /** Returns false when an existing choice was kept. */
    private boolean remember(String ownerKey, String merchantKey, String category, boolean replace) {
        return jdbcTemplate.update("""
                INSERT INTO merchant_category_preferences
                    (owner_key, merchant_key, category, updated_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (owner_key, merchant_key) DO UPDATE SET
                    category = EXCLUDED.category,
                    updated_at = CURRENT_TIMESTAMP
                WHERE ?
                """, ownerKey, merchantKey, category, replace) == 1;
    }

    // Used by explicit category corrections and manually entered expenses.
    // Both callers hold the account lock and have an active transaction.
    public void learnExplicit(String ownerKey, String merchant, String category) {
        learnExplicit(ownerKey, merchant, category, null);
    }

    public void learnExplicit(String ownerKey, String merchant, String category, String upiId) {
        String normalized = upiId != null ? upiKey(upiId) : key(merchant);
        String canonical = rememberable(category);

        if (normalized == null || canonical == null) {
            return;
        }

        String previous = personal(ownerKey, normalized);
        remember(ownerKey, normalized, canonical, true);
        // One person can appear with a UPI ID in one alert and only a name in another.
        String name = key(merchant);
        if (TRANSFERS.contains(canonical) && name != null) remember(ownerKey, name, canonical, true);

        applyToWaiting(ownerKey, normalized, name, canonical, previous);
    }

    // Any choice is worth remembering for a payee: spending, transfers, card bills,
    // investments, and categories the user typed.
    private static String rememberable(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }

        String canonical = category.strip().toUpperCase(Locale.ROOT);

        if ("UNCATEGORIZED".equals(canonical)) {
            return null;
        }

        // Built-in names are upper case with underscores. Typed names stay as written.
        return canonical.replace(' ', '_').equals(canonical) ? canonical : category.strip();
    }

    // Payments still waiting for review from the same payee take the category just saved.
    // Approved, rejected and individually saved rows are never changed.
    // Match in Java to use exactly the same Unicode-aware normalization as imports.
    private void applyToWaiting(
            String ownerKey, String payeeKey, String nameKey, String category, String previous) {

        boolean transfer = TRANSFERS.contains(category);

        var rows = jdbcTemplate.query("""
                SELECT id, merchant, upi_id, category, version
                FROM pending_transactions
                WHERE owner_key = ?
                  AND synthetic = false
                  AND status = 'REVIEW_REQUIRED'
                  AND category_confirmed = false
                  AND category IS DISTINCT FROM ?
                  AND (transaction_type = 'DEBIT' OR (? AND category = 'UNCATEGORIZED'))
                ORDER BY id
                """, (rs, n) -> new WaitingRow(
                rs.getLong("id"),
                rs.getString("merchant"),
                rs.getString("upi_id"),
                rs.getString("category"),
                rs.getObject("version", Long.class)
        ), ownerKey, category, transfer);

        for (WaitingRow row : rows) {
            String own = row.upiId() != null ? upiKey(row.upiId()) : key(row.merchant());
            boolean samePayee = payeeKey.equals(own)
                    || (transfer && nameKey != null && nameKey.equals(key(row.merchant()))
                    && (row.upiId() == null || personal(ownerKey, own) == null));
            if (!samePayee || (BANK_WORDING.contains(row.category()) && !row.category().equals(previous))) {
                continue;
            }

            // Guard against concurrent changes and invalidate stale UI snapshots.
            jdbcTemplate.update("""
                    UPDATE pending_transactions
                    SET category = ?, version = COALESCE(version, 0) + 1
                    WHERE id = ? AND owner_key = ?
                      AND version IS NOT DISTINCT FROM ?
                      AND status = 'REVIEW_REQUIRED'
                      AND category_confirmed = false
                    """, category, row.id(), ownerKey, row.version());
        }
    }

    private record WaitingRow(long id, String merchant, String upiId, String category, Long version) {}
}
