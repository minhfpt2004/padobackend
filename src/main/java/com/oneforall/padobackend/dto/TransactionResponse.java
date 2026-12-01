package com.oneforall.padobackend.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.TransactionPaymentMethod;
import com.oneforall.padobackend.entity.TransactionPendingStage;
import com.oneforall.padobackend.entity.TransactionReasonCode;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.entity.TransactionType;

import java.math.BigDecimal;
import java.time.Instant;

public record TransactionResponse(
        Long id, String transactionCode, TransactionType type,
        TransactionReferenceType referenceType, Long referenceId, int attemptNumber,
        BigDecimal amount, String currency, TransactionPaymentMethod paymentMethod,
        TransactionStatus status, TransactionPendingStage pendingStage, TransactionReasonCode reasonCode,
        Instant expiresAt, Instant completedAt, Instant failedAt, Instant cancelledAt, Instant refundedAt,
        Instant createdAt, Instant updatedAt, long version,
        @JsonInclude(JsonInclude.Include.NON_NULL) Reconciliation reconciliation
) {
    public static TransactionResponse from(FinancialTransaction entry, Reconciliation reconciliation) {
        return new TransactionResponse(entry.getId(), entry.getTransactionCode(), entry.getType(),
                entry.getReferenceType(), entry.getReferenceId(), entry.getAttemptNumber(),
                entry.getAmount(), entry.getCurrency(), entry.getPaymentMethod(),
                entry.getStatus(), entry.getPendingStage(), entry.getReasonCode(),
                entry.getExpiresAt(), entry.getCompletedAt(), entry.getFailedAt(), entry.getCancelledAt(),
                entry.getRefundedAt(), entry.getCreatedAt(), entry.getUpdatedAt(), entry.getVersion(), reconciliation);
    }

    public record Reconciliation(Long buyerId, Long sellerId, Long payerId, Long payeeId,
                                 String transferCode, String reason) {
        public static Reconciliation from(FinancialTransaction entry, String transferCode) {
            return new Reconciliation(entry.getBuyerId(), entry.getSellerId(), entry.getPayerId(),
                    entry.getPayeeId(), transferCode, entry.getReason());
        }
    }
}
