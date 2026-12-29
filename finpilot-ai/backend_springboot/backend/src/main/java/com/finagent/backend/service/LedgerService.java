package com.finagent.backend.service;

import com.finagent.backend.dto.request.LedgerEditRequest;
import com.finagent.backend.entity.Transaction;
import com.finagent.backend.entity.enums.TransactionTimeSource;
import com.finagent.backend.entity.enums.TransactionType;
import com.finagent.backend.repository.TransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Objects;

/** Corrections to confirmed transactions. */
@Service
@RequiredArgsConstructor
public class LedgerService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TransactionRepository transactions;
    private final MerchantLearningService learning;
    private final JdbcTemplate jdbc;

    @Transactional
    public void edit(String owner, long id, LedgerEditRequest input) {
        Transaction t = load(owner, id, input.version());
        LocalDateTime date = input.transactionDate().atZoneSameInstant(IST).toLocalDateTime();
        if (date.getYear() < 1990 || date.isAfter(LocalDateTime.now(IST))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a past date from 1990 onwards");
        }
        String category = input.category().strip();
        boolean categoryChanged = !Objects.equals(t.getCategory(), category);
        if (categoryChanged || t.getAmount().compareTo(input.amount()) != 0
                || t.getTransactionType() != input.transactionType()) {
            // The link to a fund confirmation was made for the old values.
            jdbc.update("""
                    UPDATE investment_notice_details SET matched_transaction_id = NULL
                    WHERE owner_key = ? AND matched_transaction_id = ?
                    """, owner, id);
        }
        t.setAmount(input.amount().setScale(2, RoundingMode.UNNECESSARY));
        t.setMerchant(input.merchant().strip());
        t.setCategory(category);
        t.setTransactionType(input.transactionType());
        t.setPaymentMethod(input.paymentMethod());
        if (!date.equals(t.getTransactionDate())) {
            t.setTransactionDate(date);
            t.setTransactionTimeSource(TransactionTimeSource.USER_ENTERED);
        }
        transactions.saveAndFlush(t);
        if (categoryChanged && (t.getTransactionType() == TransactionType.DEBIT
                || "TRANSFER".equals(category) || "SELF_TRANSFER".equals(category))) {
            learning.learnExplicit(owner, t.getMerchant(), category, t.getUpiId());
        }
    }

    /** The original alert stays recorded as rejected, so the next sync does not import it again. */
    @Transactional
    public void delete(String owner, long id, Long version) {
        Transaction t = load(owner, id, version);
        jdbc.update("""
                UPDATE pending_transactions
                SET status = 'REJECTED', approved_transaction_id = NULL,
                    reviewed_at = CURRENT_TIMESTAMP, version = COALESCE(version, 0) + 1
                WHERE owner_key = ? AND approved_transaction_id = ?
                """, owner, id);
        transactions.delete(t);
        transactions.flush();
    }

    private Transaction load(String owner, long id, Long version) {
        // Same account-first lock order as imports and reviews.
        learning.lockOwner(owner);
        Transaction t = transactions.findByIdAndOwnerKey(id, owner)
                .filter(row -> !row.isSynthetic())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transaction not found"));
        if (!Objects.equals(t.getVersion(), version)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Transaction has changed. Refresh before continuing.");
        }
        return t;
    }
}
