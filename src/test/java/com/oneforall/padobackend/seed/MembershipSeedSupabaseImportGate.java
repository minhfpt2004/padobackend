package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.PadobackendApplication;
import com.oneforall.padobackend.config.MembershipPlanInitializer;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.MembershipPlanRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.TransactionLedgerMigrationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Explicit operator entry point. Excluded from the normal test suite and application build. */
@EnabledIfSystemProperty(named = "pado.membership.supabase.import", matches = "membership-2026-11-v1")
class MembershipSeedSupabaseImportGate {
    @Test
    void migrateImportAndReconcileTheApprovedBatch() throws Exception {
        String jdbcUrl = requiredEnv("PADO_MEMBERSHIP_IMPORT_JDBC_URL");
        String dbUser = requiredEnv("PADO_MEMBERSHIP_IMPORT_DB_USER");
        String dbPassword = requiredEnv("PADO_MEMBERSHIP_IMPORT_DB_PASSWORD");
        String sql = new ClassPathResource("db/seed/reconcile-membership-2026-11.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        validateTarget(jdbcUrl, dbUser);

        try (var context = openContext(jdbcUrl, dbUser, dbPassword)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            var actualUrl = jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getURL());
            if (!jdbcUrl.equals(actualUrl)) throw new IllegalStateException("Actual datasource differs from the approved URL");
            assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo("postgres");
            var plans = context.getBean(MembershipPlanRepository.class);
            var users = context.getBean(UserRepository.class);
            var payments = context.getBean(MembershipPaymentRepository.class);
            var migrations = context.getBean(AppSchemaMigrationRepository.class);
            var ledgerMigration = context.getBean(TransactionLedgerMigrationService.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

            transaction.executeWithoutResult(status -> {
                jdbc.execute("set local lock_timeout = '5s'");
                jdbc.execute("lock table public.purchase_orders, public.membership_payments in share mode");
                LegacyState before = legacyState(jdbc);
                jdbc.execute("alter table public.users add column if not exists display_name varchar(100)");
                jdbc.execute("alter table public.users add column if not exists customer_code varchar(20)");
                jdbc.execute("alter table public.users add column if not exists username varchar(100)");
                jdbc.execute("alter table public.pending_registrations add column if not exists display_name varchar(100)");
                jdbc.execute("alter table public.membership_payments add column if not exists boost_quota_snapshot integer");
                jdbc.update("""
                        update public.membership_payments p set boost_quota_snapshot = plan.boost_quota
                        from public.membership_plans plan
                        where p.plan_code = plan.code and p.status = 'PENDING' and p.boost_quota_snapshot is null
                        """);
                ledgerMigration.migrateIfNeeded();
                ledgerMigration.migrateIntegrationIfNeeded();
                ledgerMigration.migrateNotificationsIfNeeded();
                new MembershipPlanInitializer(plans, users, payments, migrations, jdbc).run(null);
                plans.flush();
                assertCatalog(jdbc);
                assertThat(legacyState(jdbc)).isEqualTo(before);
            });
            System.out.println("Approved catalog and ledger migration committed. Existing order and payment snapshots match.");

            var result = transaction.execute(status -> {
                jdbc.execute("set local lock_timeout = '5s'");
                TableCounts before = tableCounts(jdbc);
                AccountRefresh imported = refreshApprovedAccounts(jdbc);
                jdbc.execute("create unique index if not exists uk_users_customer_code on public.users(customer_code)");
                jdbc.execute("create unique index if not exists uk_users_username on public.users(username)");
                jdbc.update("""
                        insert into public.app_schema_migrations(version, applied_at, summary)
                        values (?, now(), 'Refreshed 80 membership account profiles from the approved workbook')
                        on conflict (version) do nothing
                        """, MembershipAccountSeedService.PROFILE_REFRESH_MARKER);
                var checks = jdbc.query(sql, (row, index) -> new Check(row.getString("check_name"), row.getBoolean("ok")));
                assertThat(checks).hasSize(23).filteredOn(check -> !check.ok()).isEmpty();
                assertThat(tableCounts(jdbc)).isEqualTo(before);
                return imported;
            });
            System.out.println("Supabase batch committed and reconciled: " + result);
        }
    }

    private static AccountRefresh refreshApprovedAccounts(JdbcTemplate jdbc) {
        List<MembershipSeedFixture.Scenario> scenarios = MembershipSeedFixture.scenarios();
        assertThat(jdbc.queryForObject("""
                select count(*) from public.app_schema_migrations where version in (?, ?)
                """, Integer.class, MembershipAccountSeedService.ACCOUNTS_MARKER,
                MembershipTransactionSeedService.PAYMENTS_MARKER)).isEqualTo(2);

        Map<String, AccountRow> source = accountRows(jdbc, scenarios, MembershipSeedFixture.Scenario::currentEmail);
        Map<String, AccountRow> approved = accountRows(jdbc, scenarios, MembershipSeedFixture.Scenario::email);
        boolean requiresRefresh;
        Map<String, AccountRow> selected;
        Function<MembershipSeedFixture.Scenario, String> selectedEmail;
        if (approved.size() == scenarios.size()) {
            requiresRefresh = false;
            selected = approved;
            selectedEmail = MembershipSeedFixture.Scenario::email;
        } else if (source.size() == scenarios.size()) {
            requiresRefresh = true;
            selected = source;
            selectedEmail = MembershipSeedFixture.Scenario::currentEmail;
        } else {
            throw new IllegalStateException("Expected one complete source or approved account batch");
        }

        Set<Long> batchIds = selected.values().stream().map(AccountRow::id).collect(Collectors.toSet());
        assertThat(batchIds).hasSize(scenarios.size());
        assertThat(approved.values()).allSatisfy(row -> assertThat(batchIds).contains(row.id()));
        for (MembershipSeedFixture.Scenario scenario : scenarios) {
            AccountRow account = selected.get(selectedEmail.apply(scenario).toLowerCase(Locale.ROOT));
            assertThat(account).as("account %s", selectedEmail.apply(scenario)).isNotNull();
            assertThat(account.role()).isEqualTo("USER");
        }

        var named = new NamedParameterJdbcTemplate(jdbc);
        List<String> paymentCodes = java.util.stream.IntStream.range(0, scenarios.size())
                .mapToObj(MembershipTransactionSeedService::paymentCode).toList();
        Map<String, PaymentRow> paymentRows = new LinkedHashMap<>();
        named.query("""
                select payment_code, user_id, user_email from public.membership_payments
                where payment_code in (:codes)
                """, Map.of("codes", paymentCodes), row -> {
            PaymentRow value = new PaymentRow(row.getLong("user_id"), row.getString("user_email"));
            if (paymentRows.put(row.getString("payment_code"), value) != null) {
                throw new IllegalStateException("Duplicate membership seed payment code");
            }
        });
        assertThat(paymentRows).hasSize(scenarios.size());

        for (int index = 0; index < scenarios.size(); index++) {
            var scenario = scenarios.get(index);
            AccountRow account = selected.get(selectedEmail.apply(scenario).toLowerCase(Locale.ROOT));
            PaymentRow payment = paymentRows.get(MembershipTransactionSeedService.paymentCode(index));
            assertThat(payment).as("payment %s", MembershipTransactionSeedService.paymentCode(index)).isNotNull();
            assertThat(payment.userId()).isEqualTo(account.id());
            assertThat(payment.userEmail()).isEqualToIgnoringCase(selectedEmail.apply(scenario));
        }

        if (requiresRefresh) {
            for (AccountRow account : selected.values()) {
                assertThat(jdbc.update("update public.users set email = ? where id = ? and lower(email) = lower(?)",
                        "seed-refresh-" + account.id() + "@" + MembershipSeedFixture.BATCH_ID + ".invalid",
                        account.id(), account.email())).isEqualTo(1);
            }
            for (int index = 0; index < scenarios.size(); index++) {
                var scenario = scenarios.get(index);
                AccountRow account = selected.get(scenario.currentEmail().toLowerCase(Locale.ROOT));
                assertThat(jdbc.update("""
                        update public.users
                        set email = ?, display_name = ?, customer_code = ?, username = ?, location_label = ?, updated_at = now()
                        where id = ?
                        """, scenario.email(), scenario.displayName(), scenario.customerCode(), scenario.username(),
                        scenario.locationLabel(), account.id())).isEqualTo(1);
                assertThat(jdbc.update("""
                        update public.membership_payments set user_email = ?
                        where payment_code = ? and user_id = ?
                        """, scenario.email(), MembershipTransactionSeedService.paymentCode(index), account.id()))
                        .isEqualTo(1);
            }
        }

        Map<String, AccountRow> verified = accountRows(jdbc, scenarios, MembershipSeedFixture.Scenario::email);
        assertThat(verified).hasSize(scenarios.size());
        for (int index = 0; index < scenarios.size(); index++) {
            var scenario = scenarios.get(index);
            AccountRow account = verified.get(scenario.email().toLowerCase(Locale.ROOT));
            assertThat(account.displayName()).isEqualTo(scenario.displayName());
            assertThat(account.customerCode()).isEqualTo(scenario.customerCode());
            assertThat(account.username()).isEqualTo(scenario.username());
            assertThat(account.locationLabel()).isEqualTo(scenario.locationLabel());
            PaymentRow payment = paymentRows.get(MembershipTransactionSeedService.paymentCode(index));
            assertThat(jdbc.queryForObject("""
                    select user_email from public.membership_payments where payment_code = ? and user_id = ?
                    """, String.class, MembershipTransactionSeedService.paymentCode(index), payment.userId()))
                    .isEqualTo(scenario.email());
        }
        return new AccountRefresh(requiresRefresh ? scenarios.size() : 0, scenarios.size());
    }

    private static Map<String, AccountRow> accountRows(JdbcTemplate jdbc,
                                                        List<MembershipSeedFixture.Scenario> scenarios,
                                                        Function<MembershipSeedFixture.Scenario, String> format) {
        List<String> emails = scenarios.stream().map(format).map(value -> value.toLowerCase(Locale.ROOT)).toList();
        Map<String, AccountRow> result = new LinkedHashMap<>();
        new NamedParameterJdbcTemplate(jdbc).query("""
                select id, email, role, moderation_status, display_name,
                       customer_code, username, location_label
                from public.users where lower(email) in (:emails)
                """, Map.of("emails", emails), row -> {
            AccountRow value = new AccountRow(row.getLong("id"), row.getString("email"),
                    row.getString("role"), row.getString("moderation_status"),
                    row.getString("display_name"), row.getString("customer_code"), row.getString("username"),
                    row.getString("location_label"));
            if (result.put(value.email().toLowerCase(Locale.ROOT), value) != null) {
                throw new IllegalStateException("Duplicate canonical membership seed email");
            }
        });
        return result;
    }

    private static TableCounts tableCounts(JdbcTemplate jdbc) {
        return new TableCounts(
                jdbc.queryForObject("select count(*) from public.users", Long.class),
                jdbc.queryForObject("select count(*) from public.membership_payments", Long.class),
                jdbc.queryForObject("select count(*) from public.financial_transactions", Long.class),
                jdbc.queryForObject("select count(*) from public.boost_ledger_entries", Long.class),
                jdbc.queryForObject("select count(*) from public.products", Long.class),
                jdbc.queryForObject("select count(*) from public.purchase_orders", Long.class));
    }

    private static LegacyState legacyState(JdbcTemplate jdbc) {
        List<String> payments = jdbc.queryForList("""
                select (to_jsonb(p) - 'boost_quota_snapshot')::text
                from public.membership_payments p where payment_code not like 'PADOSEED202611V1%' order by id
                """, String.class);
        List<String> orders = jdbc.queryForList("""
                select to_jsonb(o)::text from public.purchase_orders o order by id
                """, String.class);
        return new LegacyState(payments, orders);
    }

    private static void assertCatalog(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForList("""
                select code || ':' || price::integer || ':' || boost_quota
                from public.membership_plans where code in ('BOOST', 'FREE', 'PLUS', 'PRO')
                order by code
                """, String.class)).containsExactly("BOOST:9000:1", "FREE:0:0", "PLUS:39000:5", "PRO:99000:15");
    }

