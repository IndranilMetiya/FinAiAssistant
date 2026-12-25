package com.finagent.backend.service;

import com.finagent.backend.entity.AppUser;
import com.finagent.backend.repository.AppUserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
@Profile("local")
@RequiredArgsConstructor
public class AutoApprovalService {

    private final JdbcTemplate jdbcTemplate;

    private final AppUserRepository appUserRepository;

    private static final BigDecimal DEFAULT_LIMIT =
            new BigDecimal("2000.00");

    private static final BigDecimal MAX_LIMIT =
            new BigDecimal("10000.00");


    // 1. Get current user preferences

    @Transactional(readOnly = true)
    public Settings getSettings(OidcUser principal) {

        AppUser user = requireAccount(principal);

        return loadSettings(user.getId());
    }


    // 2. Save user preferences

    @Transactional
    public Settings saveSettings(
            OidcUser principal,
            String mode,
            String maxAmount) {

        AppUser user = requireAccount(principal);

        if (!"OFF".equals(mode)
                && !"PREVIEW".equals(mode)) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid automatic approval mode"
            );
        }

        BigDecimal limit = validateAmount(maxAmount);

        jdbcTemplate.update("""
                INSERT INTO auto_approval_preferences (
                    user_id,
                    mode,
                    max_amount,
                    updated_at
                )
                VALUES (?, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (user_id)
                DO UPDATE SET
                    mode = EXCLUDED.mode,
                    max_amount = EXCLUDED.max_amount,
                    updated_at = CURRENT_TIMESTAMP
                """,
                user.getId(),
                mode,
                limit
        );

        return loadSettings(user.getId());
    }


    // 3. Preview automatic approval eligibility

    @Transactional(readOnly = true)
    public Preview preview(OidcUser principal) {

        AppUser user = requireAccount(principal);

        Settings settings = loadSettings(user.getId());

        if (!"PREVIEW".equals(settings.mode())) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Enable preview mode first"
            );
        }

        Map<String, Long> reasonCounts =
                new LinkedHashMap<>();

        var results = jdbcTemplate.query("""
                SELECT reason, COUNT(*) AS total
                FROM (
                    SELECT
                        CASE

                            WHEN COALESCE(source, '') <> 'GMAIL'
                                THEN 'UNSUPPORTED_SOURCE'

                            WHEN COALESCE(extraction_method, '')
                                 <> 'RULE_BASED'
                                THEN 'UNSUPPORTED_EXTRACTION'

                            WHEN UPPER(TRIM(COALESCE(merchant, '')))
                                 IN (
                                     '',
                                     'UNKNOWN',
                                     'UNKNOWN MERCHANT',
                                     'N/A',
                                     'NA'
                                 )
                                THEN 'UNKNOWN_MERCHANT'

                            WHEN merchant LIKE '%@%'
                                THEN 'UNKNOWN_MERCHANT'

                            WHEN COALESCE(category, '') NOT IN (
                                'GROCERIES',
                                'FOOD_AND_DINING',
                                'SHOPPING',
                                'FUEL',
                                'TRANSPORT',
                                'TRAVEL',
                                'ENTERTAINMENT',
                                'UTILITIES',
                                'HEALTHCARE'
                            )
                                THEN 'CATEGORY_UNKNOWN'

                            WHEN COALESCE(currency, '') <> 'INR'
                                THEN 'UNSUPPORTED_CURRENCY'

                            WHEN COALESCE(transaction_type, '')
                                 <> 'DEBIT'
                                THEN 'UNSUPPORTED_TYPE'

                            WHEN COALESCE(payment_method, '') NOT IN (
                                'UPI',
                                'CREDIT_CARD',
                                'DEBIT_CARD'
                            )
                                THEN 'UNSUPPORTED_PAYMENT'

                            WHEN amount IS NULL
                                 OR amount <= 0
                                 OR amount > ?
                                THEN 'AMOUNT_OUTSIDE_LIMIT'

                            WHEN COALESCE(transaction_time_source, '')
                                 <> 'BANK_REPORTED'
                                THEN 'TIME_NOT_BANK_REPORTED'

                            WHEN COALESCE(version, -1) <> 0
                                THEN 'PREVIOUSLY_EDITED'

                            ELSE 'SOURCE_EVIDENCE_UNAVAILABLE'

                        END AS reason

                    FROM pending_transactions

                    WHERE owner_key = ?
                      AND synthetic = false
                      AND status = 'REVIEW_REQUIRED'

                ) AS candidates

                GROUP BY reason
                ORDER BY reason
                """,
                (rs, rowNum) -> new ReasonCount(
                        rs.getString("reason"),
                        rs.getLong("total")
                ),
                settings.maxAmount(),
                user.getOwnerKey()
        );

        long totalPending = 0;

        for (ReasonCount result : results) {

            reasonCounts.put(
                    result.reason(),
                    result.total()
            );

            totalPending += result.total();
        }

        long preliminaryPassed =
                reasonCounts.getOrDefault(
                        "SOURCE_EVIDENCE_UNAVAILABLE",
                        0L
                );

        // Automatic posting remains disabled until
        // source authentication and evidence verification
        // are implemented.

        return new Preview(
                settings.mode(),
                settings.maxAmount(),
                totalPending,
                preliminaryPassed,
                0L,
                reasonCounts
        );
    }


    // 4. Load saved preferences

    private Settings loadSettings(Long userId) {

        return jdbcTemplate.query("""
                SELECT mode, max_amount
                FROM auto_approval_preferences
                WHERE user_id = ?
                """,
                        (rs, rowNum) -> new Settings(
                                rs.getString("mode"),
                                rs.getBigDecimal("max_amount"),
                                false
                        ),
                        userId
                )
                .stream()
                .findFirst()
                .orElseGet(() -> new Settings(
                        "OFF",
                        DEFAULT_LIMIT,
                        false
                ));
    }


    // 5. Validate configured maximum amount

    private BigDecimal validateAmount(String value) {

        if (value == null
                || !value.matches(
                "[0-9]{1,5}(\\.[0-9]{1,2})?"
        )) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid maximum transaction amount"
            );
        }

        BigDecimal amount = new BigDecimal(value);

        if (amount.signum() <= 0
                || amount.compareTo(MAX_LIMIT) > 0) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Amount must be between 0.01 and 10000"
            );
        }

        return amount.setScale(2);
    }


    // 6. Identify authenticated user

    private AppUser requireAccount(OidcUser principal) {

        if (principal == null
                || principal.getIdToken().getIssuer() == null
                || principal.getSubject() == null
                || principal.getSubject().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Google authentication required"
            );
        }

        String ownerKey =
                principal.getIdToken()
                        .getIssuer()
                        .toString()
                        + "|"
                        + principal.getSubject();

        return appUserRepository
                .findByOwnerKey(ownerKey)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "User account not found"
                        )
                );
    }


    // 7. Response records

    public record Settings(

            String mode,

            BigDecimal maxAmount,

            boolean automaticPostingAvailable

    ) {}


    public record Preview(

            String mode,

            BigDecimal maxAmount,

            long totalPending,

            long preliminaryPassed,

            long eligibleForAutomaticApproval,

            Map<String, Long> reasonCounts

    ) {}


    private record ReasonCount(

            String reason,

            long total

    ) {}
}