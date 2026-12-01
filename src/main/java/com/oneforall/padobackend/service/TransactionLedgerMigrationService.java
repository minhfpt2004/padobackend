package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Service
public class TransactionLedgerMigrationService {
    public static final String VERSION = "P0_07_TRANSACTION_LEDGER_V1";
    public static final String INTEGRATION_VERSION = "P0_07_TRANSACTION_DOMAIN_V1";
    public static final String NOTIFICATIONS_VERSION = "P0_07_TRANSACTION_NOTIFICATIONS_V1";
    public static final String BOOST_NOTIFICATIONS_VERSION = "P1_01_NOTIFICATION_BOOST_SOURCE_V1";
    public static final String BOOST_EXPIRY_NOTIFICATIONS_VERSION = "P1_01_NOTIFICATION_BOOST_EXPIRY_V1";
    public static final String ACTIVITY_NOTIFICATIONS_VERSION = "P1_01_NOTIFICATION_ACTIVITY_V1";
    private static final String SQL_PATH = "db/p0-07/";

    private final JdbcTemplate jdbc;
    private final PostgresEnumConstraintMigrationService enumConstraints;
    private final AuditService audit;
    private final Clock clock;
    private final Duration membershipWindow;
    private final Duration boostWindow;
    private final Duration sellerWindow;
    private final Duration completionWindow;

    public TransactionLedgerMigrationService(
            JdbcTemplate jdbc, PostgresEnumConstraintMigrationService enumConstraints,
            AuditService audit, Clock clock,
            @Value("${app.transaction.membership-payment-timeout-minutes:30}") long membershipMinutes,
            @Value("${app.transaction.boost-purchase-timeout-minutes:30}") long boostMinutes,
            @Value("${app.transaction.order-awaiting-seller-timeout-hours:24}") long sellerHours,
            @Value("${app.transaction.order-awaiting-completion-timeout-days:7}") long completionDays) {
        this.jdbc = jdbc;
        this.enumConstraints = enumConstraints;
        this.audit = audit;
        this.clock = clock;
        membershipWindow = positive(Duration.ofMinutes(membershipMinutes), "membership payment");
        boostWindow = positive(Duration.ofMinutes(boostMinutes), "Boost purchase");
        sellerWindow = positive(Duration.ofHours(sellerHours), "order awaiting seller");
        completionWindow = positive(Duration.ofDays(completionDays), "order awaiting completion");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Map<String, Object>> migrateIfNeeded() {
        String database = jdbc.execute((ConnectionCallback<String>) connection ->
                connection.getMetaData().getDatabaseProductName());
        if (!"PostgreSQL".equals(database)) {
            return Optional.empty();
        }

        lockMigration();
        if (applied(VERSION)) {
            return Optional.empty();
        }

        Instant cutover = lockSources();
        createSchema();
        enumConstraints.refreshAuditConstraints();

        var backfills = backfill(cutover);
        validateCoverage();

        var summary = new LinkedHashMap<String, Object>(jdbc.queryForMap("""
                select
                    count(*) filter (where metadata->>'reservationMismatch' = 'true') as "reservationMismatches",
                    count(*) filter (where metadata->>'classification' = 'MISSING_PLAN') as "missingPlans",
                    count(*) filter (where metadata->>'classification' = 'CURRENT_PER_USE_PLAN') as "inferredBoostPlans",
                    count(*) filter (where metadata->>'boostCreditCheck' not in ('NOT_APPLICABLE', 'OK'))
                        as "boostCreditAnomalies"
                from public.transaction_events where event_type = 'LEGACY_BACKFILLED'
                """));
        summary.putAll(backfills);
        finish(VERSION, cutover, summary);
        return Optional.of(Map.copyOf(summary));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Map<String, Object>> migrateIntegrationIfNeeded() {
        String database = jdbc.execute((ConnectionCallback<String>) connection ->
                connection.getMetaData().getDatabaseProductName());
        if (!"PostgreSQL".equals(database)) return Optional.empty();
        lockMigration();
        if (applied(INTEGRATION_VERSION)) return Optional.empty();
        if (!applied(VERSION)) throw new IllegalStateException("Transaction ledger schema migration is required");

        Instant cutover = lockSources();
        enumConstraints.refreshAuditConstraints();
        jdbc.execute("""
                alter table public.financial_transactions
                add column if not exists request_fingerprint varchar(64)
                """);
        jdbc.execute("""
                alter table public.membership_payments
                drop constraint if exists membership_payments_status_check,
                add constraint membership_payments_status_check
                    check (status in ('PENDING', 'PAID', 'CANCELLED', 'FAILED'))
                """);

        var summary = new LinkedHashMap<>(backfill(cutover));
        var sql = new NamedParameterJdbcTemplate(jdbc);
        summary.put("reconciledOrders", sql.update(readSql("reconcile-orders.sql"), deadlines(cutover)));
        summary.put("reconciledPayments", sql.update(readSql("reconcile-payments.sql"), deadlines(cutover)));
        validateCoverage();
        Long mismatches = jdbc.queryForObject("""
                select count(*) from public.financial_transactions t where
                    (t.reference_type = 'ORDER' and exists (
                        select 1 from public.purchase_orders o where o.id = t.reference_id
                        and o.status <> case t.status when 'PROCESSING' then 'CONFIRMED'
                            when 'SUCCEEDED' then 'COMPLETED' when 'FAILED' then 'CANCELLED' else t.status end
                    ))
                    or (t.reference_type = 'MEMBERSHIP_PAYMENT' and exists (
                        select 1 from public.membership_payments p where p.id = t.reference_id
                        and p.status <> case t.status when 'SUCCEEDED' then 'PAID' else t.status end
                    ))
                """, Long.class);
        if (mismatches == null || mismatches != 0) {
            throw new IllegalStateException("Transaction ledger cutover has incompatible states: " + mismatches);
        }
        finish(INTEGRATION_VERSION, cutover, summary);
        return Optional.of(Map.copyOf(summary));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean migrateNotificationsIfNeeded() {
        String database = jdbc.execute((ConnectionCallback<String>) connection ->
                connection.getMetaData().getDatabaseProductName());
        if (!"PostgreSQL".equals(database)) return false;
        lockMigration();
        if (!applied(INTEGRATION_VERSION)) throw new IllegalStateException("Transaction domain migration is required");
        boolean created = applyNotificationSchema(NOTIFICATIONS_VERSION, "notifications.sql", "Transaction inbox and delivery queue");
        boolean extended = applyNotificationSchema(BOOST_NOTIFICATIONS_VERSION, "notification-boost-source.sql",
                "Allow product Boost activity in the notification inbox");
        boolean expiry = applyNotificationSchema(BOOST_EXPIRY_NOTIFICATIONS_VERSION, "notification-boost-expiry.sql",
                "Allow product Boost expiry in the notification inbox");
        boolean activity = applyNotificationSchema(ACTIVITY_NOTIFICATIONS_VERSION, "notification-activity-source.sql",
                "Add account and marketplace activity to the inbox");
        return created || extended || expiry || activity;
    }

    private boolean applyNotificationSchema(String version, String filename, String summary) {
        if (applied(version)) return false;
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(SQL_PATH + filename));
            return null;
        });
        jdbc.update("""
                insert into public.app_schema_migrations (version, applied_at, summary) values (?, ?, ?)
                """, version, utc(clock.instant()), summary);
        return true;
    }

