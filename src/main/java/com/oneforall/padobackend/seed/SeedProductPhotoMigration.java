package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.seed.SeedProductPhotos.Gallery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;

@Component
@Order(42)
@ConditionalOnProperty(name = "app.migrations.seed-product-photos.enabled", havingValue = "true")
public class SeedProductPhotoMigration implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(SeedProductPhotoMigration.class);

    private final JdbcTemplate jdbc;
    private final ProductRepository products;
    private final BoostLedgerRepository boosts;
    private final AppSchemaMigrationRepository migrations;

    public SeedProductPhotoMigration(JdbcTemplate jdbc, ProductRepository products, BoostLedgerRepository boosts,
                                     AppSchemaMigrationRepository migrations) {
        this.jdbc = jdbc;
        this.products = products;
        this.boosts = boosts;
        this.migrations = migrations;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        var oldListings = jdbc.query("""
                select p.id, p.owner_id, p.title, u.email, i.image_url
                from product_images i join products p on p.id = i.product_id
                join users u on u.id = p.owner_id
                where i.display_order = 0 and i.image_url like 'https://images.unsplash.com/photo-%?w=900'
                  and not exists (select 1 from product_images other
                                  where other.product_id = p.id and other.display_order <> 0)
                order by p.id
                """, (rs, row) -> new Listing(rs.getLong("id"), rs.getLong("owner_id"),
                rs.getString("title"), rs.getString("email"), rs.getString("image_url")));
        if (oldListings.isEmpty()) return;

        var mvpByTitle = SeedProductPhotos.MVP_LISTINGS.stream().collect(toMap(SeedProductPhotos.MvpListing::title, identity()));
        var marketplace = migrations.existsById(MarketplaceSeedService.MARKER) ? findMarketplaceGalleries() : Map.<Long, SeedListing>of();
        int refreshed = 0;
        for (var listing : oldListings) {
            var mvp = mvpByTitle.get(listing.title());
            var seed = marketplace.get(listing.id());
            if (seed != null && seed.sellerId() == listing.ownerId() && seed.title().equals(listing.title())) {
                refreshed += update(listing, seed.gallery());
            } else if (mvp != null && mvp.owner().equalsIgnoreCase(listing.email())) {
                refreshed += update(listing, mvp.gallery());
            }
        }
        if (refreshed > 0) log.info("Updated photo galleries for {} seed listings", refreshed);
    }

    private Map<Long, SeedListing> findMarketplaceGalleries() {
        // Resolve identities with the original simulated payments, independent of email changes.
        var payerIds = jdbc.query("""
                select payment_code, user_id from membership_payments
                where payment_code like 'PADOSEED202611V1%' and mock_payment = true and status = 'PAID'
                """, (rs, row) -> Map.entry(rs.getString(1), rs.getLong(2)))
                .stream().collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
        var scenarios = MembershipSeedFixture.scenarios();
        var users = new HashMap<String, Long>();
        for (int index = 0; index < scenarios.size(); index++) {
            users.put(scenarios.get(index).email(), payerIds.get(MembershipTransactionSeedService.paymentCode(index)));
        }
        var orderGalleries = new HashMap<String, SeedListing>();
        var boostGalleries = new HashMap<String, SeedListing>();
        for (var activity : MarketplaceSeedFixture.activities()) {
            var buyer = users.get(activity.buyer().email());
            var seller = users.get(activity.seller().email());
            if (buyer == null || seller == null) continue;
            orderGalleries.put(MarketplaceSeedService.orderScope(activity.number(), buyer),
                    new SeedListing(seller, activity.listing().request().title(), activity.listing().gallery()));
            boostGalleries.put(MarketplaceSeedService.boostKey(activity.number()),
                    new SeedListing(seller, activity.boostListing().request().title(), activity.boostListing().gallery()));
        }

        var result = new HashMap<Long, SeedListing>();
        if (orderGalleries.isEmpty()) return result;
        new NamedParameterJdbcTemplate(jdbc).query("""
                select o.product_id, t.idempotency_key from financial_transactions t
                join purchase_orders o on t.reference_type = 'ORDER' and o.id = t.reference_id
                where t.idempotency_key in (:keys)
                """, Map.of("keys", orderGalleries.keySet()), rs -> {
            result.put(rs.getLong("product_id"), orderGalleries.get(rs.getString("idempotency_key")));
        });
        for (BoostLedgerEntry entry : boosts.findByOperationKeyStartingWith(MarketplaceSeedFixture.BOOST_KEY_PREFIX)) {
            var seed = boostGalleries.get(entry.getOperationKey());
            if (seed != null && entry.getUserId() == seed.sellerId() && entry.getProductId() != null) {
                result.put(entry.getProductId(), seed);
            }
        }
        return result;
    }

    private int update(Listing listing, Gallery gallery) {
        if (!gallery.legacyCover().equals(listing.cover())) return 0;
        var product = products.findByIdForUpdate(listing.id()).orElse(null);
        if (product == null || !Objects.equals(product.getOwner().getId(), listing.ownerId())
                || !product.getTitle().equals(listing.title())
                || !product.getImages().equals(List.of(listing.cover()))) return 0;

        product.getImages().clear();
        product.getImages().addAll(gallery.images());
        jdbc.update("""
                update purchase_orders set product_image_url = ?
                where product_id = ? and seller_id = ? and product_image_url = ?
                """, gallery.images().getFirst(), listing.id(), listing.ownerId(), listing.cover());
        return 1;
    }

    private record Listing(long id, long ownerId, String title, String email, String cover) {}

    private record SeedListing(long sellerId, String title, Gallery gallery) {}
}
