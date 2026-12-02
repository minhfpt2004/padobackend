package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.*;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.TransactionEventRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class FinancialTransactionService {
    private final FinancialTransactionRepository transactions;
    private final TransactionEventRepository events;
    private final AuditService audit;
    private final TransactionNotificationService notifications;
    private final Clock clock;
    private final Duration sellerWindow;
    private final Duration completionWindow;
    private final Duration membershipWindow;
    private final Duration boostWindow;

    public FinancialTransactionService(FinancialTransactionRepository transactions,
                                       TransactionEventRepository events, AuditService audit,
                                       TransactionNotificationService notifications, Clock clock,
            @Value("${app.transaction.order-awaiting-seller-timeout-hours:24}") long sellerHours,
            @Value("${app.transaction.order-awaiting-completion-timeout-days:7}") long completionDays,
            @Value("${app.transaction.membership-payment-timeout-minutes:30}") long membershipMinutes,
            @Value("${app.transaction.boost-purchase-timeout-minutes:30}") long boostMinutes) {
        this.transactions = transactions;
        this.events = events;
        this.audit = audit;
        this.notifications = notifications;
        this.clock = clock;
        sellerWindow = Duration.ofHours(sellerHours);
        completionWindow = Duration.ofDays(completionDays);
        membershipWindow = Duration.ofMinutes(membershipMinutes);
        boostWindow = Duration.ofMinutes(boostMinutes);
    }

    public Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    public record CreationKey(String scope, String fingerprint) {
        public static CreationKey from(TransactionReferenceType type, Long actorId, String raw,
                                       Object... requestParts) {
            if (raw == null) return new CreationKey(null, null);
            String key = raw.trim();
            if (key.isEmpty() || key.length() > 128) {
                throw new BadRequestException("Idempotency-Key must contain 1 to 128 characters");
            }
            return new CreationKey("CREATE:" + digest(type, actorId, key), digest(requestParts));
        }

        private static String digest(Object... parts) {
            try {
                var digest = MessageDigest.getInstance("SHA-256");
                for (Object part : parts) {
                    byte[] bytes = part == null ? null : part.toString().getBytes(StandardCharsets.UTF_8);
                    digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes == null ? -1 : bytes.length).array());
                    if (bytes != null) digest.update(bytes);
                }
                return HexFormat.of().formatHex(digest.digest());
            } catch (NoSuchAlgorithmException exception) {
                throw new IllegalStateException(exception);
            }
        }
    }

    // Caller serializes keyed creates by locking the actor before checking for a replay.
    public Optional<Long> replay(CreationKey key) {
        if (key.scope() == null) return Optional.empty();
        return transactions.findByIdempotencyKey(key.scope()).map(transaction -> {
            if (!key.fingerprint().equals(transaction.getRequestFingerprint())) {
                throw new ConflictException("Idempotency-Key was already used with a different request");
            }
            return transaction.getReferenceId();
        });
    }

    public void createOrder(PurchaseOrder order, User buyer, CreationKey key, Instant now) {
        var transaction = orderSnapshot(order);
        pending(transaction, TransactionPendingStage.AWAITING_SELLER, now.plus(sellerWindow));
        insert(transaction, buyer, TransactionActorRole.BUYER, key, now);
    }

    public void createPayment(MembershipPayment payment, MembershipPlan plan, User payer,
                              CreationKey key, Instant now) {
        var transaction = new FinancialTransaction();
        transaction.setTransactionCode("TX-PAY-" + payment.getId());
        transaction.setType(paymentType(plan));
        transaction.setReferenceType(TransactionReferenceType.MEMBERSHIP_PAYMENT);
        transaction.setReferenceId(payment.getId());
        transaction.setPayerId(payment.getUserId());
        transaction.setAmount(payment.getAmount());
        transaction.setPaymentMethod(TransactionPaymentMethod.valueOf(payment.getPaymentMethod().name()));
        pending(transaction, TransactionPendingStage.AWAITING_PAYMENT_CONFIRMATION,
                now.plus(transaction.getType() == TransactionType.BOOST_PURCHASE ? boostWindow : membershipWindow));
        insert(transaction, payer, TransactionActorRole.PAYER, key, now);
    }

    public static TransactionType paymentType(MembershipPlan plan) {
        return plan.getBillingCycle() == BillingCycle.PER_USE
                ? TransactionType.BOOST_PURCHASE : TransactionType.MEMBERSHIP_PAYMENT;
    }

    public FinancialTransaction lockOrder(PurchaseOrder order) {
        FinancialTransaction transaction = transactions.findReferenceForUpdate(TransactionReferenceType.ORDER, order.getId())
                .orElseGet(() -> captureLegacyOrder(order));
        OrderStatus expected = switch (transaction.getStatus()) {
            case PENDING -> OrderStatus.PENDING;
            case PROCESSING -> OrderStatus.CONFIRMED;
            case SUCCEEDED -> OrderStatus.COMPLETED;
            case FAILED, CANCELLED -> OrderStatus.CANCELLED;
            case REFUNDED -> throw new ConflictException("Refund is not supported for an order");
        };
        if (order.getStatus() != expected) throw new ConflictException("Order and ledger states need reconciliation");
        return transaction;
    }

    public FinancialTransaction lockPayment(Long id) {
        return transactions.findReferenceForUpdate(TransactionReferenceType.MEMBERSHIP_PAYMENT, id)
                .orElseThrow(() -> new ConflictException("Payment ledger is unavailable"));
    }

    private FinancialTransaction captureLegacyOrder(PurchaseOrder order) {
        var transaction = orderSnapshot(order);
        Instant now = now();
        switch (order.getStatus()) {
            case PENDING -> pending(transaction, TransactionPendingStage.AWAITING_SELLER, now.plus(sellerWindow));
            case CONFIRMED -> {
                transaction.setStatus(TransactionStatus.PROCESSING);
                transaction.setPendingStage(TransactionPendingStage.AWAITING_COMPLETION);
                transaction.setExpiresAt(now.plus(completionWindow));
            }
            case COMPLETED -> {
                transaction.setStatus(TransactionStatus.SUCCEEDED);
                transaction.setCompletedAt(order.getCompletedAt() == null ? order.getUpdatedAt() : order.getCompletedAt());
            }
            case CANCELLED -> {
                transaction.setStatus(TransactionStatus.CANCELLED);
                transaction.setCancelledAt(order.getCancelledAt() == null ? order.getUpdatedAt() : order.getCancelledAt());
                transaction.setReasonCode(TransactionReasonCode.LEGACY_CANCELLED);
            }
        }
        transaction.setCreatedAt(order.getCreatedAt());
        transaction.setUpdatedAt(now);
        transaction.setIdempotencyKey("BACKFILL:ORDER:" + order.getId());
        transactions.save(transaction);
        append(transaction, null, TransactionEventType.LEGACY_BACKFILLED,
                AuditEventType.FINANCIAL_TRANSACTION_BACKFILLED, null, TransactionActorRole.SYSTEM,
                now, Map.of("legacyStatus", order.getStatus().name(), "capturedOnWrite", true));
        return transaction;
    }

    private FinancialTransaction orderSnapshot(PurchaseOrder order) {
        var transaction = new FinancialTransaction();
        transaction.setTransactionCode("TX-ORD-" + order.getId());
        transaction.setType(TransactionType.ORDER_PAYMENT);
        transaction.setReferenceType(TransactionReferenceType.ORDER);
        transaction.setReferenceId(order.getId());
        transaction.setBuyerId(order.getBuyerId());
        transaction.setSellerId(order.getSellerId());
        transaction.setPayerId(order.getBuyerId());
        transaction.setPayeeId(order.getSellerId());
        transaction.setAmount(order.getTotalAmount());
        transaction.setPaymentMethod(TransactionPaymentMethod.OFF_PLATFORM);
        return transaction;
    }

    private void insert(FinancialTransaction transaction, User actor, TransactionActorRole role,
                        CreationKey key, Instant now) {
        transaction.setCreatedAt(now);
        transaction.setUpdatedAt(now);
        transaction.setIdempotencyKey(key.scope());
        transaction.setRequestFingerprint(key.fingerprint());
        transactions.save(transaction);
        append(transaction, null, TransactionEventType.TRANSACTION_CREATED,
                AuditEventType.FINANCIAL_TRANSACTION_CREATED, actor, role, now, Map.of());
    }

    public boolean due(FinancialTransaction transaction, Instant now) {
        return transaction.getExpiresAt() != null && !transaction.getExpiresAt().isAfter(now);
    }

    public void verifyReplayReason(FinancialTransaction transaction, TransactionEventType eventType, String reason) {
        Object recorded = events.findFirstByTransactionIdAndEventTypeOrderByIdDesc(transaction.getId(), eventType)
                .map(event -> event.getMetadata().get("actionReason"))
                .orElse(null);
        if (!Objects.equals(recorded, reason)) {
            throw new ConflictException("The action was already recorded with a different reason");
        }
    }

    public void acceptOrder(FinancialTransaction transaction, User actor, TransactionActorRole role,
                            String reason, Instant now) {
        requireReference(transaction, TransactionReferenceType.ORDER);
        require(transaction, TransactionStatus.PENDING, now);
        transaction.setStatus(TransactionStatus.PROCESSING);
        transaction.setPendingStage(TransactionPendingStage.AWAITING_COMPLETION);
        transaction.setExpiresAt(now.plus(completionWindow));
        transaction.setUpdatedAt(now);
        append(transaction, TransactionStatus.PENDING, TransactionEventType.ORDER_ACCEPTED,
                AuditEventType.FINANCIAL_TRANSACTION_PROCESSING, actor, role, now, reasonMetadata(reason));
    }

    public void completeOrder(FinancialTransaction transaction, User actor, TransactionActorRole role,
                              String reason, Instant now) {
        requireReference(transaction, TransactionReferenceType.ORDER);
        require(transaction, TransactionStatus.PROCESSING, now);
        succeed(transaction, TransactionEventType.ORDER_COMPLETED, actor, role, reason, now);
    }

    public void confirmPayment(FinancialTransaction transaction, User actor, TransactionActorRole role,
                               String reason, Instant now) {
        requireReference(transaction, TransactionReferenceType.MEMBERSHIP_PAYMENT);
        require(transaction, TransactionStatus.PENDING, now);
        succeed(transaction, TransactionEventType.PAYMENT_CONFIRMED, actor, role, reason, now);
    }

    private void succeed(FinancialTransaction transaction, TransactionEventType eventType, User actor,
                         TransactionActorRole role, String reason, Instant now) {
        TransactionStatus previous = end(transaction, TransactionStatus.SUCCEEDED, null, null, now);
        transaction.setCompletedAt(now);
        append(transaction, previous, eventType, AuditEventType.FINANCIAL_TRANSACTION_SUCCEEDED,
                actor, role, now, reasonMetadata(reason));
    }

    public void cancel(FinancialTransaction transaction, User actor, TransactionActorRole role,
                       TransactionReasonCode code, String reason, Instant now, Map<String, Object> metadata) {
        requireActive(transaction);
        if (due(transaction, now)) throw new IllegalStateException("Expired rows must be timed out first");
        TransactionStatus previous = end(transaction, TransactionStatus.CANCELLED, code, reason, now);
        transaction.setCancelledAt(now);
        append(transaction, previous, TransactionEventType.TRANSACTION_CANCELLED,
                AuditEventType.FINANCIAL_TRANSACTION_CANCELLED, actor, role, now, metadata);
    }

    public void timeout(FinancialTransaction transaction, Instant now) {
        requireActive(transaction);
        if (!due(transaction, now)) throw new IllegalStateException("Transaction deadline has not passed");
        Instant deadline = transaction.getExpiresAt();
        TransactionStatus previous = end(transaction, TransactionStatus.FAILED, TransactionReasonCode.TIMEOUT, null, now);
        transaction.setFailedAt(now);
        append(transaction, previous, TransactionEventType.TRANSACTION_TIMED_OUT,
                AuditEventType.FINANCIAL_TRANSACTION_TIMED_OUT, null, TransactionActorRole.SYSTEM,
                now, Map.of("expiredDeadline", deadline.toString()));
    }

    public void rejectPayment(FinancialTransaction transaction, User admin, TransactionReasonCode code,
                              String reason, Instant now) {
        requireReference(transaction, TransactionReferenceType.MEMBERSHIP_PAYMENT);
        if (code != TransactionReasonCode.ADMIN_REJECTED && code != TransactionReasonCode.PAYMENT_MISMATCH) {
            throw new BadRequestException("Invalid admin payment rejection code");
        }
        require(transaction, TransactionStatus.PENDING, now);
        end(transaction, TransactionStatus.FAILED, code, reason, now);
        transaction.setFailedAt(now);
        append(transaction, TransactionStatus.PENDING, TransactionEventType.TRANSACTION_FAILED,
                AuditEventType.FINANCIAL_TRANSACTION_FAILED, admin, TransactionActorRole.ADMIN, now, Map.of());
    }

    public void rejectProviderPayment(FinancialTransaction transaction, String reason, Instant now) {
        requireReference(transaction, TransactionReferenceType.MEMBERSHIP_PAYMENT);
        require(transaction, TransactionStatus.PENDING, now);
        end(transaction, TransactionStatus.FAILED, TransactionReasonCode.PAYMENT_MISMATCH, reason, now);
        transaction.setFailedAt(now);
        append(transaction, TransactionStatus.PENDING, TransactionEventType.TRANSACTION_FAILED,
                AuditEventType.FINANCIAL_TRANSACTION_FAILED, null, TransactionActorRole.PROVIDER,
                now, Map.of("providerVerified", true));
    }

    private static void pending(FinancialTransaction transaction, TransactionPendingStage stage, Instant deadline) {
        transaction.setStatus(TransactionStatus.PENDING);
        transaction.setPendingStage(stage);
        transaction.setExpiresAt(deadline);
    }

    private static void requireReference(FinancialTransaction transaction, TransactionReferenceType reference) {
        if (transaction.getReferenceType() != reference) {
            throw new IllegalArgumentException("Transaction action does not match its reference type");
        }
    }

    private void require(FinancialTransaction transaction, TransactionStatus expected, Instant now) {
        if (transaction.getStatus() != expected || due(transaction, now)) {
            throw new ConflictException("Transaction is not eligible for this action");
        }
    }

    private static void requireActive(FinancialTransaction transaction) {
        if (transaction.getStatus() != TransactionStatus.PENDING
                && transaction.getStatus() != TransactionStatus.PROCESSING) {
            throw new ConflictException("Transaction is already terminal");
        }
    }

    private static TransactionStatus end(FinancialTransaction transaction, TransactionStatus status,
                                         TransactionReasonCode code, String reason, Instant now) {
        TransactionStatus previous = transaction.getStatus();
        transaction.setStatus(status);
        transaction.setReasonCode(code);
        transaction.setReason(reason);
        transaction.setPendingStage(null);
        transaction.setExpiresAt(null);
        transaction.setUpdatedAt(now);
        return previous;
    }

    public static Map<String, Object> reasonMetadata(String reason) {
        return reason == null ? Map.of() : Map.of("actionReason", reason);
    }

    private void append(FinancialTransaction transaction, TransactionStatus previous,
                        TransactionEventType eventType, AuditEventType auditType, User actor,
                        TransactionActorRole role, Instant now, Map<String, Object> metadata) {
        events.save(new TransactionEvent(transaction, eventType, previous, transaction.getStatus(),
                actor == null ? null : actor.getId(), role, transaction.getReasonCode(),
                transaction.getReason(), metadata, now));
        var details = new LinkedHashMap<>(metadata);
        details.put("transactionCode", transaction.getTransactionCode());
        details.put("referenceType", transaction.getReferenceType().name());
        details.put("referenceId", transaction.getReferenceId());
        details.put("beneficiaryUserId", transaction.getPayerId());
        details.put("eventType", eventType.name());
        details.put("actorRole", role.name());
        if (previous != null) details.put("fromStatus", previous.name());
        details.put("status", transaction.getStatus().name());
        if (transaction.getReasonCode() != null) details.put("reasonCode", transaction.getReasonCode().name());
        if (transaction.getReason() != null) details.put("reason", transaction.getReason());
        if (actor == null) {
            audit.recordSystemSuccessAt(auditType, AuditTargetType.FINANCIAL_TRANSACTION, transaction.getId(), details, now);
        } else {
            audit.recordSuccessAt(auditType, actor, AuditTargetType.FINANCIAL_TRANSACTION, transaction.getId(), details, now);
        }
        notifications.enqueue(transaction, eventType, now);
    }
}
