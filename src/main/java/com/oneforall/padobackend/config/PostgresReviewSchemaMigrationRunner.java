package com.oneforall.padobackend.config;

import com.oneforall.padobackend.service.PostgresReviewSchemaMigrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(-9)
@ConditionalOnProperty(name = "app.migrations.review-schema.enabled",
        havingValue = "true", matchIfMissing = true)
public class PostgresReviewSchemaMigrationRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(
            PostgresReviewSchemaMigrationRunner.class);

    private final PostgresReviewSchemaMigrationService migrationService;

    public PostgresReviewSchemaMigrationRunner(
            PostgresReviewSchemaMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    @Override
    public void run(ApplicationArguments args) {
        PostgresReviewSchemaMigrationService.MigrationResult result =
                migrationService.migrateIfNeeded();
        if (!result.supported()) {
            log.debug("Skipped PostgreSQL review schema migration on {}",
                    result.databaseProduct());
        } else if (result.applied()) {
            log.info("Applied PostgreSQL review schema migration {} (removed legacy columns: {})",
                    PostgresReviewSchemaMigrationService.MIGRATION_VERSION,
                    result.removedColumns());
        } else {
            log.debug("PostgreSQL review schema migration {} was already applied",
                    PostgresReviewSchemaMigrationService.MIGRATION_VERSION);
        }
    }
}
