package com.finagent.backend.service;

import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class InvestmentNoticeService {
    private final JdbcTemplate jdbcTemplate;

    private static final Map<String, Pattern> INSTITUTIONS = new LinkedHashMap<>();
    static {
        INSTITUTIONS.put("Mirae Asset Mutual Fund", Pattern.compile("mirae[ ._-]*asset", Pattern.CASE_INSENSITIVE));
        INSTITUTIONS.put("Motilal Oswal Mutual Fund", Pattern.compile("motilal[ ._-]*oswal", Pattern.CASE_INSENSITIVE));
        INSTITUTIONS.put("Quant Mutual Fund", Pattern.compile("quant[ ._-]*(?:mutual[ ._-]*fund|mf)", Pattern.CASE_INSENSITIVE));
        INSTITUTIONS.put("Nippon India Mutual Fund", Pattern.compile("nippon[ ._-]*india", Pattern.CASE_INSENSITIVE));
        INSTITUTIONS.put("SBI Mutual Fund", Pattern.compile("sbi[ ._-]*(?:mutual[ ._-]*fund|mf)", Pattern.CASE_INSENSITIVE));
        INSTITUTIONS.put("Groww", Pattern.compile("\\bgroww\\b", Pattern.CASE_INSENSITIVE));
        INSTITUTIONS.put("CAMS", Pattern.compile("\\bcams\\b|camsonline", Pattern.CASE_INSENSITIVE));
        INSTITUTIONS.put("KFin Technologies", Pattern.compile("kfin(?:tech)?", Pattern.CASE_INSENSITIVE));
    }

    private static final Pattern CONFIRMED = Pattern.compile("\\b(?:confirmation|confirmed|processed|allotted|successful|completed)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXCLUDED = Pattern.compile("\\b(?:failed|declined|unsuccessful|pending|scheduled|reminder|statement|otp|due|will be|request received|registration|registered|mandate|setup|activation|cancelled|canceled|rejected|debited|credited|withdrawn|refund)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FUND_SIGNAL = Pattern.compile("\\b(?:mutual fund|folio|units|systematic investment plan|sip|redemption|allotment)\\b", Pattern.CASE_INSENSITIVE);

    public boolean alreadyCaptured(String ownerKey, String messageId) {
        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM investment_notices WHERE owner_key = ? AND source_message_id = ?
                """, Long.class, ownerKey, messageId);
        return count != null && count > 0;
    }

    // Return null for ordinary bank/generic mail. Never turn a fund notice into a debit or credit.
    public Notice classify(GmailMessageDetailsResponse email) {
        if (email == null || email.sender() == null || !email.sender().contains("@")
                || email.subject() == null || email.receivedAtEpochMillis() == null
                || email.receivedAtEpochMillis() <= 0) return null;
        String subject = email.subject();
        if (!CONFIRMED.matcher(subject).find() || EXCLUDED.matcher(subject).find()) return null;

        String institution = INSTITUTIONS.entrySet().stream()
                .filter(entry -> entry.getValue().matcher(email.sender() + " " + subject).find())
                .map(Map.Entry::getKey).findFirst().orElse(null);
        if (institution == null && !FUND_SIGNAL.matcher(subject).find()) return null;
        // A bare "payment successful" from a broker is not enough: require explicit fund activity.
        String lower = subject.toLowerCase(Locale.ROOT);
        boolean sip = Pattern.compile("\\bsip\\b|systematic investment plan").matcher(lower).find();
        boolean redemption = Pattern.compile("\\bredemption\\b|\\bredeemed\\b").matcher(lower).find();
        boolean purchase = Pattern.compile("\\bpurchase\\b|\\ballotment\\b|\\ballotted\\b").matcher(lower).find();
        if (!sip && !redemption && !purchase && !FUND_SIGNAL.matcher(subject).find()) return null;
        // Avoid interpreting an unspecified bank alert as a fund transaction.
        if (institution == null && !Pattern.compile("\\b(?:mutual fund|folio|units)\\b", Pattern.CASE_INSENSITIVE).matcher(subject).find()) return null;
        String kind = sip ? "SIP" : redemption ? "REDEMPTION" : purchase ? "PURCHASE" : "INVESTMENT_CONFIRMATION";
        return new Notice(institution == null ? "Unidentified fund" : institution, kind);
    }

    public boolean capture(String ownerKey, GmailMessageDetailsResponse email, Notice notice) {
        if (notice == null) return false;
        return jdbcTemplate.update("""
                INSERT INTO investment_notices(owner_key, source_message_id, institution, notice_type, received_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (owner_key, source_message_id) DO NOTHING
                """, ownerKey, email.id(), notice.institution(), notice.kind(),
                OffsetDateTime.ofInstant(Instant.ofEpochMilli(email.receivedAtEpochMillis()), ZoneOffset.UTC)) == 1;
    }

    public record Notice(String institution, String kind) {}
}
