package com.finagent.backend.dto.response;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public final class DashboardResponse {
    private DashboardResponse() {}

    public record Summary(
            String month, String currency, String timezone,
            BigDecimal recordedCredits, BigDecimal recordedDebits, BigDecimal totalExpenses,
            BigDecimal transfersIn, BigDecimal transfersOut, BigDecimal netCashFlow,
            long transactionCount, long pendingReviewCount,
            BigDecimal investmentsIn, BigDecimal investmentsOut,
            long investmentNoticeCount, List<InvestmentNotice> investmentNotices,
            BigDecimal refunds, BigDecimal cardBillPayments,
            BigDecimal investmentsAwaitingDebit
    ) {
        public Summary(String month, String currency, String timezone,
                       BigDecimal recordedCredits, BigDecimal recordedDebits, BigDecimal totalExpenses,
                       BigDecimal transfersIn, BigDecimal transfersOut, BigDecimal netCashFlow,
                       long transactionCount, long pendingReviewCount) {
            this(month, currency, timezone, recordedCredits, recordedDebits,
                    totalExpenses, transfersIn, transfersOut, netCashFlow, transactionCount,
                    pendingReviewCount, BigDecimal.ZERO, BigDecimal.ZERO, 0L, List.of(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        }
    }

    public record InvestmentNotice(Long id, String institution, String noticeType, OffsetDateTime receivedAt) {}

    public record CategoryExpense(String category, BigDecimal amount, long transactionCount) {}

    public record MonthlyTrend(String month, BigDecimal recordedCredits, BigDecimal recordedDebits, BigDecimal totalExpenses,
                               BigDecimal investments) {}

    public record MerchantTotal(String merchant, BigDecimal amount, long transactionCount) {}

    /** Everything confirmed so far. The month fields are null until something is confirmed. */
    public record AllTime(String firstMonth, String lastMonth, long transactionCount,
                          BigDecimal recordedCredits, BigDecimal recordedDebits, BigDecimal totalExpenses,
                          BigDecimal investments,
                          List<CategoryExpense> categories, List<MonthlyTrend> trend, List<MerchantTotal> merchants) {}

    public record RecentTransaction(
            Long id, String merchant, BigDecimal amount, String category, String paymentMethod,
            String transactionType, String source, OffsetDateTime transactionDate,
            String transactionTimeSource, boolean automaticallyApproved,
            long version, String upiId, String sources,
            // It came from an alert or statement, so its approval can be undone.
            boolean reviewable
    ) {
        public RecentTransaction(Long id, String merchant, BigDecimal amount, String category, String paymentMethod,
                                 String transactionType, String source, OffsetDateTime transactionDate) {
            this(id, merchant, amount, category, paymentMethod, transactionType, source, transactionDate, "UNKNOWN", false, 0L, null, source, false);
        }
        public RecentTransaction(Long id, String merchant, BigDecimal amount, String category, String paymentMethod,
                                 String transactionType, String source, OffsetDateTime transactionDate, String transactionTimeSource) {
            this(id, merchant, amount, category, paymentMethod, transactionType, source, transactionDate, transactionTimeSource, false, 0L, null, source, false);
        }
    }

    public record SyncStatus(boolean syncEnabled, String lastSyncStatus, OffsetDateTime enabledAt, OffsetDateTime lastSyncAt) {}
}