    static ConfigurableApplicationContext openContext(String jdbcUrl, String dbUser, String dbPassword) {
        validateTarget(jdbcUrl, dbUser);
        return new SpringApplicationBuilder(PadobackendApplication.class, ImportConfiguration.class)
                .run("--server.port=0", "--server.address=127.0.0.1", "--spring.profiles.active=demo",
                        "--spring.config.import=optional:classpath:membership-import-no-external-env.properties",
                        "--spring.datasource.url=" + jdbcUrl, "--spring.datasource.username=" + dbUser,
                        "--spring.datasource.password=" + dbPassword, "--spring.datasource.driver-class-name=org.postgresql.Driver",
                        "--spring.datasource.hikari.maximum-pool-size=3", "--spring.jpa.hibernate.ddl-auto=none",
                        "--app.jwt.secret=" + UUID.randomUUID() + UUID.randomUUID(),
                        "--app.seed.enabled=false", "--app.membership-seed.enabled=false", "--app.marketplace-seed.enabled=false",
                        "--app.migrations.enum-constraints.enabled=false", "--app.migrations.review-schema.enabled=false",
                        "--app.migrations.product-lifecycle.enabled=false", "--app.migrations.boost-ledger.enabled=false",
                        "--app.migrations.transaction-ledger.enabled=false", "--app.admin.email=", "--app.admin.password=",
                        "--app.payment.mock-enabled=false", "--app.auth.otp.fixed-code=", "--app.auth.otp.expose-code=false",
                        "--app.audit.retention.enabled=false", "--app.boost.expiry.enabled=false",
                        "--app.transaction.notifications.enabled=false", "--app.transaction.timeout.enabled=false",
                        "--springdoc.api-docs.enabled=false", "--springdoc.swagger-ui.enabled=false",
                        "--debug=false", "--logging.level.root=WARN");
    }

