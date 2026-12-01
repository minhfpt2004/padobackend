package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.TransactionReferenceType;

import java.time.Instant;

public record TransactionDeadline(Long id, TransactionReferenceType referenceType, Long referenceId, Instant expiresAt) {
    public static TransactionDeadline from(FinancialTransaction entry) {
        return new TransactionDeadline(entry.getId(), entry.getReferenceType(), entry.getReferenceId(),
                entry.getExpiresAt());
    }
}
