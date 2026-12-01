package com.oneforall.padobackend.config;

import com.oneforall.padobackend.service.TransactionLedgerMigrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(30)
@ConditionalOnProperty(name = "app.migrations.transaction-ledger.enabled",
        havingValue = "true", matchIfMissing = true)
public class TransactionLedgerMigrationRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(TransactionLedgerMigrationRunner.class);
    private final TransactionLedgerMigrationService migration;

    public TransactionLedgerMigrationRunner(TransactionLedgerMigrationService migration) {
        this.migration = migration;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        migration.migrateIfNeeded().ifPresent(summary ->
                log.info("Applied {}: {}", TransactionLedgerMigrationService.VERSION, summary));
        migration.migrateIntegrationIfNeeded().ifPresent(summary ->
                log.info("Applied {}: {}", TransactionLedgerMigrationService.INTEGRATION_VERSION, summary));
        if (migration.migrateNotificationsIfNeeded()) {
            log.info("Applied transaction inbox schema migrations");
        }
    }
}
