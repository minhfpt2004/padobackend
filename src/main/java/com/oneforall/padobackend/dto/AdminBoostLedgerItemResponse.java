package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostLedgerEntryType;
import com.oneforall.padobackend.entity.BoostSourceType;

import java.time.Instant;

public record AdminBoostLedgerItemResponse(
        Long id,
        Long userId,
        Long actorUserId,
        BoostLedgerEntryType entryType,
        BoostSourceType sourceType,
        int delta,
        int balanceBefore,
        int balanceAfter,
        Long productId,
        String productTitle,
        String sourceReference,
        Instant effectiveFrom,
        Instant effectiveUntil,
        String reason,
        Instant createdAt
) {
    public static AdminBoostLedgerItemResponse from(BoostLedgerEntry entry) {
        return new AdminBoostLedgerItemResponse(
                entry.getId(), entry.getUserId(), entry.getActorUserId(),
                entry.getEntryType(), entry.getSourceType(), entry.getDelta(),
                entry.getBalanceBefore(), entry.getBalanceAfter(),
                entry.getProductId(), entry.getProductTitle(), entry.getSourceReference(),
                entry.getEffectiveFrom(), entry.getEffectiveUntil(),
                entry.getReason(), entry.getCreatedAt());
    }
}
