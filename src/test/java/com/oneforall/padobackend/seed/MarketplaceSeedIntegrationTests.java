package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.TransactionEventRepository;
import com.oneforall.padobackend.repository.TransactionNotificationRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.OrderService;
import com.oneforall.padobackend.service.ProductBoostService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:pado-marketplace-seed;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.membership-seed.enabled=true",
        "app.membership-seed.password=" + MembershipAccountSeedIntegrationTests.PASSWORD,
        "app.marketplace-seed.enabled=true",
        "app.migrations.seed-product-photos.enabled=true"
})
@ActiveProfiles("demo")
class MarketplaceSeedIntegrationTests {
    @Autowired MarketplaceSeedService seed;
    @Autowired MembershipTransactionSeedService membershipSeed;
    @Autowired UserRepository users;
    @Autowired ProductRepository products;
    @Autowired OrderRepository orders;
    @Autowired OrderService orderService;
    @Autowired ProductBoostService productBoost;
    @Autowired FinancialTransactionRepository ledger;
    @Autowired BoostLedgerRepository boosts;
    @Autowired TransactionEventRepository events;
    @Autowired TransactionNotificationRepository notifications;
    @Autowired AppSchemaMigrationRepository migrations;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired SeedProductPhotoMigration photoMigration;

    @Test
    @Transactional
    void writesOrdersAndSpendsExistingCreditsThroughTheNormalFlows() {
        assertThat(orders.count()).isEqualTo(25);
        assertThat(products.count()).isEqualTo(42);
        assertThat(products.findAll()).extracting(product -> product.getImages().getFirst()).doesNotHaveDuplicates();
        assertThat(products.findAll()).extracting(product -> product.getDescription()).doesNotHaveDuplicates();
        assertThat(products.findAll()).allSatisfy(product -> {
            assertThat(product.getSellerLocation()).endsWith("TP. Hồ Chí Minh");
            assertThat(product.getLatitude()).isBetween(10.70, 10.90);
            assertThat(product.getLongitude()).isBetween(106.60, 106.85);
        });
        var activities = MarketplaceSeedFixture.activities();
        assertThat(activities).allSatisfy(activity ->
                assertThat(activity.market().city()).isEqualTo("TP. Hồ Chí Minh"));
        var scopes = activities.stream().map(activity -> MarketplaceSeedService.orderScope(activity.number(),
                users.findByEmailIgnoreCase(activity.buyer().email()).orElseThrow().getId())).toList();
        assertThat(ledger.findByIdempotencyKeyIn(scopes).stream().collect(groupingBy(
                transaction -> transaction.getStatus().name(), counting())))
                .containsExactlyInAnyOrderEntriesOf(Map.of("SUCCEEDED", 18L, "PROCESSING", 3L, "PENDING", 2L, "CANCELLED", 2L));

        for (var activity : activities) {
            var buyer = users.findByEmailIgnoreCase(activity.buyer().email()).orElseThrow();
            var seller = users.findByEmailIgnoreCase(activity.seller().email()).orElseThrow();
            var transaction = ledger.findByIdempotencyKey(MarketplaceSeedService.orderScope(activity.number(), buyer.getId()))
                    .orElseThrow();
            var order = orders.findById(transaction.getReferenceId()).orElseThrow();
            var product = products.findById(order.getProductId()).orElseThrow();
            assertThat(product.getImages()).containsExactlyElementsOf(activity.listing().gallery().images());
            assertThat(order.getProductImageUrl()).isEqualTo(product.getImages().getFirst());
            for (String image : product.getImages()) {
                assertThat(new ClassPathResource("static" + image).exists()).as(image).isTrue();
            }
            var expectedListingStatus = switch (activity.status()) {
                case COMPLETED -> ListingStatus.SOLD;
                case CONFIRMED -> ListingStatus.RESERVED;
                default -> ListingStatus.PUBLISHED;
            };
            assertThat(order.getStatus()).isEqualTo(activity.status());
            assertThat(order.getBuyerId()).isEqualTo(buyer.getId()).isNotEqualTo(seller.getId());
            assertThat(order.getSellerId()).isEqualTo(seller.getId());
            assertThat(order.getNote()).isEqualTo(activity.buyerNote());
            if (activity.deliveryType() == DeliveryType.SHIP) {
                assertThat(order.getDeliveryAddress()).startsWith(activity.market().receivingPoint());
            }
            assertThat(product.getListingStatus()).isEqualTo(expectedListingStatus);
            assertThat(transaction.getAmount()).isEqualByComparingTo(order.getTotalAmount());
            assertThat(order.getShippingFee()).isEqualByComparingTo(activity.deliveryType() == DeliveryType.SHIP
                    ? product.getShippingFee() : BigDecimal.ZERO);
            int steps = switch (activity.status()) {
                case COMPLETED -> 3;
                case PENDING -> 1;
                default -> 2;
            };
            assertThat(events.findByTransactionIdOrderByCreatedAtAscIdAsc(transaction.getId(), PageRequest.of(0, 4))
                    .getTotalElements()).isEqualTo(steps);
            assertThat(notifications.findByTransactionIdOrderByIdAsc(transaction.getId())).hasSize(steps * 2)
                    .allSatisfy(notice -> assertThat(notice.getReadAt()).isNotNull());

            var spend = boosts.findByUserIdAndOperationKey(seller.getId(), MarketplaceSeedService.boostKey(activity.number()))
                    .orElseThrow();
            assertThat(spend.getSourceType()).isEqualTo(BoostSourceType.PRODUCT_BOOST);
            assertThat(spend.getDelta()).isEqualTo(-1);
            assertThat(spend.getBalanceAfter()).isEqualTo(seller.getBoostBalance());
            assertThat(products.findById(spend.getProductId()).orElseThrow().getOwner().getId()).isEqualTo(seller.getId());
        }
        var boostRows = boosts.findByOperationKeyStartingWith(MarketplaceSeedFixture.BOOST_KEY_PREFIX);
        assertThat(boostRows).hasSize(25).extracting(BoostLedgerEntry::getProductId).doesNotHaveDuplicates();
        assertThat(boostRows.stream().filter(row -> products.findById(row.getProductId()).orElseThrow()
                .getListingStatus() == ListingStatus.PUBLISHED)).hasSize(17);

        var sample = activities.getFirst();
        assertThat(orderService.findPurchases(sample.buyer().email())).anySatisfy(order ->
                assertThat(order.transaction().status()).isEqualTo(TransactionStatus.SUCCEEDED));
        assertThat(orderService.findSales(sample.seller().email())).anySatisfy(order ->
                assertThat(order.transaction().status()).isEqualTo(TransactionStatus.SUCCEEDED));
        assertThat(productBoost.history(sample.seller().email(), 0, 20).content()).hasSize(2);
        assertThat(seed.seed()).isEqualTo(new MarketplaceSeedService.Result(0, 0, 0));
        assertThat(membershipSeed.seed(MembershipAccountSeedIntegrationTests.PASSWORD).existingPayments()).isEqualTo(80);
        assertThat(orders.count()).isEqualTo(25);
        assertThat(boosts.count()).isEqualTo(105);
    }

