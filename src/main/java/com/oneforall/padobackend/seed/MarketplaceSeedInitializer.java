package com.oneforall.padobackend.seed;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(41)
@ConditionalOnProperty(name = "app.marketplace-seed.enabled", havingValue = "true")
public class MarketplaceSeedInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(MarketplaceSeedInitializer.class);
    private final MarketplaceSeedService seed;

    public MarketplaceSeedInitializer(MarketplaceSeedService seed) {
        this.seed = seed;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        log.info("Marketplace seed {}: {}", MarketplaceSeedFixture.BATCH_ID, seed.seed());
    }
}
