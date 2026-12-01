package com.oneforall.padobackend.config;

import com.oneforall.padobackend.service.BoostOpeningBalanceMigrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(20)
@ConditionalOnProperty(name = "app.migrations.boost-ledger.enabled",
        havingValue = "true", matchIfMissing = true)
public class BoostOpeningBalanceMigrationRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(
            BoostOpeningBalanceMigrationRunner.class);

    private final BoostOpeningBalanceMigrationService migrationService;

    public BoostOpeningBalanceMigrationRunner(
            BoostOpeningBalanceMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    @Override
    public void run(ApplicationArguments args) {
        BoostOpeningBalanceMigrationService.MigrationResult result =
                migrationService.migrateIfNeeded();
        if (result.applied()) {
            log.info("Applied Boost opening-balance migration to {} users, total balance={}, skipped={}",
                    result.migratedUserCount(), result.totalOpeningBalance(),
                    result.skippedUserCount());
        } else {
            log.debug("Boost opening-balance migration {} was already applied",
                    BoostOpeningBalanceMigrationService.MIGRATION_VERSION);
        }
    }
}
