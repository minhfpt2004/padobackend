package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.AuditCategory;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.ReportResolutionAction;
import com.oneforall.padobackend.entity.ReportTargetType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.stream.Collectors;

@Service
public class PostgresEnumConstraintMigrationService {
    public static final String MIGRATION_VERSION = "P0_ADMIN_MANAGEMENT_ENUM_CHECKS_V2";
    private static final String SUMMARY = "Refresh audit/report enum CHECK constraints for "
            + "listing, favorites, reviews, moderation, Boost and admin management";

    private final JdbcTemplate jdbc;

    public PostgresEnumConstraintMigrationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public MigrationResult migrateIfNeeded() {
        String databaseProduct = jdbc.execute((ConnectionCallback<String>) connection ->
                connection.getMetaData().getDatabaseProductName());
        if (!"PostgreSQL".equalsIgnoreCase(databaseProduct)) {
            return MigrationResult.unsupported(databaseProduct);
        }

        jdbc.queryForObject("select pg_advisory_xact_lock(hashtext(?))",
                (resultSet, rowNumber) -> Boolean.TRUE, MIGRATION_VERSION);
        if (alreadyApplied()) return MigrationResult.skipped(databaseProduct);

        refreshAuditConstraints();
        replaceConstraint("reports", "reports_target_type_check",
                "target_type", ReportTargetType.class);
        replaceConstraint("reports", "reports_resolution_action_check",
                "resolution_action", ReportResolutionAction.class);

        jdbc.update("""
                insert into public.app_schema_migrations (version, summary, applied_at)
                values (?, ?, current_timestamp)
                on conflict (version) do nothing
                """, MIGRATION_VERSION, SUMMARY);
        return MigrationResult.applied(databaseProduct);
    }

    private boolean alreadyApplied() {
        Integer count = jdbc.queryForObject("""
                select count(*) from public.app_schema_migrations where version = ?
                """, Integer.class, MIGRATION_VERSION);
        return count != null && count > 0;
    }

    void refreshAuditConstraints() {
        replaceConstraint("audit_events", "audit_events_category_check",
                "category", AuditCategory.class);
        replaceConstraint("audit_events", "audit_events_event_type_check",
                "event_type", AuditEventType.class);
        replaceConstraint("audit_events", "audit_events_target_type_check",
                "target_type", AuditTargetType.class);
    }

    private <E extends Enum<E>> void replaceConstraint(String table, String constraint,
                                                        String column, Class<E> enumType) {
        jdbc.execute("alter table public." + table
                + " drop constraint if exists " + constraint);
        jdbc.execute("alter table public." + table
                + " add constraint " + constraint
                + " check (" + column + " in (" + enumValues(enumType) + ")) not valid");
        jdbc.execute("alter table public." + table
                + " validate constraint " + constraint);
    }

    private <E extends Enum<E>> String enumValues(Class<E> enumType) {
        return Arrays.stream(enumType.getEnumConstants())
                .map(value -> "'" + value.name() + "'")
                .collect(Collectors.joining(", "));
    }

    public record MigrationResult(boolean supported, boolean applied, String databaseProduct) {
        static MigrationResult unsupported(String databaseProduct) {
            return new MigrationResult(false, false, databaseProduct);
        }

        static MigrationResult skipped(String databaseProduct) {
            return new MigrationResult(true, false, databaseProduct);
        }

        static MigrationResult applied(String databaseProduct) {
            return new MigrationResult(true, true, databaseProduct);
        }
    }
}
