package com.finagent.backend.service;

import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.enums.TransactionType;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class MerchantLearningService {
    private final JdbcTemplate jdbcTemplate;

    public static final Set<String> EXPENSE_CATEGORIES = Set.of(
            "GROCERIES", "FOOD_AND_DINING", "SHOPPING", "FUEL", "TRANSPORT",
            "TRAVEL", "ENTERTAINMENT", "UTILITIES", "HEALTHCARE", "ELECTRONICS",
            "EDUCATION", "PERSONAL_CARE", "OTHER"
    );

    public static String key(String merchant) {
        if (merchant == null || merchant.contains("@") || merchant.contains("**")) return null;
        String value = merchant.toUpperCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
        if (value.length() < 2 || value.length() > 255
                || Set.of("UNKNOWN", "UNKNOWN MERCHANT", "NA", "N A", "OTHER", "TEST MERCHANT").contains(value)
                || value.codePoints().noneMatch(Character::isLetter)) {
            return null;
        }
        return value;
    }

    public String apply(String ownerKey, String merchant, String currentCategory) {
        String normalized = key(merchant);
        if (normalized == null || !(EXPENSE_CATEGORIES.contains(currentCategory)
                || "UNCATEGORIZED".equals(currentCategory))) return currentCategory;

        return jdbcTemplate.query("""
                SELECT category FROM merchant_category_preferences
                WHERE owner_key = ? AND merchant_key = ?
                """, (rs, n) -> rs.getString(1), ownerKey, normalized)
                .stream().filter(EXPENSE_CATEGORIES::contains)
                .findFirst().orElse(currentCategory);
    }

    // Called only inside the existing manual-approval transaction.
    // Never learn from rejected, unapproved, or synthetic transactions.
    public void learnApproved(PendingTransaction pending) {
        if (pending.isSynthetic() || pending.getTransactionType() != TransactionType.DEBIT) return;
        String normalized = key(pending.getMerchant());
        if (normalized == null) return;
        String category = pending.getCategory().strip().toUpperCase(Locale.ROOT);
        if (!EXPENSE_CATEGORIES.contains(category)) {
            jdbcTemplate.update("""
                    DELETE FROM merchant_category_preferences
                    WHERE owner_key = ? AND merchant_key = ?
                    """, pending.getOwnerKey(), normalized);
            return;
        }
        jdbcTemplate.update("""
                INSERT INTO merchant_category_preferences(owner_key, merchant_key, category)
                VALUES (?, ?, ?)
                ON CONFLICT (owner_key, merchant_key) DO UPDATE SET
                    category = EXCLUDED.category, updated_at = CURRENT_TIMESTAMP
                """, pending.getOwnerKey(), normalized, category);
    }
}
