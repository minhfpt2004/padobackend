package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.dto.ProductRequest;
import com.oneforall.padobackend.seed.MembershipSeedFixture.Scenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import static com.oneforall.padobackend.seed.MembershipSeedSupabaseImportGate.openContext;
import static com.oneforall.padobackend.seed.MembershipSeedSupabaseImportGate.requiredEnv;
import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static org.assertj.core.api.Assertions.assertThat;

/** Explicit operator entry point for the already-recorded shared marketplace batch. */
@EnabledIfSystemProperty(named = "pado.marketplace.supabase.import", matches = "marketplace-2026-12-v1")
class MarketplaceSeedSupabaseImportGate {
    @Test
    void moveTheRecordedMarketplaceProductsToHoChiMinhCity() {
        String jdbcUrl = requiredEnv("PADO_MARKETPLACE_IMPORT_JDBC_URL");
        String dbUser = requiredEnv("PADO_MARKETPLACE_IMPORT_DB_USER");
        String dbPassword = requiredEnv("PADO_MARKETPLACE_IMPORT_DB_PASSWORD");

        try (var context = openContext(jdbcUrl, dbUser, dbPassword)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.execute((ConnectionCallback<Boolean>) connection ->
                    jdbcUrl.equals(connection.getMetaData().getURL()))).isTrue();
            assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo("postgres");
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

            transaction.executeWithoutResult(status -> {
                jdbc.execute("set local lock_timeout = '5s'");
                assertThat(jdbc.queryForObject("""
                        select exists(select 1 from public.app_schema_migrations where version = ?)
                        """, Boolean.class, MarketplaceSeedService.MARKER)).isTrue();
                Snapshot before = snapshot(jdbc);
                long activeBoostedBefore = jdbc.queryForObject("""
                        select count(*) from public.boost_ledger_entries b join public.products p on p.id = b.product_id
                        where b.operation_key like ? and p.listing_status = 'PUBLISHED' and p.boosted_until > now()
                        """, Long.class, MarketplaceSeedFixture.BOOST_KEY_PREFIX + "%");
                AccountBatch accounts = accountBatch(jdbc);
                var targets = new LinkedHashMap<Long, ProductTarget>();
                var orderRows = new ArrayList<OrderRow>();

                for (var activity : MarketplaceSeedFixture.activities()) {
                    long buyerId = accounts.id(activity.buyer());
                    long sellerId = accounts.id(activity.seller());
                    OrderRow order = jdbc.queryForObject("""
                            select t.id, t.reference_id, t.buyer_id, t.seller_id, t.status, t.amount, o.product_id
                            from public.financial_transactions t
                            join public.purchase_orders o on o.id = t.reference_id
                            where t.idempotency_key = ? and t.reference_type = 'ORDER' and t.type = 'ORDER_PAYMENT'
                            """, (row, index) -> new OrderRow(row.getLong("id"), row.getLong("reference_id"),
                            row.getLong("buyer_id"), row.getLong("seller_id"), row.getString("status"),
                            row.getBigDecimal("amount"), row.getLong("product_id")),
                            MarketplaceSeedService.orderScope(activity.number(), buyerId));
                    assertThat(order).isNotNull();
                    assertThat(order.buyerId()).isEqualTo(buyerId);
                    assertThat(order.sellerId()).isEqualTo(sellerId);
                    orderRows.add(order);
                    addTarget(targets, order.productId(), sellerId, activity.listing().request());

                    BoostRow boost = jdbc.queryForObject("""
                            select user_id, product_id, source_type, delta
                            from public.boost_ledger_entries where operation_key = ?
                            """, (row, index) -> new BoostRow(row.getLong("user_id"), row.getLong("product_id"),
                            row.getString("source_type"), row.getInt("delta")),
                            MarketplaceSeedService.boostKey(activity.number()));
                    assertThat(boost).isNotNull();
                    assertThat(boost.userId()).isEqualTo(sellerId);
                    assertThat(boost.sourceType()).isEqualTo("PRODUCT_BOOST");
                    assertThat(boost.delta()).isEqualTo(-1);
                    addTarget(targets, boost.productId(), sellerId, activity.boostListing().request());
                }

                assertThat(orderRows).hasSize(25);
                assertThat(targets).hasSize(42);
                List<Long> existingProductIds = new NamedParameterJdbcTemplate(jdbc).queryForList("""
                        select id from public.products where id in (:ids)
                        """, Map.of("ids", targets.keySet()), Long.class);
                List<Long> missingProductIds = targets.keySet().stream()
                        .filter(id -> !existingProductIds.contains(id)).toList();
                assertThat(existingProductIds).hasSize(30);
                assertThat(missingProductIds).containsExactlyInAnyOrder(30L, 36L, 38L, 40L, 44L, 46L,
                        50L, 54L, 56L, 60L, 62L, 66L);
                assertThat(orderRows.stream().collect(groupingBy(OrderRow::status, counting())))
                        .containsExactlyInAnyOrderEntriesOf(Map.of(
                                "SUCCEEDED", 18L, "PROCESSING", 3L, "PENDING", 2L, "CANCELLED", 2L));
                BigDecimal gmv = orderRows.stream().filter(order -> "SUCCEEDED".equals(order.status()))
                        .map(OrderRow::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
                assertThat(gmv).isEqualByComparingTo("5130000");

                int changed = 0;
                for (ProductTarget target : targets.values().stream()
                        .filter(value -> existingProductIds.contains(value.productId())).toList()) {
                    ProductRequest request = target.request();
                    ProductState current = jdbc.queryForObject("""
                            select owner_id, seller_location, latitude, longitude
                            from public.products where id = ?
                            """, (row, index) -> new ProductState(row.getLong("owner_id"),
                            row.getString("seller_location"), row.getDouble("latitude"), row.getDouble("longitude")),
                            target.productId());
                    assertThat(current).as("product %s before location update", target.productId()).isNotNull();
                    assertThat(current.ownerId()).as("owner of product %s", target.productId())
                            .isEqualTo(target.ownerId());
                    changed += jdbc.update("""
                            update public.products
                            set seller_location = ?, latitude = ?, longitude = ?, version = version + 1
                            where id = ? and owner_id = ?
                              and (seller_location is distinct from ? or latitude is distinct from ?
                                   or longitude is distinct from ?)
                            """, request.sellerLocation(), request.latitude(), request.longitude(), target.productId(),
                            target.ownerId(), request.sellerLocation(), request.latitude(), request.longitude());
                    ProductState updated = jdbc.queryForObject("""
                            select owner_id, seller_location, latitude, longitude
                            from public.products where id = ?
                            """, (row, index) -> new ProductState(row.getLong("owner_id"),
                            row.getString("seller_location"), row.getDouble("latitude"), row.getDouble("longitude")),
                            target.productId());
                    assertThat(updated.sellerLocation()).as("location of product %s", target.productId())
                            .isEqualTo(request.sellerLocation());
                    assertThat(Math.abs(updated.latitude() - request.latitude()))
                            .as("latitude difference of product %s", target.productId()).isLessThan(0.000001);
                    assertThat(Math.abs(updated.longitude() - request.longitude()))
                            .as("longitude difference of product %s", target.productId()).isLessThan(0.000001);
                }
                jdbc.update("""
                        insert into public.app_schema_migrations(version, applied_at, summary)
                        values (?, now(), 'Moved 30 existing marketplace seed products to Ho Chi Minh City')
                        on conflict (version) do nothing
                        """, MarketplaceSeedService.LOCATION_MARKER);

                assertThat(snapshot(jdbc)).isEqualTo(before);
                assertThat(jdbc.queryForObject("""
                        select count(*) from public.boost_ledger_entries b join public.products p on p.id = b.product_id
                        where b.operation_key like ? and p.listing_status = 'PUBLISHED' and p.boosted_until > now()
                        """, Long.class, MarketplaceSeedFixture.BOOST_KEY_PREFIX + "%"))
                        .isEqualTo(activeBoostedBefore);
                System.out.printf(Locale.ROOT,
                        "Supabase marketplace locations verified: existing=%d, removed-history=%d, changed=%d, orders=%d, GMV=%s VND%n",
                        existingProductIds.size(), missingProductIds.size(), changed, orderRows.size(), gmv.toPlainString());
            });
            System.out.println("Shared Supabase marketplace location transaction committed.");
        }
    }

