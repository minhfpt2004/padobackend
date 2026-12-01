package com.oneforall.padobackend.config;

import com.oneforall.padobackend.service.TransactionTimeoutService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.transaction.timeout.enabled", havingValue = "true", matchIfMissing = true)
public class TransactionTimeoutScheduler {
    private static final Logger log = LoggerFactory.getLogger(TransactionTimeoutScheduler.class);
    private final TransactionTimeoutService timeouts;
    private final ApplicationAvailability availability;
    private final int batchSize;

    public TransactionTimeoutScheduler(TransactionTimeoutService timeouts, ApplicationAvailability availability,
                                       @Value("${app.transaction.timeout.batch-size:100}") int batchSize) {
        if (batchSize < 1) throw new IllegalArgumentException("Transaction timeout batch size must be positive");
        this.timeouts = timeouts;
        this.availability = availability;
        this.batchSize = batchSize;
    }

    @Scheduled(cron = "${app.transaction.timeout.cron:0 * * * * *}", zone = "UTC")
    public void expireTransactions() {
        if (availability.getReadinessState() != ReadinessState.ACCEPTING_TRAFFIC) return;
        var result = timeouts.runBatch(timeouts.now(), batchSize);
        if (result.expired() > 0 || result.failed() > 0) {
            log.info("Transaction timeout batch: candidates={}, expired={}, failed={}",
                    result.candidates(), result.expired(), result.failed());
        }
    }
}
