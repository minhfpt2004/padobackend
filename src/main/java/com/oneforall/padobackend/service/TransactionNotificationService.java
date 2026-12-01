package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.TransactionNotificationResponse;
import com.oneforall.padobackend.dto.TransactionNotificationResponse.PaymentDetails;
import com.oneforall.padobackend.dto.TransactionPageResponse;
import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.MembershipPayment;
import com.oneforall.padobackend.entity.PaymentStatus;
import com.oneforall.padobackend.entity.TransactionEventType;
import com.oneforall.padobackend.entity.TransactionNotification;
import com.oneforall.padobackend.entity.TransactionNotification.Kind;
import com.oneforall.padobackend.entity.TransactionType;
import com.oneforall.padobackend.entity.UserModerationStatus;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.TransactionNotificationRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

@Service
public class TransactionNotificationService {
    private final TransactionNotificationRepository notifications;
    private final UserRepository users;
    private final MembershipPaymentRepository payments;
    private final BoostLedgerRepository boosts;
    private final Clock clock;

    public TransactionNotificationService(TransactionNotificationRepository notifications,
                                          UserRepository users, MembershipPaymentRepository payments,
                                          BoostLedgerRepository boosts, Clock clock) {
        this.notifications = notifications;
        this.users = users;
        this.payments = payments;
        this.boosts = boosts;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(FinancialTransaction transaction, TransactionEventType event, Instant now) {
        Kind kind = switch (event) {
            case TRANSACTION_CREATED -> Kind.CREATED;
            case ORDER_ACCEPTED -> Kind.CONFIRMED;
            case ORDER_COMPLETED, PAYMENT_CONFIRMED -> Kind.SUCCEEDED;
            case TRANSACTION_CANCELLED -> Kind.CANCELLED;
            case TRANSACTION_FAILED -> Kind.FAILED;
            case TRANSACTION_TIMED_OUT -> Kind.TIMED_OUT;
            case LEGACY_BACKFILLED, TRANSACTION_REFUNDED -> null;
        };
        if (kind == null) return;
        notifications.save(new TransactionNotification(transaction, transaction.getPayerId(), kind, now));
        if (transaction.getType() == TransactionType.ORDER_PAYMENT) {
            notifications.save(new TransactionNotification(transaction, transaction.getSellerId(), kind, now));
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueBoostApplied(BoostLedgerEntry entry) {
        notifications.save(TransactionNotification.forBoost(entry, Kind.BOOST_APPLIED, entry.getCreatedAt()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueBoostExpired(BoostLedgerEntry entry, Instant occurredAt) {
        if (!notifications.existsByBoostEntryIdAndRecipientIdAndKind(entry.getId(), entry.getUserId(), Kind.BOOST_EXPIRED)) {
            notifications.save(TransactionNotification.forBoost(entry, Kind.BOOST_EXPIRED, occurredAt));
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueActivity(long recipientId, Kind kind, String key, long targetId, String label, Instant now) {
        notifications.save(TransactionNotification.forActivity(recipientId, kind, key, targetId, label, now, null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void markReadChatMessages(long recipientId, long conversationId, Instant now) {
        notifications.markReadChatMessages(recipientId, conversationId, now);
    }

    @Transactional
    public void remindMembership(long userId, Instant now, Instant until) {
        var user = users.findByIdForUpdate(userId).orElse(null);
        if (user == null || user.getMembershipPlan() == null
                || (user.getModerationStatus() != UserModerationStatus.ACTIVE
                    && user.getModerationStatus() != UserModerationStatus.WARNED)) return;
        var deadline = user.getMembershipExpiresAt();
        if (deadline == null || !deadline.isAfter(now) || deadline.isAfter(until)
                || notifications.existsByRecipientIdAndKindAndDeadlineAt(userId, Kind.MEMBERSHIP_EXPIRING, deadline)) return;
        notifications.save(TransactionNotification.forActivity(userId, Kind.MEMBERSHIP_EXPIRING,
                deadline.toString(), userId, user.getMembershipPlan().getName(), now, deadline));
    }

    @Transactional(readOnly = true)
    public TransactionNotificationResponse.Inbox inbox(String email, int page, int size) {
        long recipientId = recipientId(email);
        var rows = notifications.findByRecipientIdAndPublishedAtIsNotNullOrderByCreatedAtDescIdDesc(
                recipientId, PageRequest.of(page, size));
        var paymentIds = rows.stream().map(TransactionNotificationService::successfulPaymentId)
                .filter(Objects::nonNull).collect(toSet());
        var details = paidDetails(paymentIds, recipientId);
        return new TransactionNotificationResponse.Inbox(
                TransactionPageResponse.from(rows.map(notice -> {
                    Long paymentId = successfulPaymentId(notice);
                    return TransactionNotificationResponse.from(notice, paymentId == null ? null : details.get(paymentId));
                })),
                notifications.countByRecipientIdAndPublishedAtIsNotNullAndReadAtIsNull(recipientId));
    }

    private static Long successfulPaymentId(TransactionNotification notice) {
        var transaction = notice.getTransaction();
        return notice.getKind() == Kind.SUCCEEDED && transaction != null
                && transaction.getType() != TransactionType.ORDER_PAYMENT ? transaction.getReferenceId() : null;
    }

    private Map<Long, PaymentDetails> paidDetails(Set<Long> paymentIds, long recipientId) {
        if (paymentIds.isEmpty()) return Map.of();
        var credits = boosts.findBySourceTypeAndSourceReferenceIn(BoostSourceType.MEMBERSHIP_PAYMENT,
                        paymentIds.stream().map(Object::toString).toList()).stream()
                .filter(entry -> entry.getUserId() == recipientId && entry.getDelta() > 0)
                .collect(toMap(BoostLedgerEntry::getSourceReference, BoostLedgerEntry::getDelta));
        return payments.findAllById(paymentIds).stream()
                .filter(payment -> payment.getUserId() == recipientId && payment.getStatus() == PaymentStatus.PAID)
                .collect(toMap(MembershipPayment::getId, payment -> new PaymentDetails(payment.getPlanCode(),
                        payment.getPlanName(), credits.get(payment.getId().toString()))));
    }

    @Transactional
    public void markRead(String email, long id) {
        if (notifications.markRead(id, recipientId(email), clock.instant()) == 0) {
            throw new ResourceNotFoundException("Notification not found");
        }
    }

    private long recipientId(String email) {
        return users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found")).getId();
    }
}
