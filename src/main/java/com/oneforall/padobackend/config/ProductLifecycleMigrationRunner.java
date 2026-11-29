package com.oneforall.padobackend.config;

import com.oneforall.padobackend.service.ProductLifecycleMigrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(10)
@ConditionalOnProperty(name = "app.migrations.product-lifecycle.enabled",
        havingValue = "true", matchIfMissing = true)
public class ProductLifecycleMigrationRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ProductLifecycleMigrationRunner.class);

    private final ProductLifecycleMigrationService migrationService;

    public ProductLifecycleMigrationRunner(ProductLifecycleMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    @Override
    public void run(ApplicationArguments args) {
        ProductLifecycleMigrationService.MigrationResult result = migrationService.migrateIfNeeded();
        if (result.applied()) {
            log.info("Applied product lifecycle migration to {} products: listing={}, moderation={}",
                    result.productCount(), result.listingCounts(), result.moderationCounts());
        } else {
            log.debug("Product lifecycle migration {} was already applied",
                    ProductLifecycleMigrationService.MIGRATION_VERSION);
        }
    }
}
