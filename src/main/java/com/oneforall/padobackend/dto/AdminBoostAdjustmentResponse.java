package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.BoostLedgerEntry;

import java.time.Instant;

public record AdminBoostAdjustmentResponse(
        Long ledgerEntryId,
        Long userId,
        int delta,
        int balanceBefore,
        int balanceAfter,
        String reason,
        Instant createdAt,
        boolean replayed
) {
    public static AdminBoostAdjustmentResponse from(BoostLedgerEntry entry, boolean replayed) {
        return new AdminBoostAdjustmentResponse(
                entry.getId(), entry.getUserId(), entry.getDelta(),
                entry.getBalanceBefore(), entry.getBalanceAfter(), entry.getReason(),
                entry.getCreatedAt(), replayed);
    }
}
