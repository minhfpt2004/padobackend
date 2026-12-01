package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.TransactionActorRole;
import com.oneforall.padobackend.entity.TransactionNotification;
import com.oneforall.padobackend.entity.TransactionType;

import java.time.Instant;

public record TransactionNotificationResponse(
        long id, String transactionCode, TransactionType transactionType, TransactionActorRole recipientRole,
        TransactionNotification.Kind kind, Instant createdAt, Instant deadlineAt, Instant readAt,
        SourceType sourceType, Long referenceId, BoostDetails boost, PaymentDetails payment, ActivityDetails activity
) {
    public static TransactionNotificationResponse from(TransactionNotification notification, PaymentDetails payment) {
        if (notification.getActivityKey() != null) {
            return new TransactionNotificationResponse(notification.getId(), null, null, null,
                    notification.getKind(), notification.getCreatedAt(), notification.getDeadlineAt(), notification.getReadAt(),
                    SourceType.ACTIVITY, null, null, null,
                    new ActivityDetails(notification.getActivityTargetId(), notification.getActivityLabel()));
        }
        var boostEntry = notification.getBoostEntry();
        if (boostEntry != null) {
            return new TransactionNotificationResponse(notification.getId(), null, null, null,
                    notification.getKind(), notification.getCreatedAt(), null, notification.getReadAt(),
                    SourceType.BOOST_LEDGER, null, new BoostDetails(boostEntry.getId(), boostEntry.getProductId(),
                            boostEntry.getProductTitle(), boostEntry.getEffectiveUntil()), null, null);
        }
        var transaction = notification.getTransaction();
        TransactionActorRole role = transaction.getType() != TransactionType.ORDER_PAYMENT
                ? TransactionActorRole.PAYER
                : notification.getRecipientId().equals(transaction.getSellerId())
                    ? TransactionActorRole.SELLER : TransactionActorRole.BUYER;
        return new TransactionNotificationResponse(notification.getId(), transaction.getTransactionCode(),
                transaction.getType(), role, notification.getKind(), notification.getCreatedAt(),
                notification.getDeadlineAt(), notification.getReadAt(), SourceType.TRANSACTION,
                transaction.getReferenceId(), null, payment, null);
    }

    public enum SourceType { TRANSACTION, BOOST_LEDGER, ACTIVITY }

    public record ActivityDetails(long targetId, String label) {}

    public record BoostDetails(long ledgerEntryId, long productId, String productTitle, Instant boostedUntil) {}

    public record PaymentDetails(String planCode, String planName, Integer boostCredits) {}

    public record Inbox(TransactionPageResponse<TransactionNotificationResponse> notifications, long unreadCount) {}
}
