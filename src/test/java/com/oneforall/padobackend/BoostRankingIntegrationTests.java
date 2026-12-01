package com.oneforall.padobackend;

import com.oneforall.padobackend.dto.ProductResponse;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.ProductService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(BoostRankingIntegrationTests.FixedClockConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class BoostRankingIntegrationTests {
    private static final Instant NOW = Instant.parse("2026-11-30T04:00:00Z");
    private static final Instant SAME_CREATED_AT = Instant.parse("2026-11-29T04:00:00Z");

    @Autowired
    ProductService productService;

    @Autowired
    ProductRepository products;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void publicFeedRanksOnlyActiveVisibleBoostsAndExposesControlledState() {
        User seller = saveUser();
        Product activeSooner = saveProduct(seller, "Active sooner", NOW.plusSeconds(3_600),
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, false, null, null);
        Product activeLater = saveProduct(seller, "Active later", NOW.plusSeconds(7_200),
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, false, null, null);
        Product regular = saveProduct(seller, "Regular", null,
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, false, null, null);
        Product expired = saveProduct(seller, "Expired", NOW.minusSeconds(1),
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, false, null, null);
        Product exactDeadline = saveProduct(seller, "Exact deadline", NOW,
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, false, null, null);
        Product hiddenActive = saveProduct(seller, "Hidden active", NOW.plusSeconds(10_800),
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, true, null, null);
        Product pausedActive = saveProduct(seller, "Paused active", NOW.plusSeconds(10_800),
                ListingStatus.PAUSED, ProductModerationStatus.APPROVED, false, null, null);

        setCreatedAt(activeSooner, activeLater, regular, expired, exactDeadline,
                hiddenActive, pausedActive);

        List<ProductResponse> feed = productService.findAll(null);

        assertThat(feed).extracting(ProductResponse::id)
                .contains(activeSooner.getId(), activeLater.getId(), regular.getId(),
                        expired.getId(), exactDeadline.getId());
        assertThat(indexOf(feed, activeLater)).isLessThan(indexOf(feed, activeSooner));
        assertThat(indexOf(feed, activeSooner)).isLessThan(indexOf(feed, exactDeadline));
        assertThat(indexOf(feed, exactDeadline)).isLessThan(indexOf(feed, expired));
        assertThat(indexOf(feed, expired)).isLessThan(indexOf(feed, regular));
        assertThat(feed).extracting(ProductResponse::id)
                .doesNotContain(hiddenActive.getId(), pausedActive.getId());

        ProductResponse activeResponse = response(feed, activeLater);
        assertThat(activeResponse.boosted()).isTrue();
        assertThat(activeResponse.boostedUntil()).isEqualTo(NOW.plusSeconds(7_200));
        assertThat(response(feed, exactDeadline).boosted()).isFalse();
        assertThat(response(feed, expired).boosted()).isFalse();
        assertThat(response(feed, expired).boostedUntil()).isEqualTo(NOW.minusSeconds(1));

        assertThat(productService.findById(activeLater.getId(), null).boosted()).isTrue();
        assertThat(productService.findMine(seller.getEmail()))
                .filteredOn(item -> item.id().equals(pausedActive.getId()))
                .singleElement()
                .satisfies(item -> assertThat(item.boosted()).isTrue());
    }

    @Test
    void nearbyFiltersRadiusThenRanksBoostDistanceDeadlineAndAppliesLimit() {
        User seller = saveUser();
        double latitude = 12.345;
        double longitude = 98.765;
        Product normalClosest = saveProduct(seller, "Normal closest", null,
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, false,
                latitude + 0.0001, longitude);
        Product activeCloser = saveProduct(seller, "Active closer", NOW.plusSeconds(3_600),
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, false,
                latitude + 0.005, longitude);
        Product activeFartherWithLaterDeadline = saveProduct(seller, "Active farther", NOW.plusSeconds(7_200),
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, false,
                latitude + 0.01, longitude);
        Product outsideRadius = saveProduct(seller, "Outside radius", NOW.plusSeconds(14_400),
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, false,
                latitude + 0.2, longitude);

        List<ProductResponse> nearby = productService.findNearby(
                latitude, longitude, 5, 2, null);

        assertThat(nearby).extracting(ProductResponse::id)
                .containsExactly(activeCloser.getId(), activeFartherWithLaterDeadline.getId())
                .doesNotContain(normalClosest.getId(), outsideRadius.getId());
    }

    private User saveUser() {
        User user = new User();
        user.setEmail("boost-ranking-" + UUID.randomUUID() + "@pado.test");
        user.setPasswordHash("not-used-in-this-test");
        user.setRole(Role.USER);
        return users.saveAndFlush(user);
    }

    private Product saveProduct(User seller, String title, Instant boostedUntil,
                                ListingStatus listingStatus,
                                ProductModerationStatus moderationStatus,
                                boolean moderationHidden,
                                Double latitude, Double longitude) {
        Product product = new Product();
        product.setOwner(seller);
        product.setTitle(title);
        product.setBrand("PADO");
        product.setCategory("Jacket");
        product.setSize("M");
        product.setColor("Blue");
        product.setCondition("Like new");
        product.setPrice(new BigDecimal("420000"));
        product.setShippingFee(new BigDecimal("30000"));
        product.setDescription("Boost ranking integration test");
        product.setSellerLocation("Test location");
        product.setListingStatus(listingStatus);
        product.setModerationStatus(moderationStatus);
        product.setModerationHidden(moderationHidden);
        product.setBoostedUntil(boostedUntil);
        product.setLatitude(latitude);
        product.setLongitude(longitude);
        return products.saveAndFlush(product);
    }

    private void setCreatedAt(Product... rankedProducts) {
        for (Product product : rankedProducts) {
            jdbc.update("update products set created_at = ? where id = ?",
                    Timestamp.from(SAME_CREATED_AT), product.getId());
        }
    }

    private int indexOf(List<ProductResponse> responses, Product product) {
        for (int index = 0; index < responses.size(); index++) {
            if (responses.get(index).id().equals(product.getId())) return index;
        }
        return -1;
    }

    private ProductResponse response(List<ProductResponse> responses, Product product) {
        return responses.stream()
                .filter(item -> item.id().equals(product.getId()))
                .findFirst()
                .orElseThrow();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        @Primary
        Clock fixedRankingClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
