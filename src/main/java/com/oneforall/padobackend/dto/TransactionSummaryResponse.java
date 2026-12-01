package com.oneforall.padobackend.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record TransactionSummaryResponse(Instant from, Instant to, TrendGranularity trendGranularity,
                                         List<CurrencySummary> currencies) {
    public enum TrendGranularity { DAY, MONTH }

    public record CurrencySummary(
            String currency, BigDecimal gmv, BigDecimal platformRevenue,
            BigDecimal membershipRevenue, BigDecimal boostRevenue,
            long completedOrders, long completedMembershipPayments, long completedBoostPurchases,
            List<RevenuePoint> revenueTrend
    ) {}

    public record RevenuePoint(String date, BigDecimal amount) {}
}
