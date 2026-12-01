package com.oneforall.padobackend.entity;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "boost_ledger_entries",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_boost_ledger_user_operation",
                        columnNames = {"user_id", "operation_key"}),
                @UniqueConstraint(name = "uk_boost_ledger_source",
                        columnNames = {"source_type", "source_reference"})
        },
        check = @CheckConstraint(name = "ck_boost_ledger_balances",
                constraint = "delta <> 0 and balance_before >= 0 and balance_after >= 0 "
                        + "and balance_after = balance_before + delta"),
        indexes = {
                @Index(name = "idx_boost_ledger_user_created",
                        columnList = "user_id,created_at,id"),
                @Index(name = "idx_boost_ledger_product_created",
                        columnList = "product_id,created_at")
        })
@Getter
@Immutable
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BoostLedgerEntry {
    private static final int MAX_OPERATION_KEY_LENGTH = 100;
    private static final int MAX_SOURCE_REFERENCE_LENGTH = 100;
    private static final int MAX_REASON_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "actor_user_id", updatable = false)
    private Long actorUserId;

    @Column(name = "product_id", updatable = false)
    private Long productId;

    @Column(name = "product_title", length = 160, updatable = false)
    private String productTitle;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, length = 20, updatable = false)
    private BoostLedgerEntryType entryType;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 30, updatable = false)
    private BoostSourceType sourceType;

    @Column(nullable = false, updatable = false)
    private int delta;

    @Column(name = "balance_before", nullable = false, updatable = false)
    private int balanceBefore;

    @Column(name = "balance_after", nullable = false, updatable = false)
    private int balanceAfter;

    @Column(name = "operation_key", nullable = false, length = MAX_OPERATION_KEY_LENGTH,
            updatable = false)
    private String operationKey;

    @Column(name = "source_reference", length = MAX_SOURCE_REFERENCE_LENGTH, updatable = false)
    private String sourceReference;

    @Column(length = MAX_REASON_LENGTH, updatable = false)
    private String reason;

    @Column(name = "effective_from", updatable = false)
    private Instant effectiveFrom;

    @Column(name = "effective_until", updatable = false)
    private Instant effectiveUntil;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    private BoostLedgerEntry(Long userId, Long actorUserId, Long productId, String productTitle,
                             BoostLedgerEntryType entryType, BoostSourceType sourceType,
                             int delta, int balanceBefore, int balanceAfter,
                             String operationKey, String sourceReference, String reason,
                             Instant effectiveFrom, Instant effectiveUntil, Instant createdAt) {
        this.userId = Objects.requireNonNull(userId, "Boost beneficiary is required");
        this.actorUserId = actorUserId;
        this.productId = productId;
        this.productTitle = normalizeOptional(productTitle, 160, "Product title");
        this.entryType = Objects.requireNonNull(entryType, "Boost ledger entry type is required");
        this.sourceType = Objects.requireNonNull(sourceType, "Boost source type is required");
        if (delta == 0) throw new IllegalArgumentException("Boost delta must not be zero");
        if (balanceBefore < 0 || balanceAfter < 0 || balanceAfter != balanceBefore + delta) {
            throw new IllegalArgumentException("Boost ledger balances are inconsistent");
        }
        this.delta = delta;
        this.balanceBefore = balanceBefore;
        this.balanceAfter = balanceAfter;
        this.operationKey = normalizeRequired(
                operationKey, MAX_OPERATION_KEY_LENGTH, "Boost operation key");
        this.sourceReference = normalizeOptional(
                sourceReference, MAX_SOURCE_REFERENCE_LENGTH, "Boost source reference");
        this.reason = normalizeOptional(reason, MAX_REASON_LENGTH, "Boost reason");
        this.effectiveFrom = effectiveFrom;
        this.effectiveUntil = effectiveUntil;
        this.createdAt = Objects.requireNonNull(createdAt, "Boost ledger creation time is required");
    }

    public static BoostLedgerEntry openingBalance(User beneficiary, int balance, Instant createdAt) {
        Objects.requireNonNull(beneficiary, "Boost beneficiary is required");
        if (beneficiary.getId() == null) {
            throw new IllegalArgumentException("Boost beneficiary must be persisted");
        }
        if (balance <= 0) throw new IllegalArgumentException("Opening balance must be positive");
        return new BoostLedgerEntry(
                beneficiary.getId(), null, null, null,
                BoostLedgerEntryType.CREDIT, BoostSourceType.OPENING_BALANCE,
                balance, 0, balance,
                "OPENING_BALANCE:" + beneficiary.getId(), String.valueOf(beneficiary.getId()),
                "Opening balance migrated from users.boost_balance",
                null, null, createdAt);
    }

    public static BoostLedgerEntry membershipCredit(User beneficiary, User actor, int amount,
                                                     int balanceBefore, int balanceAfter,
                                                     Long paymentId, Instant createdAt) {
        Objects.requireNonNull(beneficiary, "Boost beneficiary is required");
        Objects.requireNonNull(actor, "Boost credit actor is required");
        Objects.requireNonNull(paymentId, "Membership payment is required");
        if (beneficiary.getId() == null || actor.getId() == null) {
            throw new IllegalArgumentException("Boost beneficiary and actor must be persisted");
        }
        if (amount <= 0) throw new IllegalArgumentException("Membership Boost credit must be positive");
        String reference = String.valueOf(paymentId);
        return new BoostLedgerEntry(
                beneficiary.getId(), actor.getId(), null, null,
                BoostLedgerEntryType.CREDIT, BoostSourceType.MEMBERSHIP_PAYMENT,
                amount, balanceBefore, balanceAfter,
                "MEMBERSHIP_PAYMENT:" + reference, reference, null,
                null, null, createdAt);
    }

    public static BoostLedgerEntry productBoost(User beneficiary, Product product,
                                                int balanceBefore, int balanceAfter,
                                                String operationKey, Instant effectiveFrom,
                                                Instant effectiveUntil, Instant createdAt) {
        Objects.requireNonNull(beneficiary, "Boost beneficiary is required");
        Objects.requireNonNull(product, "Boost product is required");
        if (beneficiary.getId() == null || product.getId() == null) {
            throw new IllegalArgumentException("Boost beneficiary and product must be persisted");
        }
        if (!Objects.equals(product.getOwner().getId(), beneficiary.getId())) {
            throw new IllegalArgumentException("Boost product owner must match beneficiary");
        }
        Objects.requireNonNull(effectiveFrom, "Product Boost effective time is required");
        Objects.requireNonNull(effectiveUntil, "Product Boost deadline is required");
        if (!effectiveUntil.isAfter(effectiveFrom)) {
            throw new IllegalArgumentException("Product Boost deadline must follow its effective time");
        }
        return new BoostLedgerEntry(
                beneficiary.getId(), beneficiary.getId(), product.getId(), product.getTitle(),
                BoostLedgerEntryType.DEBIT, BoostSourceType.PRODUCT_BOOST,
                -1, balanceBefore, balanceAfter,
                operationKey, null, null,
                effectiveFrom, effectiveUntil, createdAt);
    }

    public static BoostLedgerEntry adminAdjustment(User beneficiary, User actor, int delta,
                                                    int balanceBefore, int balanceAfter,
                                                    String operationKey, String reason,
                                                    Instant createdAt) {
        Objects.requireNonNull(beneficiary, "Boost beneficiary is required");
        Objects.requireNonNull(actor, "Boost adjustment actor is required");
        if (beneficiary.getId() == null || actor.getId() == null) {
            throw new IllegalArgumentException("Boost beneficiary and actor must be persisted");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Boost adjustment reason is required");
        }
        return new BoostLedgerEntry(
                beneficiary.getId(), actor.getId(), null, null,
                BoostLedgerEntryType.ADJUSTMENT, BoostSourceType.ADMIN_ADJUSTMENT,
                delta, balanceBefore, balanceAfter,
                operationKey, null, reason,
                null, null, createdAt);
    }

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }

    private static String normalizeRequired(String value, int maxLength, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return normalize(value, maxLength, field);
    }

    private static String normalizeOptional(String value, int maxLength, String field) {
        return value == null || value.isBlank() ? null : normalize(value, maxLength, field);
    }

    private static String normalize(String value, int maxLength, String field) {
        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(field + " must not exceed " + maxLength + " characters");
        }
        return normalized;
    }
}