    private static AccountBatch accountBatch(JdbcTemplate jdbc) {
        List<Scenario> scenarios = MembershipSeedFixture.scenarios();
        List<Function<Scenario, String>> formats = List.of(
                Scenario::email, Scenario::currentEmail, Scenario::previousEmail, Scenario::legacyEmail);
        var matches = new ArrayList<AccountBatch>();
        var named = new NamedParameterJdbcTemplate(jdbc);
        for (Function<Scenario, String> format : formats) {
            List<String> emails = scenarios.stream().map(format).map(value -> value.toLowerCase(Locale.ROOT)).toList();
            Map<String, Long> ids = new LinkedHashMap<>();
            named.queryForList("select id, lower(email) as email from public.users where lower(email) in (:emails)",
                    Map.of("emails", emails)).forEach(row -> ids.put(
                            (String) row.get("email"), ((Number) row.get("id")).longValue()));
            if (ids.size() == scenarios.size()) matches.add(new AccountBatch(ids, format));
        }
        if (matches.size() != 1) {
            throw new IllegalStateException("Expected exactly one complete membership account identity format");
        }
        return matches.getFirst();
    }

    private static void addTarget(Map<Long, ProductTarget> targets, long productId, long ownerId,
                                  ProductRequest request) {
        ProductTarget target = new ProductTarget(productId, ownerId, request);
        ProductTarget previous = targets.putIfAbsent(productId, target);
        if (previous != null && !previous.equals(target)) {
            throw new IllegalStateException("Marketplace seed product has conflicting location targets: " + productId);
        }
    }

    private static Snapshot snapshot(JdbcTemplate jdbc) {
        return new Snapshot(
                jdbc.queryForObject("select count(*) from public.products", Long.class),
                jdbc.queryForObject("select count(*) from public.purchase_orders", Long.class),
                jdbc.queryForObject("select count(*) from public.financial_transactions", Long.class),
                jdbc.queryForObject("select count(*) from public.boost_ledger_entries", Long.class),
                jdbc.queryForObject("select count(*) from public.membership_payments", Long.class));
    }

    private record AccountBatch(Map<String, Long> ids, Function<Scenario, String> format) {
        long id(Scenario scenario) {
            Long id = ids.get(format.apply(scenario).toLowerCase(Locale.ROOT));
            if (id == null) throw new IllegalStateException("Marketplace seed account is missing");
            return id;
        }
    }

    private record OrderRow(long transactionId, long referenceId, long buyerId, long sellerId,
                            String status, BigDecimal amount, long productId) {}

    private record BoostRow(long userId, long productId, String sourceType, int delta) {}

    private record ProductTarget(long productId, long ownerId, ProductRequest request) {}

    private record ProductState(long ownerId, String sellerLocation, double latitude, double longitude) {}

    private record Snapshot(long products, long orders, long transactions, long boosts, long payments) {}
}
