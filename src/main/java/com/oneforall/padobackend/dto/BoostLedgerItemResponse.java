package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostLedgerEntryType;
import com.oneforall.padobackend.entity.BoostSourceType;

import java.time.Instant;

public record BoostLedgerItemResponse(
        Long id,
        BoostLedgerEntryType entryType,
        BoostSourceType sourceType,
        int delta,
        int balanceBefore,
        int balanceAfter,
        Long productId,
        String productTitle,
        Instant effectiveFrom,
        Instant effectiveUntil,
        String reason,
        Instant createdAt
) {
    public static BoostLedgerItemResponse from(BoostLedgerEntry entry) {
        return new BoostLedgerItemResponse(
                entry.getId(), entry.getEntryType(), entry.getSourceType(), entry.getDelta(),
                entry.getBalanceBefore(), entry.getBalanceAfter(),
                entry.getProductId(), entry.getProductTitle(),
                entry.getEffectiveFrom(), entry.getEffectiveUntil(),
                entry.getReason(), entry.getCreatedAt());
    }
}