    @Test
    @Transactional
    void refreshesLegacySeedImagesAndKeepsCustomGalleries() {
        var activities = MarketplaceSeedFixture.activities();
        var activity = activities.getFirst();
        var order = seedOrder(activity);
        var customOrder = seedOrder(activities.get(1));
        var gallery = activity.listing().gallery();
        var customGallery = List.of("https://example.test/owner-uploaded.jpg");
        var oldProduct = products.findById(order.getProductId()).orElseThrow();
        oldProduct.getImages().clear();
        oldProduct.getImages().add(gallery.legacyCover());
        order.setProductImageUrl(gallery.legacyCover());
        var editedProduct = products.findById(customOrder.getProductId()).orElseThrow();
        editedProduct.getImages().clear();
        editedProduct.getImages().addAll(customGallery);
        entityManager.flush();
        entityManager.clear();

        photoMigration.run(null);
        entityManager.flush();
        entityManager.clear();
        photoMigration.run(null);

        assertThat(products.findById(order.getProductId()).orElseThrow().getImages())
                .containsExactlyElementsOf(gallery.images());
        assertThat(orders.findById(order.getId()).orElseThrow().getProductImageUrl())
                .isEqualTo(gallery.images().getFirst());
        assertThat(products.findById(customOrder.getProductId()).orElseThrow().getImages())
                .containsExactlyElementsOf(customGallery);
        assertThat(orders.count()).isEqualTo(25);
        assertThat(boosts.count()).isEqualTo(105);
    }