    private void lockMigration() {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtext(?))",
                (resultSet, row) -> Boolean.TRUE, VERSION);
    }

    private boolean applied(String version) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from public.app_schema_migrations where version = ?)
                """, Boolean.class, version));
    }

    private Instant lockSources() {
        jdbc.execute("set local time zone 'UTC'");
        jdbc.execute("set local lock_timeout = '30s'");
        jdbc.execute("lock table public.purchase_orders, public.membership_payments in share mode");
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private Map<String, Object> deadlines(Instant cutover) {
        return Map.of(
                "cutover", utc(cutover),
                "sellerDeadline", utc(cutover.plus(sellerWindow)),
                "completionDeadline", utc(cutover.plus(completionWindow)),
                "membershipDeadline", utc(cutover.plus(membershipWindow)),
                "boostDeadline", utc(cutover.plus(boostWindow)));
    }

    private Map<String, Object> backfill(Instant cutover) {
        var parameters = deadlines(cutover);
        var sql = new NamedParameterJdbcTemplate(jdbc);
        return Map.of(
                "legacyOrders", sql.update(readSql("backfill-orders.sql"), parameters),
                "legacyPayments", sql.update(readSql("backfill-payments.sql"), parameters));
    }

    private void finish(String version, Instant cutover, Map<String, Object> summary) {
        summary.put("cutoverAt", cutover.toString());
        audit.recordSystemSuccess(AuditEventType.FINANCIAL_TRANSACTION_BACKFILLED,
                AuditTargetType.SYSTEM, version, summary);
        jdbc.update("""
                insert into public.app_schema_migrations (version, applied_at, summary) values (?, ?, ?)
                """, version, utc(cutover), summary.toString());
    }

    private void createSchema() {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(SQL_PATH + "schema.sql"));
            return null;
        });
        jdbc.execute("""
                create or replace function public.reject_transaction_event_mutation() returns trigger
                language plpgsql as $$
                begin
                    raise exception 'transaction_events is append-only' using errcode = '23514';
                end;
                $$
                """);
        jdbc.execute("""
                create trigger transaction_events_append_only before update or delete
                on public.transaction_events for each row
                execute function public.reject_transaction_event_mutation()
                """);
    }

    private void validateCoverage() {
        Long missing = jdbc.queryForObject("""
                with legacy as (
                    select 'ORDER' as ref_type, id from public.purchase_orders
                    union all
                    select 'MEMBERSHIP_PAYMENT', id from public.membership_payments
                )
                select count(*) from legacy l
                left join public.financial_transactions t
                    on t.reference_type = l.ref_type and t.reference_id = l.id and t.attempt_number = 1
                where not exists (
                    select 1 from public.transaction_events e where e.transaction_id = t.id
                        and e.event_type in ('LEGACY_BACKFILLED', 'TRANSACTION_CREATED')
                )
                """, Long.class);
        if (missing == null || missing != 0) {
            throw new IllegalStateException("Transaction ledger backfill has incomplete source coverage: " + missing);
        }
    }

    private static String readSql(String file) {
        try {
            return new ClassPathResource(SQL_PATH + file).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static Duration positive(Duration duration, String stage) {
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("Transaction timeout must be positive for " + stage);
        }
        return duration;
    }

    private static OffsetDateTime utc(Instant timestamp) {
        return timestamp.atOffset(ZoneOffset.UTC);
    }
}
