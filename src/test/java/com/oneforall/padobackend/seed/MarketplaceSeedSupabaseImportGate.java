package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.entity.TransactionType;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static com.oneforall.padobackend.seed.MembershipSeedSupabaseImportGate.openContext;
import static com.oneforall.padobackend.seed.MembershipSeedSupabaseImportGate.requiredEnv;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "pado.marketplace.supabase.import", matches = "marketplace-2026-12-v1")
class MarketplaceSeedSupabaseImportGate {
    @Test
    void importAndReconcileTheSharedMarketplaceBatch() throws Exception {
        String jdbcUrl = requiredEnv("PADO_MARKETPLACE_IMPORT_JDBC_URL");
        String dbUser = requiredEnv("PADO_MARKETPLACE_IMPORT_DB_USER");
        String dbPassword = requiredEnv("PADO_MARKETPLACE_IMPORT_DB_PASSWORD");
        String membershipChecks = new ClassPathResource("db/seed/reconcile-membership-2026-11.sql")
                .getContentAsString(StandardCharsets.UTF_8);

        try (var context = openContext(jdbcUrl, dbUser, dbPassword)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.execute((ConnectionCallback<Boolean>) connection ->
                    jdbcUrl.equals(connection.getMetaData().getURL()))).isTrue();
            assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo("postgres");
            var seed = context.getBean(MarketplaceSeedService.class);
            var users = context.getBean(UserRepository.class);
            var ledger = context.getBean(FinancialTransactionRepository.class);
            var boosts = context.getBean(BoostLedgerRepository.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

            transaction.executeWithoutResult(status -> {
                jdbc.execute("set local lock_timeout = '5s'");
                var result = seed.seedExistingBatch();
                var accounts = users.findByCanonicalEmails(MembershipSeedFixture.scenarios().stream()
                                .map(MembershipSeedFixture.Scenario::email).toList())
                        .stream().collect(toMap(User::getEmail, identity()));
                var keys = MarketplaceSeedFixture.activities().stream().map(activity ->
                        MarketplaceSeedService.orderScope(activity.number(), accounts.get(activity.buyer().email()).getId()))
                        .toList();
                var orders = ledger.findByIdempotencyKeyIn(keys);
                assertThat(orders).hasSize(25).allSatisfy(order -> assertThat(order.getType()).isEqualTo(TransactionType.ORDER_PAYMENT));
                var spends = boosts.findByOperationKeyStartingWith(MarketplaceSeedFixture.BOOST_KEY_PREFIX);
                assertThat(spends).hasSize(25).allSatisfy(spend -> {
                    assertThat(spend.getSourceType()).isEqualTo(BoostSourceType.PRODUCT_BOOST);
                    assertThat(spend.getDelta()).isEqualTo(-1);
                });
                assertThat(spends).extracting(BoostLedgerEntry::getProductId).doesNotHaveDuplicates();
                var counts = orders.stream().collect(groupingBy(FinancialTransaction::getStatus, counting()));
                BigDecimal gmv = orders.stream().filter(order -> order.getStatus() == TransactionStatus.SUCCEEDED)
                        .map(FinancialTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
                if (result.createdOrders() > 0) {
                    assertThat(result).isEqualTo(new MarketplaceSeedService.Result(25, 25, 42));
                    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(TransactionStatus.SUCCEEDED, 18L,
                            TransactionStatus.PROCESSING, 3L, TransactionStatus.PENDING, 2L, TransactionStatus.CANCELLED, 2L));
                    assertThat(jdbc.queryForObject("""
                            select count(*) from public.boost_ledger_entries b join public.products p on p.id = b.product_id
                            where b.operation_key like ? and p.listing_status = 'PUBLISHED' and p.boosted_until > now()
                            """, Long.class, MarketplaceSeedFixture.BOOST_KEY_PREFIX + "%")).isEqualTo(17L);
                }
                var failedChecks = jdbc.queryForList(membershipChecks).stream()
                        .filter(check -> !Boolean.TRUE.equals(check.get("ok"))).toList();
                assertThat(failedChecks).isEmpty();
                assertThat(seed.seedExistingBatch()).isEqualTo(new MarketplaceSeedService.Result(0, 0, 0));
                System.out.printf("Marketplace seed reconciled: %s, orderStates=%s, GMV=%s VND%n",
                        result, counts, gmv.toPlainString());
            });
            System.out.println("Shared Supabase marketplace seed transaction committed.");
        }
    }
}
