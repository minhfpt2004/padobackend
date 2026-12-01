package com.oneforall.padobackend.config;

import com.oneforall.padobackend.service.PostgresEnumConstraintMigrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(-10)
@ConditionalOnProperty(name = "app.migrations.enum-constraints.enabled",
        havingValue = "true", matchIfMissing = true)
public class PostgresEnumConstraintMigrationRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(
            PostgresEnumConstraintMigrationRunner.class);

    private final PostgresEnumConstraintMigrationService migrationService;

    public PostgresEnumConstraintMigrationRunner(
            PostgresEnumConstraintMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    @Override
    public void run(ApplicationArguments args) {
        PostgresEnumConstraintMigrationService.MigrationResult result =
                migrationService.migrateIfNeeded();
        if (!result.supported()) {
            log.debug("Skipped PostgreSQL enum constraint migration on {}",
                    result.databaseProduct());
        } else if (result.applied()) {
            log.info("Applied PostgreSQL enum constraint migration {}",
                    PostgresEnumConstraintMigrationService.MIGRATION_VERSION);
        } else {
            log.debug("PostgreSQL enum constraint migration {} was already applied",
                    PostgresEnumConstraintMigrationService.MIGRATION_VERSION);
        }
    }
}
