package com.oneforall.padobackend.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "financial_transactions")
@Getter
@Setter
@NoArgsConstructor
public class FinancialTransaction {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Setter(lombok.AccessLevel.NONE)
    private Long id;

    @Column(name = "transaction_code", nullable = false, length = 64, updatable = false)
    private String transactionCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false)
    private TransactionType type;

    // Together these fields point to exactly one concrete order or membership payment row.
    @Enumerated(EnumType.STRING)
    @Column(name = "reference_type", nullable = false, length = 24, updatable = false)
    private TransactionReferenceType referenceType;

    @Column(name = "reference_id", nullable = false, updatable = false)
    private Long referenceId;

    @Column(name = "attempt_number", nullable = false, updatable = false)
    private int attemptNumber = 1;

    @Column(name = "buyer_id", updatable = false)
    private Long buyerId;

    @Column(name = "seller_id", updatable = false)
    private Long sellerId;

    @Column(name = "payer_id", nullable = false, updatable = false)
    private Long payerId;

    @Column(name = "payee_id", updatable = false)
    private Long payeeId;

    @Column(nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency = "VND";

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_method", nullable = false, length = 20, updatable = false)
    private TransactionPaymentMethod paymentMethod;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private TransactionStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "pending_stage", length = 40)
    private TransactionPendingStage pendingStage;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", length = 32)
    private TransactionReasonCode reasonCode;

    @Column(length = 2000)
    private String reason;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "failed_at")
    private Instant failedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "refunded_at")
    private Instant refundedAt;

    @Column(name = "idempotency_key", length = 150, updatable = false)
    private String idempotencyKey;

    @Column(name = "request_fingerprint", length = 64, updatable = false)
    private String requestFingerprint;

    @Version
    @Setter(lombok.AccessLevel.NONE)
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
