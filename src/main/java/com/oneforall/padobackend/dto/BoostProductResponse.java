package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.BoostLedgerEntry;

import java.time.Instant;

public record BoostProductResponse(
        Long ledgerEntryId,
        Long productId,
        int balanceBefore,
        int balanceAfter,
        Instant effectiveFrom,
        Instant boostedUntil,
        boolean replayed
) {
    public static BoostProductResponse from(BoostLedgerEntry entry, boolean replayed) {
        return new BoostProductResponse(
                entry.getId(), entry.getProductId(),
                entry.getBalanceBefore(), entry.getBalanceAfter(),
                entry.getEffectiveFrom(), entry.getEffectiveUntil(), replayed);
    }
}
