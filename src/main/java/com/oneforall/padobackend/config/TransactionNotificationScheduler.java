package com.oneforall.padobackend.config;

import com.oneforall.padobackend.service.TransactionNotificationDeliveryService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.transaction.notifications.enabled", havingValue = "true", matchIfMissing = true)
public class TransactionNotificationScheduler {
    private final TransactionNotificationDeliveryService delivery;
    private final ApplicationAvailability availability;
    private final int batchSize;

    public TransactionNotificationScheduler(TransactionNotificationDeliveryService delivery,
            ApplicationAvailability availability,
            @Value("${app.transaction.notifications.batch-size:100}") int batchSize) {
        if (batchSize < 1) throw new IllegalArgumentException("Notification batch size must be positive");
        this.delivery = delivery;
        this.availability = availability;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${app.transaction.notifications.delay-ms:15000}")
    public void deliverNotifications() {
        if (availability.getReadinessState() == ReadinessState.ACCEPTING_TRAFFIC) delivery.deliverBatch(batchSize);
    }
}
