package com.finagent.backend.service;

import com.finagent.backend.dto.response.DashboardResponse;
import com.finagent.backend.repository.AppUserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DashboardService {

    private static final ZoneId REPORT_ZONE =
            ZoneId.of("Asia/Kolkata");

    private static final String CURRENCY = "INR";

    private static final String CATEGORY = """
            UPPER(
                COALESCE(
                    NULLIF(BTRIM(category), ''),
                    'UNCATEGORIZED'
                )
            )
            """.strip();

    private static final String TRANSFER_CATEGORY =
            CATEGORY + """
                    IN (
                        'TRANSFER',
                        'TRANSFERS',
                        'SELF_TRANSFER'
                    )
                    """;

    private static final String INVESTMENT_CATEGORY =
            CATEGORY + " IN ('INVESTMENT_PURCHASE', 'INVESTMENT_REDEMPTION')";

    private static final String NON_EXPENSE_CATEGORY =
            "(" + TRANSFER_CATEGORY + ") OR (" + INVESTMENT_CATEGORY + ")";

    private static final String PERIOD_FILTER = """
            FROM transactions
            WHERE owner_key = :ownerKey
            AND synthetic = false
            AND transaction_date >= :startDate
            AND transaction_date < :endDate
            AND transaction_type IN ('DEBIT', 'CREDIT')
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    private final AppUserRepository appUserRepository;


    // 1. Monthly financial summary

    public DashboardResponse.Summary getSummary(
            OidcUser principal,
            String requestedMonth) {

        Account account = requireAccount(principal);

        YearMonth month = parseMonth(requestedMonth);

        var params = periodParams(
                account.ownerKey(),
                month,
                month.plusMonths(1)
        );

        Long pendingCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM pending_transactions
                WHERE owner_key = :ownerKey
                AND synthetic = false
                AND status = 'REVIEW_REQUIRED'
                """,
                new MapSqlParameterSource(
                        "ownerKey",
                        account.ownerKey()
                ),
                Long.class
        );

        var noticeParams = new MapSqlParameterSource("ownerKey", account.ownerKey())
                .addValue("noticeStart", month.atDay(1).atStartOfDay(REPORT_ZONE).toOffsetDateTime())
                .addValue("noticeEnd", month.plusMonths(1).atDay(1).atStartOfDay(REPORT_ZONE).toOffsetDateTime());
        Long noticeCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM investment_notices
                WHERE owner_key = :ownerKey AND received_at >= :noticeStart AND received_at < :noticeEnd
                """, noticeParams, Long.class);
        var notices = jdbcTemplate.query("""
                SELECT id, institution, notice_type, received_at FROM investment_notices
                WHERE owner_key = :ownerKey AND received_at >= :noticeStart AND received_at < :noticeEnd
                ORDER BY received_at DESC, id DESC LIMIT 10
                """, noticeParams, (rs, n) -> new DashboardResponse.InvestmentNotice(
                rs.getLong("id"), rs.getString("institution"), rs.getString("notice_type"),
                rs.getObject("received_at", OffsetDateTime.class)));

        String sql = """
                SELECT

                    COALESCE(SUM(amount) FILTER (
                        WHERE transaction_type = 'CREDIT'
                    ), 0) AS credits,

                    COALESCE(SUM(amount) FILTER (
                        WHERE transaction_type = 'DEBIT'
                    ), 0) AS debits,

                    COALESCE(SUM(amount) FILTER (
                        WHERE transaction_type = 'CREDIT'
                        AND (%s)
                    ), 0) AS transfers_in,

                    COALESCE(SUM(amount) FILTER (
                        WHERE transaction_type = 'DEBIT'
                        AND (%s)
                    ), 0) AS transfers_out,

                    COALESCE(SUM(amount) FILTER (
                        WHERE transaction_type = 'CREDIT' AND (%s)
                    ), 0) AS investments_in,

                    COALESCE(SUM(amount) FILTER (
                        WHERE transaction_type = 'DEBIT' AND (%s)
                    ), 0) AS investments_out,

                    COUNT(*) AS transaction_count

                """.formatted(
                TRANSFER_CATEGORY,
                TRANSFER_CATEGORY,
                INVESTMENT_CATEGORY,
                INVESTMENT_CATEGORY
        ) + PERIOD_FILTER;

        return jdbcTemplate.queryForObject(
                sql,
                params,
                (rs, rowNum) -> {

                    BigDecimal credits =
                            rs.getBigDecimal("credits");

                    BigDecimal debits =
                            rs.getBigDecimal("debits");

                    BigDecimal transfersIn =
                            rs.getBigDecimal("transfers_in");

                    BigDecimal transfersOut =
                            rs.getBigDecimal("transfers_out");

                    BigDecimal investmentsIn = rs.getBigDecimal("investments_in");
                    BigDecimal investmentsOut = rs.getBigDecimal("investments_out");

                    return new DashboardResponse.Summary(
                            month.toString(),
                            CURRENCY,
                            REPORT_ZONE.getId(),
                            credits,
                            debits,
                            debits.subtract(transfersOut).subtract(investmentsOut),
                            transfersIn,
                            transfersOut,
                            credits.subtract(debits),
                            rs.getLong("transaction_count"),
                            pendingCount == null
                                    ? 0 : pendingCount,
                            investmentsIn, investmentsOut,
                            noticeCount == null ? 0 : noticeCount, notices
                    );
                }
        );
    }


    // 2. Category-wise expenditure

    public List<DashboardResponse.CategoryExpense>
    getCategories(
            OidcUser principal,
            String requestedMonth) {

        Account account = requireAccount(principal);

        YearMonth month = parseMonth(requestedMonth);

        String sql = """
                SELECT
                    %s AS expense_category,
                    SUM(amount) AS total_amount,
                    COUNT(*) AS transaction_count
                """.formatted(CATEGORY)

                + PERIOD_FILTER

                + """
                AND transaction_type = 'DEBIT'
                AND NOT (%s)
                GROUP BY 1
                ORDER BY total_amount DESC,
                         expense_category ASC
                """.formatted(NON_EXPENSE_CATEGORY);

        return jdbcTemplate.query(
                sql,
                periodParams(
                        account.ownerKey(),
                        month,
                        month.plusMonths(1)
                ),
                (rs, rowNum) ->
                        new DashboardResponse.CategoryExpense(
                                rs.getString("expense_category"),
                                rs.getBigDecimal("total_amount"),
                                rs.getLong("transaction_count")
                        )
        );
    }


    // 3. Monthly income and expense trends

    public List<DashboardResponse.MonthlyTrend>
    getMonthlyTrend(
            OidcUser principal,
            String requestedMonth,
            int months) {

        if (months < 1 || months > 24) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Months must be between 1 and 24"
            );
        }

        Account account = requireAccount(principal);

        YearMonth endMonth = parseMonth(requestedMonth);

        YearMonth startMonth =
                endMonth.minusMonths(months - 1L);

        String sql = """
                SELECT

                    TO_CHAR(
                        transaction_date,
                        'YYYY-MM'
                    ) AS month,

                    COALESCE(SUM(amount) FILTER (
                        WHERE transaction_type = 'CREDIT'
                    ), 0) AS credits,

                    COALESCE(SUM(amount) FILTER (
                        WHERE transaction_type = 'DEBIT'
                    ), 0) AS debits,

                    COALESCE(SUM(amount) FILTER (
                        WHERE transaction_type = 'DEBIT'
                        AND NOT (%s)
                    ), 0) AS expenses

                """.formatted(NON_EXPENSE_CATEGORY)

                + PERIOD_FILTER

                + """
                GROUP BY 1
                ORDER BY 1
                """;

        List<DashboardResponse.MonthlyTrend> data =
                jdbcTemplate.query(
                        sql,
                        periodParams(
                                account.ownerKey(),
                                startMonth,
                                endMonth.plusMonths(1)
                        ),
                        (rs, rowNum) ->
                                new DashboardResponse.MonthlyTrend(
                                        rs.getString("month"),
                                        rs.getBigDecimal("credits"),
                                        rs.getBigDecimal("debits"),
                                        rs.getBigDecimal("expenses")
                                )
                );

        Map<String, DashboardResponse.MonthlyTrend>
                monthlyData = new HashMap<>();

        for (var item : data) {
            monthlyData.put(item.month(), item);
        }

        List<DashboardResponse.MonthlyTrend> result =
                new ArrayList<>();

        // Fill missing months with zero values

        for (int i = 0; i < months; i++) {

            String month =
                    startMonth.plusMonths(i).toString();

            result.add(
                    monthlyData.getOrDefault(
                            month,
                            new DashboardResponse.MonthlyTrend(
                                    month,
                                    BigDecimal.ZERO,
                                    BigDecimal.ZERO,
                                    BigDecimal.ZERO
                            )
                    )
            );
        }

        return result;
    }


    // 4. Recent transactions

    public List<DashboardResponse.RecentTransaction>
    getRecentTransactions(
            OidcUser principal,
            String requestedMonth,
            int limit) {

        if (limit < 1 || limit > 100) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Limit must be between 1 and 100"
            );
        }

        Account account = requireAccount(principal);

        YearMonth month = parseMonth(requestedMonth);

        String sql = """
                SELECT
                    id,
                    merchant,
                    amount,
                    %s AS expense_category,
                    payment_method,
                    transaction_type,
                    source,
                    transaction_date,
                    transaction_time_source,
                    EXISTS (
                        SELECT 1 FROM pending_transactions p
                        JOIN transaction_import_evidence e ON e.pending_id = p.id
                        WHERE p.approved_transaction_id = transactions.id
                        AND p.owner_key = transactions.owner_key
                        AND p.status = 'APPROVED' AND e.decision_reason = 'AUTO_APPROVED'
                    ) AS automatically_approved
                """.formatted(CATEGORY)

                + PERIOD_FILTER

                + """
                ORDER BY transaction_date DESC, id DESC
                LIMIT :limit
                """;

        var params = periodParams(
                account.ownerKey(),
                month,
                month.plusMonths(1)
        );

        params.addValue("limit", limit);

        return jdbcTemplate.query(
                sql,
                params,
                (rs, rowNum) ->
                        new DashboardResponse.RecentTransaction(
                                rs.getLong("id"),
                                rs.getString("merchant"),
                                rs.getBigDecimal("amount"),
                                rs.getString("expense_category"),
                                rs.getString("payment_method"),
                                rs.getString("transaction_type"),
                                rs.getString("source"),
                                rs.getObject(
                                                "transaction_date",
                                                LocalDateTime.class
                                        )
                                        .atZone(REPORT_ZONE)
                                        .toOffsetDateTime(),
                                rs.getString("transaction_time_source"),
                                rs.getBoolean("automatically_approved")
                        )
        );
    }


    // 5. Gmail sync status

    public DashboardResponse.SyncStatus getSyncStatus(
            OidcUser principal) {

        Account account = requireAccount(principal);

        return jdbcTemplate.query("""
                SELECT
                    last_sync_status,
                    enabled_at,
                    last_sync_at
                FROM gmail_connections
                WHERE user_id = :userId
                """,
                        new MapSqlParameterSource(
                                "userId",
                                account.userId()
                        ),
                        (rs, rowNum) ->
                                new DashboardResponse.SyncStatus(
                                        true,
                                        rs.getString("last_sync_status"),
                                        rs.getObject(
                                                "enabled_at",
                                                OffsetDateTime.class
                                        ),
                                        rs.getObject(
                                                "last_sync_at",
                                                OffsetDateTime.class
                                        )
                                )
                )
                .stream()
                .findFirst()
                .orElseGet(() ->
                        new DashboardResponse.SyncStatus(
                                false,
                                "NOT_ENABLED",
                                null,
                                null
                        )
                );
    }


    // 6. Common date range parameters

    private MapSqlParameterSource periodParams(

            String ownerKey,

            YearMonth startMonth,

            YearMonth endMonthExclusive) {

        return new MapSqlParameterSource()
                .addValue("ownerKey", ownerKey)
                .addValue(
                        "startDate",
                        startMonth.atDay(1).atStartOfDay()
                )
                .addValue(
                        "endDate",
                        endMonthExclusive.atDay(1).atStartOfDay()
                );
    }


    // 7. Validate requested month

    private YearMonth parseMonth(String value) {

        if (value == null || value.isBlank()) {

            return YearMonth.now(REPORT_ZONE);
        }

        try {

            if (!value.matches("[0-9]{4}-[0-9]{2}")) {
                throw new DateTimeException(
                        "Invalid month format"
                );
            }

            return YearMonth.parse(value);

        } catch (DateTimeException exception) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Month must be in YYYY-MM format"
            );
        }
    }


    // 8. Identify authenticated user

    private Account requireAccount(OidcUser principal) {

        if (principal == null
                || principal.getIdToken().getIssuer() == null
                || principal.getSubject() == null
                || principal.getSubject().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Authentication required"
            );
        }

        String ownerKey =
                principal.getIdToken().getIssuer().toString()
                        + "|" + principal.getSubject();

        var user = appUserRepository
                .findByOwnerKey(ownerKey)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "User account not found"
                        )
                );

        return new Account(
                user.getId(),
                ownerKey
        );
    }


    private record Account(

            Long userId,
            String ownerKey

    ) {}
}
