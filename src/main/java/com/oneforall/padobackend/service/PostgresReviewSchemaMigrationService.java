package com.oneforall.padobackend.service;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class PostgresReviewSchemaMigrationService {
    public static final String MIGRATION_VERSION = "P0_05_REVIEW_SCHEMA_V1";
    private static final String SUMMARY = "Remove legacy rental-review columns and normalize PADO review timestamps";
    private static final List<String> LEGACY_COLUMNS = List.of(
            "costume_id", "rental_order_detail_id", "user_id", "comment", "status");

    private final JdbcTemplate jdbc;

    public PostgresReviewSchemaMigrationService(JdbcTemplate jdbc) {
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

        Set<String> existingColumns = new HashSet<>(jdbc.queryForList("""
                select column_name
                from information_schema.columns
                where table_schema = 'public' and table_name = 'reviews'
                """, String.class));
        List<String> legacyColumns = LEGACY_COLUMNS.stream()
                .filter(existingColumns::contains)
                .toList();

        if (!legacyColumns.isEmpty()) {
            Long reviewCount = jdbc.queryForObject(
                    "select count(*) from public.reviews", Long.class);
            if (reviewCount != null && reviewCount > 0) {
                throw new IllegalStateException(
                        "Cannot remove legacy review columns because public.reviews contains "
                                + reviewCount + " row(s): " + String.join(", ", legacyColumns));
            }
            legacyColumns.forEach(column -> jdbc.execute(
                    "alter table public.reviews drop column if exists " + column));
        }

        normalizeTimestampColumn("created_at");
        normalizeTimestampColumn("updated_at");
        jdbc.execute("alter table public.reviews alter column updated_at set not null");

        jdbc.update("""
                insert into public.app_schema_migrations (version, summary, applied_at)
                values (?, ?, current_timestamp)
                on conflict (version) do nothing
                """, MIGRATION_VERSION, SUMMARY);
        return MigrationResult.applied(databaseProduct, legacyColumns);
    }

    private boolean alreadyApplied() {
        Integer count = jdbc.queryForObject("""
                select count(*) from public.app_schema_migrations where version = ?
                """, Integer.class, MIGRATION_VERSION);
        return count != null && count > 0;
    }

    private void normalizeTimestampColumn(String column) {
        List<String> types = jdbc.queryForList("""
                select data_type
                from information_schema.columns
                where table_schema = 'public' and table_name = 'reviews' and column_name = ?
                """, String.class, column);
        if (types.size() == 1 && "timestamp without time zone".equalsIgnoreCase(types.getFirst())) {
            jdbc.execute("alter table public.reviews alter column " + column
                    + " type timestamp with time zone using " + column + " at time zone 'UTC'");
        }
    }

    public record MigrationResult(boolean supported, boolean applied, String databaseProduct,
                                  List<String> removedColumns) {
        static MigrationResult unsupported(String databaseProduct) {
            return new MigrationResult(false, false, databaseProduct, List.of());
        }

        static MigrationResult skipped(String databaseProduct) {
            return new MigrationResult(true, false, databaseProduct, List.of());
        }

        static MigrationResult applied(String databaseProduct, List<String> removedColumns) {
            return new MigrationResult(true, true, databaseProduct, List.copyOf(removedColumns));
        }
    }
}
