package com.oneforall.padobackend.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "transaction_notifications", uniqueConstraints = {
        @UniqueConstraint(name = "uk_transaction_notification_milestone",
                columnNames = {"transaction_id", "recipient_id", "kind"}),
        @UniqueConstraint(name = "uk_transaction_notification_boost",
                columnNames = {"boost_ledger_entry_id", "recipient_id", "kind"}),
        @UniqueConstraint(name = "uk_notification_activity", columnNames = {"recipient_id", "kind", "activity_key"})
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TransactionNotification {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transaction_id", updatable = false,
            foreignKey = @ForeignKey(name = "fk_transaction_notifications_transaction"))
    private FinancialTransaction transaction;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "boost_ledger_entry_id", updatable = false,
            foreignKey = @ForeignKey(name = "fk_transaction_notifications_boost"))
    private BoostLedgerEntry boostEntry;

    @Column(name = "activity_key", length = 100, updatable = false)
    private String activityKey;

    @Column(name = "activity_target_id", updatable = false)
    private Long activityTargetId;

    @Column(name = "activity_label", length = 160, updatable = false)
    private String activityLabel;

    @Column(name = "recipient_id", nullable = false, updatable = false)
    private Long recipientId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 24)
    private Kind kind;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "deadline_at", updatable = false)
    private Instant deadlineAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "read_at")
    private Instant readAt;

    public TransactionNotification(FinancialTransaction transaction, Long recipientId, Kind kind, Instant now) {
        this(transaction, recipientId, kind, now, null);
    }

    public TransactionNotification(FinancialTransaction transaction, Long recipientId, Kind kind,
                                   Instant now, Instant deadlineAt) {
        this.transaction = transaction;
        this.recipientId = recipientId;
        this.kind = kind;
        this.createdAt = now;
        this.deadlineAt = deadlineAt;
        // Reminder delivery is produced by the worker itself, under the ledger lock.
        if (deadlineAt != null) this.publishedAt = now;
    }

    public static TransactionNotification forBoost(BoostLedgerEntry entry, Kind kind, Instant occurredAt) {
        if (entry.getSourceType() != BoostSourceType.PRODUCT_BOOST || entry.getId() == null) {
            throw new IllegalArgumentException("Expected a saved product Boost debit");
        }
        if (kind != Kind.BOOST_APPLIED && kind != Kind.BOOST_EXPIRED) {
            throw new IllegalArgumentException("Expected a product Boost notification kind");
        }
        var notification = new TransactionNotification();
        notification.boostEntry = entry;
        notification.recipientId = entry.getUserId();
        notification.kind = kind;
        notification.createdAt = occurredAt;
        return notification;
    }

    public static TransactionNotification forActivity(long recipientId, Kind kind, String key, long targetId,
                                                       String label, Instant now, Instant deadline) {
        var notification = new TransactionNotification();
        notification.recipientId = recipientId;
        notification.kind = kind;
        notification.activityKey = key;
        notification.activityTargetId = targetId;
        notification.activityLabel = label;
        notification.createdAt = now;
        notification.deadlineAt = deadline;
        notification.publishedAt = now;
        return notification;
    }

    public enum Kind {
        CREATED, CONFIRMED, SUCCEEDED, CANCELLED, FAILED, TIMED_OUT,
        REMIND_SELLER, REMIND_BUYER, REMIND_PAYER, BOOST_APPLIED, BOOST_EXPIRED,
        REPORT_RESOLVED, REPORT_DISMISSED, PRODUCT_APPROVED, PRODUCT_REJECTED,
        REVIEW_RECEIVED, REVIEW_REPLIED, MEMBERSHIP_EXPIRING, CHAT_MESSAGE
    }
}
