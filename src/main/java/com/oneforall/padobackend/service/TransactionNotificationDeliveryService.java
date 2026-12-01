package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.TransactionNotification;
import com.oneforall.padobackend.entity.TransactionNotification.Kind;
import com.oneforall.padobackend.entity.TransactionPendingStage;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.TransactionNotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

@Service
public class TransactionNotificationDeliveryService {
    private static final Logger log = LoggerFactory.getLogger(TransactionNotificationDeliveryService.class);
    private final TransactionNotificationRepository notifications;
    private final FinancialTransactionRepository transactions;
    private final Clock clock;
    private final TransactionTemplate delivery;
    private final List<Reminder> reminders;

    public TransactionNotificationDeliveryService(TransactionNotificationRepository notifications,
            FinancialTransactionRepository transactions, Clock clock, PlatformTransactionManager manager,
            @Value("${app.transaction.notifications.order-reminder-minutes:60}") long orderMinutes,
            @Value("${app.transaction.notifications.payment-reminder-minutes:5}") long paymentMinutes) {
        if (orderMinutes < 1 || paymentMinutes < 1) throw new IllegalArgumentException("Reminder leads must be positive");
        this.notifications = notifications;
        this.transactions = transactions;
        this.clock = clock;
        this.delivery = new TransactionTemplate(manager);
        this.delivery.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var orderLead = Duration.ofMinutes(orderMinutes);
        reminders = List.of(
                new Reminder(TransactionStatus.PENDING, TransactionPendingStage.AWAITING_SELLER,
                        Kind.REMIND_SELLER, orderLead),
                new Reminder(TransactionStatus.PROCESSING, TransactionPendingStage.AWAITING_COMPLETION,
                        Kind.REMIND_BUYER, orderLead),
                new Reminder(TransactionStatus.PENDING, TransactionPendingStage.AWAITING_PAYMENT_CONFIRMATION,
                        Kind.REMIND_PAYER, Duration.ofMinutes(paymentMinutes)));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void deliverBatch(int batchSize) {
        var page = PageRequest.of(0, batchSize);
        for (long id : notifications.findUnpublishedIds(page)) {
            deliver(id, "notification", key -> notifications.publish(key, clock.instant()));
        }
        for (Reminder reminder : reminders) {
            Instant now = clock.instant();
            for (long id : transactions.findReminderCandidates(
                    reminder.status(), reminder.stage(), reminder.kind(), now, now.plus(reminder.lead()), page)) {
                deliver(id, "reminder for transaction", key -> remind(key, reminder));
            }
        }
    }

    private void deliver(long id, String target, Consumer<Long> operation) {
        try {
            delivery.executeWithoutResult(status -> operation.accept(id));
        } catch (RuntimeException exception) {
            // Delivery changes only this inbox. An uncommitted notice remains eligible on the next pass.
            log.warn("Could not deliver {} {}", target, id, exception);
        }
    }

    private void remind(long id, Reminder reminder) {
        var transaction = transactions.findByIdForUpdate(id).orElse(null);
        if (transaction == null || transaction.getStatus() != reminder.status()
                || transaction.getPendingStage() != reminder.stage()) return;
        Instant now = clock.instant();
        Instant deadline = transaction.getExpiresAt();
        if (deadline == null || !deadline.isAfter(now) || deadline.isAfter(now.plus(reminder.lead()))
                || notifications.existsByTransactionIdAndKind(id, reminder.kind())) return;
        long recipientId = reminder.kind() == Kind.REMIND_SELLER ? transaction.getSellerId() : transaction.getPayerId();
        notifications.save(new TransactionNotification(transaction, recipientId, reminder.kind(), now, deadline));
    }

    private record Reminder(TransactionStatus status, TransactionPendingStage stage, Kind kind, Duration lead) {}
}
