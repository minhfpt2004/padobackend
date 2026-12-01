package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.TransactionPendingStage;
import com.oneforall.padobackend.entity.TransactionReasonCode;
import com.oneforall.padobackend.entity.TransactionStatus;

import java.time.Instant;

public record OrderTransactionSummary(Long id, String transactionCode, TransactionStatus status,
                                      TransactionPendingStage pendingStage, Instant expiresAt,
                                      TransactionReasonCode reasonCode) {
    public static OrderTransactionSummary from(FinancialTransaction entry) {
        return new OrderTransactionSummary(entry.getId(), entry.getTransactionCode(), entry.getStatus(),
                entry.getPendingStage(), entry.getExpiresAt(), entry.getReasonCode());
    }
}
