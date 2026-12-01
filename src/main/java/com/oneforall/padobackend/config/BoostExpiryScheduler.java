package com.oneforall.padobackend.config;

import com.oneforall.padobackend.service.BoostExpiryBatchService;
import com.oneforall.padobackend.service.BoostExpiryBatchService.BoostExpiryBatchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
@ConditionalOnProperty(name = "app.boost.expiry.enabled", havingValue = "true", matchIfMissing = true)
public class BoostExpiryScheduler {
    private static final Logger log = LoggerFactory.getLogger(BoostExpiryScheduler.class);

    private final BoostExpiryBatchService batchService;
    private final Clock clock;
    private final int batchSize;

    public BoostExpiryScheduler(BoostExpiryBatchService batchService, Clock clock,
                                @Value("${app.boost.expiry.batch-size:100}") int batchSize) {
        if (batchSize < 1) throw new IllegalArgumentException("Boost expiry batch size must be positive");
        this.batchService = batchService;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    @Scheduled(cron = "${app.boost.expiry.cron:0 */5 * * * *}", zone = "UTC")
    public void expireBoosts() {
        BoostExpiryBatchResult result = batchService.runBatch(clock.instant(), batchSize);
        if (result.expired() > 0) {
            log.info("Expired {} product Boosts from {} candidates",
                    result.expired(), result.candidates());
        }
    }
}
