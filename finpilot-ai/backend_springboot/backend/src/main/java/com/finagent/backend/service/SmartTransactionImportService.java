package com.finagent.backend.service;

import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.entity.PendingTransaction;
import com.finagent.backend.entity.Transaction;
import com.finagent.backend.entity.enums.*;
import com.finagent.backend.repository.PendingTransactionRepository;
import com.finagent.backend.repository.TransactionRepository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class SmartTransactionImportService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final PendingTransactionRepository pendingRepository;
    private final TransactionRepository transactionRepository;
    private final PendingTransactionService pendingService;
    private final AutoApprovalService preferences;
    private final MerchantLearningService learning;
    private final ReconciliationService reconciliation;
    private final JdbcTemplate jdbcTemplate;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ImportResult importCandidate(String ownerKey, TransactionCandidateResponse candidate,
                                        String amountEvidence, BankAlertVerificationService.Verification verification) {
        return importCandidate(ownerKey, candidate, amountEvidence, verification,
                candidate != null && candidate.source() != SourceType.GMAIL);
    }

    /** @param trustedOrigin false for an email that does not come from a bank's own domain */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ImportResult importCandidate(String ownerKey, TransactionCandidateResponse candidate,
                                        String amountEvidence, BankAlertVerificationService.Verification verification,
                                        boolean trustedOrigin) {
        if (ownerKey == null || ownerKey.isBlank() || candidate == null
                || candidate.sourceMessageId() == null || candidate.sourceMessageId().isBlank()
                || !java.util.Set.of(SourceType.GMAIL, SourceType.SMS, SourceType.PDF).contains(candidate.source())
                || !"RULE_BASED".equals(candidate.extractionMethod())
                || !"REVIEW_REQUIRED".equals(candidate.status())) {
            throw new IllegalArgumentException("Invalid real import");
        }

        // Serialize import and preference updates for this account.
        Long userId = preferences.lockOwner(ownerKey);
        var settings = preferences.loadSettings(userId);
        if (pendingService.alreadyExists(ownerKey, candidate.source(), candidate.sourceMessageId())) return null;

        String fingerprint = verification.fingerprint();
        boolean verified = "VERIFIED_DKIM".equals(verification.status())
                && fingerprint != null && fingerprint.matches("[0-9a-f]{64}");
        if (verified) {
            Long count = jdbcTemplate.queryForObject("""
                    SELECT (
                        SELECT COUNT(*) FROM transaction_import_evidence
                        WHERE owner_key = ? AND signed_message_fingerprint = ?
                    ) + (
                        SELECT COUNT(*) FROM historical_transaction_checks
                        WHERE owner_key = ? AND signed_message_fingerprint = ?
                          AND source_verification_status = 'VERIFIED_DKIM'
                    )
                    """, Long.class, ownerKey, fingerprint, ownerKey, fingerprint);
            if (count != null && count > 0) return null;
        }

        var match = reconciliation.decide(ownerKey, candidate);
        if (match.kind() == ReconciliationService.Kind.SAME_PAYMENT) {
            reconciliation.attach(ownerKey, match.target(), candidate);
            return new ImportResult(match.target().pendingId(), false, true, false);
        }
        boolean possibleDuplicate = match.kind() == ReconciliationService.Kind.POSSIBLE_DUPLICATE;

        var resolved = new MerchantLearningService.CategoryResolution(candidate.category(), "LOCAL_RULE");
        if (candidate.transactionType() == TransactionType.DEBIT) {
            resolved = learning.resolve(ownerKey, candidate.merchant(), candidate.category(),
                    candidate.paymentMethod() == null ? null : candidate.paymentMethod().name(), candidate.upiId());
        } else {
            resolved = learning.resolveReceived(ownerKey, candidate.merchant(), candidate.category(), candidate.upiId());
        }
        String category = resolved.category();

        String decision = preferences.preliminaryReason(candidate, settings.maxAmount());
        if ("ELIGIBLE".equals(decision)) {
            if ("COMMUNITY".equals(resolved.source())) decision = "LEARNED_CATEGORY_CHANGED";
            else if (!Objects.equals(category, candidate.category())) decision = "LEARNED_CATEGORY_CHANGED";
            else if (!"MATCHED".equals(amountEvidence)) decision = "AMOUNT_EVIDENCE_REQUIRED";
            else if (!verified) decision = "SOURCE_NOT_VERIFIED";
            else if (possibleDuplicate || hasNearbyTransaction(ownerKey, candidate)) decision = "POSSIBLE_DUPLICATE";
        }
        boolean post = "ELIGIBLE".equals(decision)
                && "AUTOMATIC".equals(settings.mode()) && settings.automaticPostingAvailable();
        // A store the user already reviewed needs no second review for an ordinary amount.
        boolean knownMerchant = !post && settings.trustKnownMerchants() && trustedOrigin
                && candidate.transactionType() == TransactionType.DEBIT && "INR".equals(candidate.currency())
                && candidate.amount().compareTo(settings.maxAmount()) <= 0
                && "MATCHED".equals(amountEvidence)
                // Transfers, card bills and investments are remembered but still reviewed.
                && "PERSONAL".equals(resolved.source())
                && MerchantLearningService.EXPENSE_CATEGORIES.contains(category)
                && learning.isKnown(ownerKey, candidate.merchant(), candidate.upiId())
                && !possibleDuplicate && !hasNearbyTransaction(ownerKey, candidate);
        post = post || knownMerchant;

        PendingTransaction p = new PendingTransaction();
        p.setOwnerKey(ownerKey);
        p.setSourceMessageId(candidate.sourceMessageId());
        p.setAmount(candidate.amount());
        p.setCurrency(candidate.currency());
        p.setMerchant(candidate.merchant());
        p.setTransactionDate(candidate.transactionDate());
        p.setTransactionTimeSource(candidate.transactionTimeSource());
        p.setTransactionType(candidate.transactionType());
        p.setPaymentMethod(candidate.paymentMethod());
        p.setSource(candidate.source());
        p.setCategory(category);
        p.setExtractionMethod(candidate.extractionMethod());
        p.setStatus(PendingTransactionStatus.REVIEW_REQUIRED);
        p.setSynthetic(false);
        p.setUpiId(candidate.upiId());
        p.setReferenceNumber(candidate.referenceNumber());
        p.setAccountLast4(candidate.accountLast4());
        if (possibleDuplicate) {
            p.setDuplicateOfPendingId(match.target().pendingId());
            p.setDuplicateOfTransactionId(match.target().transactionId());
        }
        p = pendingRepository.saveAndFlush(p);
        reconciliation.registerPending(ownerKey, p.getId(), candidate);
        // Bind the original imported card descriptor before any user edit.
        learning.registerImport(p, amountEvidence, resolved.source());

        if (post) {
            Transaction transaction = new Transaction();
            transaction.setOwnerKey(ownerKey);
            transaction.setSourceMessageId(p.getSourceMessageId());
            transaction.setAmount(p.getAmount());
            transaction.setMerchant(p.getMerchant());
            transaction.setCategory(p.getCategory());
            transaction.setPaymentMethod(p.getPaymentMethod());
            transaction.setTransactionType(p.getTransactionType());
            transaction.setSource(p.getSource());
            transaction.setTransactionDate(p.getTransactionDate().atZoneSameInstant(IST).toLocalDateTime());
            transaction.setTransactionTimeSource(p.getTransactionTimeSource());
            transaction.setDescription(knownMerchant
                    ? "Automatic approval - store reviewed before" : "Automatic approval - verified bank alert");
            transaction.setSynthetic(false);
            transaction.setUpiId(p.getUpiId());
            transaction.setReferenceNumber(p.getReferenceNumber());
            transaction.setAccountLast4(p.getAccountLast4());
            Transaction saved = transactionRepository.saveAndFlush(transaction);
            p.setStatus(PendingTransactionStatus.APPROVED);
            p.setApprovedTransaction(saved);
            p.setReviewedAt(Instant.now());
            pendingRepository.saveAndFlush(p);
        }

        String evidence = java.util.Set.of("MATCHED", "MISMATCH", "AMBIGUOUS", "NOT_FOUND", "NOT_CHECKED")
                .contains(amountEvidence == null ? "NOT_CHECKED" : amountEvidence)
                ? (amountEvidence == null ? "NOT_CHECKED" : amountEvidence) : "NOT_CHECKED";
        jdbcTemplate.update("""
                INSERT INTO transaction_import_evidence(
                    pending_id, owner_key, amount_evidence_status, source_verification_status,
                    signed_message_fingerprint, decision_reason
                ) VALUES (?, ?, ?, ?, ?, ?)
                """, p.getId(), ownerKey, evidence, verification.status(),
                verified ? fingerprint : null, post ? "AUTO_APPROVED" : decision);

        return new ImportResult(p.getId(), post, false, possibleDuplicate);
    }

    /** Undo an approval: the payment leaves the totals and waits in Review again, with any later corrections kept. */
    @Transactional
    public void returnToReview(String ownerKey, Long transactionId) {
        preferences.lockOwner(ownerKey);
        Long pendingId = jdbcTemplate.query("""
                SELECT p.id FROM pending_transactions p
                WHERE p.owner_key = ? AND p.approved_transaction_id = ?
                AND p.status = 'APPROVED' AND p.synthetic = false
                """, (rs, row) -> rs.getLong("id"), ownerKey, transactionId)
                .stream().findFirst().orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "This transaction has no alert to review again. Edit or delete it instead."));

        PendingTransaction p = pendingRepository.findByIdAndOwnerKey(pendingId, ownerKey)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Pending transaction not found"));
        Transaction confirmed = p.getApprovedTransaction();
        if (p.getStatus() != PendingTransactionStatus.APPROVED || confirmed == null
                || !Objects.equals(confirmed.getId(), transactionId)
                || !Objects.equals(confirmed.getOwnerKey(), ownerKey) || confirmed.isSynthetic()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "Transaction changed; refresh and try again");
        }

        p.setAmount(confirmed.getAmount());
        p.setMerchant(confirmed.getMerchant());
        p.setCategory(confirmed.getCategory() == null ? "UNCATEGORIZED" : confirmed.getCategory());
        p.setCategoryConfirmed(!"UNCATEGORIZED".equals(p.getCategory()));
        p.setTransactionType(confirmed.getTransactionType());
        p.setPaymentMethod(confirmed.getPaymentMethod());
        p.setTransactionDate(confirmed.getTransactionDate().atZone(IST).toOffsetDateTime());
        p.setTransactionTimeSource(confirmed.getTransactionTimeSource());
        p.setApprovedTransaction(null);
        p.setStatus(PendingTransactionStatus.REVIEW_REQUIRED);
        p.setReviewedAt(null);
        pendingRepository.saveAndFlush(p);
        transactionRepository.delete(confirmed);
        transactionRepository.flush();
        jdbcTemplate.update("""
                UPDATE transaction_import_evidence
                SET decision_reason = 'REOPENED_BY_USER'
                WHERE pending_id = ? AND owner_key = ?
                """, pendingId, ownerKey);
    }

    private boolean hasNearbyTransaction(String ownerKey, TransactionCandidateResponse c) {
        var start = c.transactionDate().minusMinutes(5);
        var end = c.transactionDate().plusMinutes(5);
        Long count = jdbcTemplate.queryForObject("""
                SELECT (
                    SELECT COUNT(*) FROM pending_transactions
                    WHERE owner_key = ? AND synthetic = false AND amount = ?
                    AND transaction_type = 'DEBIT'
                    AND transaction_date BETWEEN ? AND ?
                ) + (
                    SELECT COUNT(*) FROM transactions
                    WHERE owner_key = ? AND synthetic = false AND amount = ?
                    AND transaction_type = 'DEBIT'
                    AND transaction_date BETWEEN ? AND ?
                )
                """, Long.class, ownerKey, c.amount(), start, end,
                ownerKey, c.amount(), start.atZoneSameInstant(IST).toLocalDateTime(),
                end.atZoneSameInstant(IST).toLocalDateTime());
        return count != null && count > 0;
    }

    /** linked: the alert belongs to a payment that was already recorded, so nothing new was added. */
    public record ImportResult(Long pendingId, boolean autoApproved, boolean linked, boolean possibleDuplicate) {}
}
