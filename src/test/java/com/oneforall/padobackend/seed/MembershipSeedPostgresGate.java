package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.PadobackendApplication;
import com.oneforall.padobackend.config.TransactionLedgerSchemaFilterProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in check for a dedicated, pre-created PostgreSQL database on loopback. */
@EnabledIfSystemProperty(named = "pado.membership.seed.postgres.port", matches = "[0-9]{1,5}")
class MembershipSeedPostgresGate {
    private static final String DATABASE = "pado_membership_seed_phase6";

    @Test
    void reconcilesStartupSeedAndIdempotentReplayOnPostgres() throws Exception {
        int port = Integer.getInteger("pado.membership.seed.postgres.port");
        String password = MembershipAccountSeedIntegrationTests.PASSWORD;
        String sql = new ClassPathResource("db/seed/reconcile-membership-2026-11.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        try (var context = new SpringApplicationBuilder(PadobackendApplication.class)
                .run("--server.port=0", "--spring.profiles.active=demo",
                        "--spring.config.import=optional:classpath:phase6-no-external-env.properties",
                        "--spring.datasource.url=jdbc:postgresql://127.0.0.1:" + port + "/" + DATABASE,
                        "--spring.datasource.username=pado",
                        "--spring.datasource.password=" + System.getProperty("pado.membership.seed.postgres.password", ""),
                        "--spring.datasource.driver-class-name=org.postgresql.Driver",
                        "--spring.jpa.hibernate.ddl-auto=update",
                        "--spring.jpa.properties.hibernate.hbm2ddl.schema_filter_provider="
                                + TransactionLedgerSchemaFilterProvider.class.getName(),
                        "--app.migrations.transaction-ledger.enabled=true", "--app.seed.enabled=false",
                        "--app.membership-seed.enabled=true", "--app.membership-seed.password=" + password,
                        "--app.payment.mock-enabled=false", "--app.admin.email=", "--app.admin.password=",
                        "--app.audit.retention.enabled=false", "--app.boost.expiry.enabled=false",
                        "--app.transaction.notifications.enabled=false", "--app.transaction.timeout.enabled=false",
                        "--debug=false", "--logging.level.root=WARN")) {
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo(DATABASE);
            List<Check> initial = checks(jdbc, sql);
            assertThat(initial).isNotEmpty().filteredOn(check -> !check.ok()).isEmpty();

            var seed = context.getBean(MembershipTransactionSeedService.class);
            assertThat(seed.seed(password))
                    .isEqualTo(new MembershipTransactionSeedService.Result(0, 80, 0, 80, 2_220_000));
            assertThat(checks(jdbc, sql)).isEqualTo(initial);

            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            transaction.executeWithoutResult(status -> {
                status.setRollbackOnly();
                assertThat(jdbc.update("""
                        update financial_transactions set amount = amount + 1
                        where id = (select min(id) from financial_transactions where idempotency_key like ?)
                        """, MembershipTransactionSeedService.PAYMENT_KEY_PREFIX + "%")).isEqualTo(1);
                assertThat(checks(jdbc, sql)).anySatisfy(check -> {
                    assertThat(check.name()).isEqualTo("mismatch.payment_or_ledger");
                    assertThat(check.actual()).isEqualByComparingTo("1");
                    assertThat(check.ok()).isFalse();
                });
            });
            assertThat(checks(jdbc, sql)).isEqualTo(initial);
        }
    }

    private static List<Check> checks(JdbcTemplate jdbc, String sql) {
        return jdbc.query(sql, (row, index) -> new Check(row.getString("check_name"),
                row.getBigDecimal("expected"), row.getBigDecimal("actual"), row.getBoolean("ok")));
    }

    private record Check(String name, BigDecimal expected, BigDecimal actual, boolean ok) {}
}