    static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + name);
        return value;
    }

    private static void validateTarget(String jdbcUrl, String username) {
        if (!jdbcUrl.startsWith("jdbc:postgresql://")) throw new IllegalArgumentException("Expected PostgreSQL");
        URI uri = URI.create(jdbcUrl.substring("jdbc:".length()));
        if (uri.getHost() == null || !uri.getHost().endsWith(".pooler.supabase.com") || !"/postgres".equals(uri.getPath())
                || !"sslmode=require".equals(uri.getQuery()) || !username.matches("postgres\\.[a-z0-9]+")) {
            throw new IllegalArgumentException("Expected the approved Supabase session pooler with SSL");
        }
    }

    private record LegacyState(List<String> payments, List<String> orders) {}

    private record AccountRow(long id, String email, String role, String moderationStatus,
                              String displayName, String customerCode, String username, String locationLabel) {}

    private record PaymentRow(long userId, String userEmail) {}

    private record AccountRefresh(int changedAccounts, int verifiedAccounts) {}

    private record TableCounts(long users, long payments, long transactions, long boosts, long products, long orders) {}

    private record Check(String name, boolean ok) {}

    @TestConfiguration(proxyBeanMethods = false)
    static class ImportConfiguration {
        @Bean
        static BeanFactoryPostProcessor disableUnrelatedStartupRunners() {
            return factory -> {
                var definitions = (BeanDefinitionRegistry) factory;
                for (String name : List.of("membershipPlanInitializer", "orderProductStateReconciler", "adminInitializer")) {
                    if (definitions.containsBeanDefinition(name)) definitions.removeBeanDefinition(name);
                }
            };
        }
    }
}