    private PurchaseOrder seedOrder(MarketplaceSeedFixture.Activity activity) {
        var buyer = users.findByEmailIgnoreCase(activity.buyer().email()).orElseThrow();
        var transaction = ledger.findByIdempotencyKey(MarketplaceSeedService.orderScope(activity.number(), buyer.getId()))
                .orElseThrow();
        return orders.findById(transaction.getReferenceId()).orElseThrow();
    }

    @Test
    @Transactional
    void refreshesLegacyCopyAndKeepsTheOrderReplayAndFinancialHistory() {
        var activity = MarketplaceSeedFixture.activities().get(1);
        var buyer = users.findByEmailIgnoreCase(activity.buyer().email()).orElseThrow();
        var transaction = ledger.findByIdempotencyKey(MarketplaceSeedService.orderScope(activity.number(), buyer.getId()))
                .orElseThrow();
        var order = orders.findById(transaction.getReferenceId()).orElseThrow();
        var previous = MarketplaceSeedService.orderRequest(activity, buyer, order.getProductId(), true);
        var revised = MarketplaceSeedService.orderRequest(activity, buyer, order.getProductId(), false);
        migrations.deleteById(MarketplaceSeedService.PRESENTATION_MARKER);
        migrations.flush();
        jdbc.update("update products set description = ?, reason = ? where id = ?",
                activity.listing().previousDescription(), activity.listing().previousReason(), order.getProductId());
        jdbc.update("update purchase_orders set delivery_address = ?, note = ? where id = ?",
                previous.deliveryAddress(), previous.note(), order.getId());
        jdbc.update("update financial_transactions set request_fingerprint = ? where id = ?",
                MarketplaceSeedService.orderFingerprint(activity.number(), buyer.getId(), previous), transaction.getId());
        entityManager.clear();

        assertThat(seed.seed()).isEqualTo(new MarketplaceSeedService.Result(0, 0, 0));
        entityManager.clear();
        assertThat(products.findById(order.getProductId()).orElseThrow().getDescription())
                .isEqualTo(activity.listing().request().description());
        assertThat(orders.findById(order.getId()).orElseThrow().getDeliveryAddress()).isEqualTo(revised.deliveryAddress());
        var replay = orderService.create(revised, buyer.getEmail(), MarketplaceSeedFixture.ORDER_KEY_PREFIX + activity.number());
        assertThat(replay.id()).isEqualTo(order.getId());
        var saved = ledger.findById(transaction.getId()).orElseThrow();
        assertThat(saved.getAmount()).isEqualByComparingTo(transaction.getAmount());
        assertThat(saved.getCompletedAt()).isEqualTo(transaction.getCompletedAt());
        assertThat(orders.count()).isEqualTo(25);
        assertThat(boosts.count()).isEqualTo(105);
    }

    @Test
    @Transactional
    void movesExistingSeedListingsToHoChiMinhCityWithoutChangingBusinessHistory() {
        var productIds = products.findAll().stream().map(product -> product.getId()).toList();
        long transactionCount = ledger.count();
        long orderCount = orders.count();
        long boostCount = boosts.count();
        migrations.deleteById(MarketplaceSeedService.LOCATION_MARKER);
        migrations.flush();
        jdbc.update("""
                update products set seller_location = 'Hoàn Kiếm, Hà Nội', latitude = 21.0287, longitude = 105.8523
                """);
        entityManager.clear();

        assertThat(seed.refreshExistingLocations()).isEqualTo(42);
        entityManager.flush();
        entityManager.clear();

        assertThat(products.findAll()).extracting(product -> product.getId())
                .containsExactlyInAnyOrderElementsOf(productIds);
        assertThat(products.findAll()).allSatisfy(product -> {
            assertThat(product.getSellerLocation()).endsWith("TP. Hồ Chí Minh");
            assertThat(product.getLatitude()).isBetween(10.70, 10.90);
            assertThat(product.getLongitude()).isBetween(106.60, 106.85);
        });
        assertThat(migrations.existsById(MarketplaceSeedService.LOCATION_MARKER)).isTrue();
        assertThat(ledger.count()).isEqualTo(transactionCount);
        assertThat(orders.count()).isEqualTo(orderCount);
        assertThat(boosts.count()).isEqualTo(boostCount);
        assertThat(seed.refreshExistingLocations()).isZero();
    }
}
