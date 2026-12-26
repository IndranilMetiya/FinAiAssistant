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
            long investmentNoticeCount, List<InvestmentNotice> investmentNotices
    ) {
        public Summary(String month, String currency, String timezone,
                       BigDecimal recordedCredits, BigDecimal recordedDebits, BigDecimal totalExpenses,
                       BigDecimal transfersIn, BigDecimal transfersOut, BigDecimal netCashFlow,
                       long transactionCount, long pendingReviewCount) {
            this(month, currency, timezone, recordedCredits, recordedDebits,
                    totalExpenses, transfersIn, transfersOut, netCashFlow, transactionCount,
                    pendingReviewCount, BigDecimal.ZERO, BigDecimal.ZERO, 0L, List.of());
        }
    }

    public record InvestmentNotice(Long id, String institution, String noticeType, OffsetDateTime receivedAt) {}

    public record CategoryExpense(String category, BigDecimal amount, long transactionCount) {}

    public record MonthlyTrend(String month, BigDecimal recordedCredits, BigDecimal recordedDebits, BigDecimal totalExpenses) {}

    public record RecentTransaction(
            Long id, String merchant, BigDecimal amount, String category, String paymentMethod,
            String transactionType, String source, OffsetDateTime transactionDate,
            String transactionTimeSource, boolean automaticallyApproved
    ) {
        public RecentTransaction(Long id, String merchant, BigDecimal amount, String category, String paymentMethod,
                                 String transactionType, String source, OffsetDateTime transactionDate) {
            this(id, merchant, amount, category, paymentMethod, transactionType, source, transactionDate, "UNKNOWN", false);
        }
        public RecentTransaction(Long id, String merchant, BigDecimal amount, String category, String paymentMethod,
                                 String transactionType, String source, OffsetDateTime transactionDate, String transactionTimeSource) {
            this(id, merchant, amount, category, paymentMethod, transactionType, source, transactionDate, transactionTimeSource, false);
        }
    }

    public record SyncStatus(boolean syncEnabled, String lastSyncStatus, OffsetDateTime enabledAt, OffsetDateTime lastSyncAt) {}
}
