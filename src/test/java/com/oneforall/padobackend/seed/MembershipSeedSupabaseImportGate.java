package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.PadobackendApplication;
import com.oneforall.padobackend.config.MembershipPlanInitializer;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.MembershipPlanRepository;
import com.oneforall.padobackend.repository.TransactionEventRepository;
import com.oneforall.padobackend.repository.TransactionNotificationRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.AuditService;
import com.oneforall.padobackend.service.MembershipPaymentService;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Explicit operator entry point. Excluded from the normal test suite and application build. */
@EnabledIfSystemProperty(named = "pado.membership.supabase.import", matches = "membership-2026-11-v1")
class MembershipSeedSupabaseImportGate {
    @Test
    void migrateImportAndReconcileTheApprovedBatch() throws Exception {
        String jdbcUrl = requiredEnv("PADO_MEMBERSHIP_IMPORT_JDBC_URL");
        String dbUser = requiredEnv("PADO_MEMBERSHIP_IMPORT_DB_USER");
        String dbPassword = requiredEnv("PADO_MEMBERSHIP_IMPORT_DB_PASSWORD");
        String seedPassword = requiredEnv("PADO_MEMBERSHIP_IMPORT_SEED_PASSWORD");
        String sql = new ClassPathResource("db/seed/reconcile-membership-2026-11.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        validateTarget(jdbcUrl, dbUser);
        if (seedPassword.length() < 12 || seedPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("Invalid membership seed password length");
        }

        try (var context = openContext(jdbcUrl, dbUser, dbPassword)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            var actualUrl = jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getURL());
            if (!jdbcUrl.equals(actualUrl)) throw new IllegalStateException("Actual datasource differs from the approved URL");
            assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo("postgres");
            var plans = context.getBean(MembershipPlanRepository.class);
            var users = context.getBean(UserRepository.class);
            var payments = context.getBean(MembershipPaymentRepository.class);
            var migrations = context.getBean(AppSchemaMigrationRepository.class);
            var clock = context.getBean(Clock.class);
            var ledgerMigration = context.getBean(TransactionLedgerMigrationService.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

            transaction.executeWithoutResult(status -> {
                jdbc.execute("set local lock_timeout = '5s'");
                jdbc.execute("lock table public.purchase_orders, public.membership_payments in share mode");
                LegacyState before = legacyState(jdbc);
                jdbc.execute("alter table public.users add column if not exists display_name varchar(100)");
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

            var accounts = new MembershipAccountSeedService(context.getEnvironment(), jdbc, plans, users,
                    context.getBean(BoostLedgerRepository.class), payments, migrations, context.getBean(PasswordEncoder.class), clock) {
                @Override
                boolean isAllowedDatabase(String connectedUrl) {
                    return jdbcUrl.equals(connectedUrl);
                }
            };
            var seed = new MembershipTransactionSeedService(accounts, users, plans, payments,
                    context.getBean(FinancialTransactionRepository.class), context.getBean(TransactionEventRepository.class),
                    context.getBean(BoostLedgerRepository.class), context.getBean(TransactionNotificationRepository.class),
                    migrations, context.getBean(MembershipPaymentService.class), context.getBean(AuditService.class), clock);

            var result = transaction.execute(status -> {
                jdbc.execute("set local lock_timeout = '5s'");
                var imported = seed.seed(seedPassword);
                payments.flush();
                var checks = jdbc.query(sql, (row, index) -> new Check(row.getString("check_name"), row.getBoolean("ok")));
                assertThat(checks).hasSize(23).filteredOn(check -> !check.ok()).isEmpty();
                return imported;
            });
            System.out.println("Supabase batch committed and reconciled: " + result);
        }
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
