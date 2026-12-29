package com.finagent.backend.service;

import com.finagent.backend.entity.Transaction;
import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionTimeSource;
import com.finagent.backend.entity.enums.TransactionType;
import com.finagent.backend.repository.TransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class ManualExpenseService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private final TransactionRepository transactions;
    private final AutoApprovalService preferences;
    private final MerchantLearningService learning;
    private final JdbcTemplate jdbc;

    public record Request(String requestId,String merchant,String amount,String category,
                          String paymentMethod,String transactionDate,boolean allowPossibleDuplicate) {}
    public record Result(Long id,boolean alreadySaved) {}

    @Transactional
    public Result add(String owner, Request input) {
        if(input==null) throw bad("Expense is missing");
        String merchant = input.merchant()==null ? "" : input.merchant().strip();
        if(merchant.isBlank() || merchant.length()>255) throw bad("Enter a merchant or expense description");
        String category=input.category();
        if(category==null || (!MerchantLearningService.EXPENSE_CATEGORIES.contains(category)
                && !"UNCATEGORIZED".equals(category))) throw bad("Select an expense category");
        if(input.amount()==null || !input.amount().matches("[0-9]{1,13}(\\.[0-9]{1,2})?"))
            throw bad("Enter a valid positive amount with up to two decimal places");
        BigDecimal amount=new BigDecimal(input.amount()).setScale(2,RoundingMode.UNNECESSARY);
        if(amount.signum()<=0 || amount.precision()>15)
            throw bad("Enter a valid positive amount");

        LocalDateTime time;
        try {
            if(input.transactionDate()==null || input.transactionDate().length()>40)
                throw new IllegalArgumentException();
            time=LocalDateTime.parse(input.transactionDate());
        } catch(DateTimeParseException | IllegalArgumentException ex) {
            throw bad("Enter a valid transaction date and time (IST)");
        }
        if(time.getYear()<1990)
            throw bad("Transaction date must be on or after 1 January 1990");
        if(time.isAfter(LocalDateTime.now(IST)))
            throw bad("Future transaction dates or times are not allowed");

        PaymentMethod method;
        try {
            method=PaymentMethod.valueOf(input.paymentMethod());
        } catch(IllegalArgumentException | NullPointerException ex) {
            throw bad("Select a valid payment method");
        }
        String sourceId;
        try {
            if(input.requestId()==null || input.requestId().length()!=36)
                throw new IllegalArgumentException();
            UUID id=UUID.fromString(input.requestId());
            if(!id.toString().equalsIgnoreCase(input.requestId()))
                throw new IllegalArgumentException();
            sourceId="manual-"+id;
        } catch(IllegalArgumentException ex) {
            throw bad("Invalid expense request ID; reopen the form");
        }
        preferences.lockOwner(owner);
        var prior=transactions.findByOwnerKeyAndSourceAndSourceMessageId(owner,SourceType.MANUAL,sourceId);
        if(prior.isPresent()) {
            var p=prior.get();
            if(p.getAmount().compareTo(amount)!=0 || !Objects.equals(p.getMerchant(),merchant)
                    || !Objects.equals(p.getCategory(),category) || p.getPaymentMethod()!=method
                    || !Objects.equals(p.getTransactionDate(),time)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Request ID already used for another expense; start a new entry");
            }
            return new Result(p.getId(),true);
        }
        // Warn about an existing same-day debit, including pending email imports.
        Long count=jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM transactions
                         WHERE owner_key=? AND synthetic=false AND transaction_type='DEBIT'
                         AND amount=? AND transaction_date>=? AND transaction_date<?)
                     + (SELECT COUNT(*) FROM pending_transactions
                         WHERE owner_key=? AND synthetic=false AND status='REVIEW_REQUIRED'
                         AND transaction_type='DEBIT' AND amount=? AND transaction_date>=? AND transaction_date<?)
                """,Long.class,owner,amount,time.toLocalDate().atStartOfDay(),time.toLocalDate().plusDays(1).atStartOfDay(),
                owner,amount,time.toLocalDate().atStartOfDay(IST).toOffsetDateTime(),time.toLocalDate().plusDays(1).atStartOfDay(IST).toOffsetDateTime());
        if(count!=null && count>0 && !input.allowPossibleDuplicate())
            throw new ResponseStatusException(HttpStatus.CONFLICT,"POSSIBLE_DUPLICATE: A recorded or pending debit has the same amount on this day. Confirm that this is a different expense.");
        var t=new Transaction();
        t.setOwnerKey(owner); t.setSourceMessageId(sourceId); t.setSource(SourceType.MANUAL);
        t.setMerchant(merchant); t.setCategory(category); t.setAmount(amount);
        t.setTransactionType(TransactionType.DEBIT); t.setPaymentMethod(method);
        t.setTransactionDate(time); t.setTransactionTimeSource(TransactionTimeSource.USER_ENTERED);
        t.setDescription("Manually recorded expense"); t.setSynthetic(false);
        String stage="LEDGER_INSERT";
        try {
            var saved=transactions.saveAndFlush(t);
            stage="MERCHANT_LEARNING";
            if(MerchantLearningService.EXPENSE_CATEGORIES.contains(category))
                learning.learnExplicit(owner,merchant,category);
            return new Result(saved.getId(),false);
        } catch(DataAccessException ex) {
            // Both operations are in the same transaction. Rethrowing a runtime
            // exception ensures neither half is committed on a database failure.
            Throwable cause=ex.getMostSpecificCause();
            String sqlState=cause instanceof SQLException sql ? sql.getSQLState() : "UNKNOWN";
            log.error("MANUAL_EXPENSE_SAVE_FAILED: stage={}, exception={}, sqlState={}",
                    stage,ex.getClass().getSimpleName(),sqlState);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Expense could not be saved. No partial entry was committed. Check the backend log (MANUAL_EXPENSE_SAVE_FAILED).");
        }
    }
    private ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST,message); }
}
