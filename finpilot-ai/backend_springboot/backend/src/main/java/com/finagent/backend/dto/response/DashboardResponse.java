package com.finagent.backend.dto.response;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public final class DashboardResponse {

    private DashboardResponse() {
    }

    public record Summary(

            String month,
            String currency,
            String timezone,

            BigDecimal recordedCredits,
            BigDecimal recordedDebits,

            BigDecimal totalExpenses,

            BigDecimal transfersIn,
            BigDecimal transfersOut,

            BigDecimal netCashFlow,

            long transactionCount,
            long pendingReviewCount

    ) {}


    public record CategoryExpense(

            String category,
            BigDecimal amount,
            long transactionCount

    ) {}


    public record MonthlyTrend(

            String month,
            BigDecimal recordedCredits,
            BigDecimal recordedDebits,
            BigDecimal totalExpenses

    ) {}


    public record RecentTransaction(

            Long id,
            String merchant,
            BigDecimal amount,
            String category,
            String paymentMethod,
            String transactionType,
            String source,
            OffsetDateTime transactionDate

    ) {}


    public record SyncStatus(

            boolean syncEnabled,
            String lastSyncStatus,
            OffsetDateTime enabledAt,
            OffsetDateTime lastSyncAt

    ) {}
}