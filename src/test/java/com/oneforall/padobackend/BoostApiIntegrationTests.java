package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.security.JwtService;
import com.oneforall.padobackend.service.ProductBoostService;
import com.oneforall.padobackend.service.TransactionNotificationDeliveryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(BoostApiIntegrationTests.FixedClockConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class BoostApiIntegrationTests {
    private static final Instant NOW = Instant.parse("2026-11-30T04:00:00Z");
    private static final Instant PLUS_24_HOURS = Instant.parse("2026-12-01T04:00:00Z");
    private static final Instant PLUS_48_HOURS = Instant.parse("2026-12-02T04:00:00Z");

    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    ProductRepository products;

    @Autowired
    BoostLedgerRepository ledger;

    @Autowired
    AuditEventRepository auditEvents;

    @Autowired
    JwtService jwtService;

    @Autowired TransactionNotificationDeliveryService delivery;
    @Autowired ProductBoostService boostService;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;

    @Test
    void endpointsRequireAuthentication() throws Exception {
        mvc.perform(post("/api/products/{productId}/boosts", 1)
                        .header("Idempotency-Key", operationKey()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/boosts/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void boostsReplaysAndExtendsFromCurrentDeadlineWithPaginatedHistory() throws Exception {
        User owner = saveUser("boost-api-owner-" + suffix() + "@pado.test", 2);
        Product product = saveProduct(owner, "Boost API product", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        String token = jwtService.generateToken(owner);
        String firstKey = operationKey();

        mvc.perform(boostRequest(product.getId(), token, firstKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ledgerEntryId").isNumber())
                .andExpect(jsonPath("$.productId").value(product.getId()))
                .andExpect(jsonPath("$.balanceBefore").value(2))
                .andExpect(jsonPath("$.balanceAfter").value(1))
                .andExpect(jsonPath("$.effectiveFrom").value(NOW.toString()))
                .andExpect(jsonPath("$.boostedUntil").value(PLUS_24_HOURS.toString()))
                .andExpect(jsonPath("$.replayed").value(false));
        BoostLedgerEntry first = ledger.findByUserIdAndOperationKey(owner.getId(), firstKey)
                .orElseThrow();

        mvc.perform(boostRequest(product.getId(), token, firstKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ledgerEntryId").value(first.getId()))
                .andExpect(jsonPath("$.balanceBefore").value(2))
                .andExpect(jsonPath("$.balanceAfter").value(1))
                .andExpect(jsonPath("$.boostedUntil").value(PLUS_24_HOURS.toString()))
                .andExpect(jsonPath("$.replayed").value(true));

        String secondKey = operationKey();
        mvc.perform(boostRequest(product.getId(), token, secondKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceBefore").value(1))
                .andExpect(jsonPath("$.balanceAfter").value(0))
                .andExpect(jsonPath("$.effectiveFrom").value(PLUS_24_HOURS.toString()))
                .andExpect(jsonPath("$.boostedUntil").value(PLUS_48_HOURS.toString()))
                .andExpect(jsonPath("$.replayed").value(false));

        assertThat(users.findById(owner.getId()).orElseThrow().getBoostBalance()).isZero();
        assertThat(products.findById(product.getId()).orElseThrow().getBoostedUntil())
                .isEqualTo(PLUS_48_HOURS);
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(owner.getId())).hasSize(2);
        assertThat(productBoostAudits(owner.getId())).hasSize(2);

        mvc.perform(get("/api/boosts/me")
                        .param("page", "0")
                        .param("size", "1")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentBalance").value(0))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].sourceType").value("PRODUCT_BOOST"))
                .andExpect(jsonPath("$.content[0].delta").value(-1))
                .andExpect(jsonPath("$.content[0].productId").value(product.getId()))
                .andExpect(jsonPath("$.content[0].effectiveUntil")
                        .value(PLUS_48_HOURS.toString()))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(false));

        User other = saveUser("boost-history-other-" + suffix() + "@pado.test", 0);
        String otherToken = jwtService.generateToken(other);
        mvc.perform(get("/api/boosts/me")
                        .header("Authorization", bearer(otherToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentBalance").value(0))
                .andExpect(jsonPath("$.content").isEmpty());

        String inbox = "/api/transaction-notifications";
        mvc.perform(get(inbox).header("Authorization", bearer(token)))
                .andExpect(jsonPath("$.unreadCount").value(0));
        delivery.deliverBatch(1000);
        delivery.deliverBatch(1000);
        mvc.perform(get(inbox).header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(2))
                .andExpect(jsonPath("$.notifications.totalElements").value(2))
                .andExpect(jsonPath("$.notifications.content[0].sourceType").value("BOOST_LEDGER"))
                .andExpect(jsonPath("$.notifications.content[0].kind").value("BOOST_APPLIED"))
                .andExpect(jsonPath("$.notifications.content[0].boost.productId").value(product.getId()))
                .andExpect(jsonPath("$.notifications.content[0].boost.productTitle").value(product.getTitle()))
                .andExpect(jsonPath("$.notifications.content[0].boost.boostedUntil").value(PLUS_48_HOURS.toString()))
                .andExpect(jsonPath("$.notifications.content[1].boost.boostedUntil").value(PLUS_24_HOURS.toString()));
        mvc.perform(get("/api/boosts/me/{entryId}", first.getId()).header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(first.getId()))
                .andExpect(jsonPath("$.productId").value(product.getId()));
        mvc.perform(get("/api/boosts/me/{entryId}", first.getId()).header("Authorization", bearer(otherToken)))
                .andExpect(status().isNotFound());
        long noticeId = jdbc.queryForObject("""
                select id from transaction_notifications where boost_ledger_entry_id = ?
                """, Long.class, first.getId());
        mvc.perform(put(inbox + "/{id}/read", noticeId).header("Authorization", bearer(otherToken)))
                .andExpect(status().isNotFound());
        mvc.perform(put(inbox + "/{id}/read", noticeId).header("Authorization", bearer(token)))
                .andExpect(status().isNoContent());
        mvc.perform(get(inbox).header("Authorization", bearer(otherToken)))
                .andExpect(jsonPath("$.notifications.totalElements").value(0));
    }

    @Test
    void rollsBackTheBoostAndItsInboxRowTogether() {
        User owner = saveUser("boost-rollback-" + suffix() + "@pado.test", 1);
        Product product = saveProduct(owner, "Boost rollback", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
            var response = boostService.boostProduct(product.getId(), owner.getEmail(), operationKey());
            assertThat(jdbc.queryForObject("""
                    select count(*) from transaction_notifications where boost_ledger_entry_id = ?
                    """, Long.class, response.ledgerEntryId())).isEqualTo(1L);
            transaction.setRollbackOnly();
        });
        delivery.deliverBatch(1000);
        assertThat(users.findById(owner.getId()).orElseThrow().getBoostBalance()).isEqualTo(1);
        assertThat(products.findById(product.getId()).orElseThrow().getBoostedUntil()).isNull();
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(owner.getId())).isEmpty();
        assertThat(jdbc.queryForObject("""
                select count(*) from transaction_notifications where recipient_id = ?
                """, Long.class, owner.getId())).isZero();
    }

    @Test
    void validatesHeaderOwnershipBalanceEligibilityAndPaginationWithoutMutation() throws Exception {
        User owner = saveUser("boost-policy-owner-" + suffix() + "@pado.test", 10);
        User outsider = saveUser("boost-policy-outsider-" + suffix() + "@pado.test", 0);
        Product eligible = saveProduct(owner, "Boost eligible product", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        String ownerToken = jwtService.generateToken(owner);

        mvc.perform(post("/api/products/{productId}/boosts", eligible.getId())
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isBadRequest());
        mvc.perform(boostRequest(eligible.getId(), ownerToken, "short"))
                .andExpect(status().isBadRequest());
        mvc.perform(boostRequest(eligible.getId(), jwtService.generateToken(outsider), operationKey()))
                .andExpect(status().isForbidden());
        mvc.perform(boostRequest(Long.MAX_VALUE, ownerToken, operationKey()))
                .andExpect(status().isNotFound());

        assertIneligible(owner, ownerToken, ListingStatus.DRAFT,
                ProductModerationStatus.APPROVED, false);
        assertIneligible(owner, ownerToken, ListingStatus.PAUSED,
                ProductModerationStatus.APPROVED, false);
        assertIneligible(owner, ownerToken, ListingStatus.RESERVED,
                ProductModerationStatus.APPROVED, false);
        assertIneligible(owner, ownerToken, ListingStatus.SOLD,
                ProductModerationStatus.APPROVED, false);
        assertIneligible(owner, ownerToken, ListingStatus.ARCHIVED,
                ProductModerationStatus.APPROVED, false);
        assertIneligible(owner, ownerToken, ListingStatus.PUBLISHED,
                ProductModerationStatus.REJECTED, false);
        assertIneligible(owner, ownerToken, ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, true);

        User emptyOwner = saveUser("boost-empty-owner-" + suffix() + "@pado.test", 0);
        Product noBalance = saveProduct(emptyOwner, "Boost no balance", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        mvc.perform(boostRequest(noBalance.getId(), jwtService.generateToken(emptyOwner), operationKey()))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/boosts/me").param("page", "-1")
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/boosts/me").param("size", "0")
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/boosts/me").param("size", "101")
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isBadRequest());

        assertThat(users.findById(owner.getId()).orElseThrow().getBoostBalance()).isEqualTo(10);
        assertThat(products.findById(eligible.getId()).orElseThrow().getBoostedUntil()).isNull();
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(owner.getId())).isEmpty();
    }

    @Test
    void reusingAKeyForAnotherProductReturnsConflictAndKeepsFirstResult() throws Exception {
        User owner = saveUser("boost-key-owner-" + suffix() + "@pado.test", 2);
        Product first = saveProduct(owner, "Boost key first", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        Product second = saveProduct(owner, "Boost key second", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        String token = jwtService.generateToken(owner);
        String key = operationKey();

        mvc.perform(boostRequest(first.getId(), token, key)).andExpect(status().isOk());
        mvc.perform(boostRequest(second.getId(), token, key))
                .andExpect(status().isConflict());

        assertThat(users.findById(owner.getId()).orElseThrow().getBoostBalance()).isEqualTo(1);
        assertThat(products.findById(first.getId()).orElseThrow().getBoostedUntil())
                .isEqualTo(PLUS_24_HOURS);
        assertThat(products.findById(second.getId()).orElseThrow().getBoostedUntil()).isNull();
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(owner.getId())).hasSize(1);
    }

    @Test
    void concurrentDifferentKeysCannotOverspendLastBalance() throws Exception {
        User owner = saveUser("boost-race-balance-" + suffix() + "@pado.test", 1);
        Product first = saveProduct(owner, "Boost race first", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        Product second = saveProduct(owner, "Boost race second", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        String token = jwtService.generateToken(owner);

        List<Integer> statuses = runConcurrent(
                boostRequest(first.getId(), token, operationKey()),
                boostRequest(second.getId(), token, operationKey()));

        assertThat(statuses).containsExactlyInAnyOrder(
                HttpStatus.OK.value(), HttpStatus.CONFLICT.value());
        assertThat(users.findById(owner.getId()).orElseThrow().getBoostBalance()).isZero();
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(owner.getId())).hasSize(1);
        assertThat(Arrays.asList(
                products.findById(first.getId()).orElseThrow().getBoostedUntil(),
                products.findById(second.getId()).orElseThrow().getBoostedUntil()))
                .containsExactlyInAnyOrder(PLUS_24_HOURS, null);
        assertThat(productBoostAudits(owner.getId())).hasSize(1);
    }

    @Test
    void concurrentSameKeyCreatesOneDebitAndBothRequestsSucceed() throws Exception {
        User owner = saveUser("boost-race-replay-" + suffix() + "@pado.test", 1);
        Product product = saveProduct(owner, "Boost replay race", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        String token = jwtService.generateToken(owner);
        String key = operationKey();

        List<Integer> statuses = runConcurrent(
                boostRequest(product.getId(), token, key),
                boostRequest(product.getId(), token, key));

        assertThat(statuses).containsExactlyInAnyOrder(
                HttpStatus.OK.value(), HttpStatus.OK.value());
        assertThat(users.findById(owner.getId()).orElseThrow().getBoostBalance()).isZero();
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(owner.getId()))
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.getSourceType()).isEqualTo(BoostSourceType.PRODUCT_BOOST);
                    assertThat(entry.getOperationKey()).isEqualTo(key);
                    assertThat(entry.getEffectiveUntil()).isEqualTo(PLUS_24_HOURS);
                });
        assertThat(productBoostAudits(owner.getId())).hasSize(1);
    }

    private void assertIneligible(User owner, String token, ListingStatus listingStatus,
                                  ProductModerationStatus moderationStatus,
                                  boolean moderationHidden) throws Exception {
        Product product = saveProduct(owner, "Ineligible Boost " + suffix(), listingStatus,
                moderationStatus, moderationHidden);
        mvc.perform(boostRequest(product.getId(), token, operationKey()))
                .andExpect(status().isConflict());
        assertThat(products.findById(product.getId()).orElseThrow().getBoostedUntil()).isNull();
    }

    private List<Integer> runConcurrent(MockHttpServletRequestBuilder firstRequest,
                                        MockHttpServletRequestBuilder secondRequest) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<Integer> firstTask = concurrentRequest(firstRequest, ready, start);
            Callable<Integer> secondTask = concurrentRequest(secondRequest, ready, start);
            Future<Integer> first = executor.submit(firstTask);
            Future<Integer> second = executor.submit(secondTask);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private Callable<Integer> concurrentRequest(MockHttpServletRequestBuilder request,
                                                CountDownLatch ready,
                                                CountDownLatch start) {
        return () -> {
            ready.countDown();
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Concurrent Boost requests did not become ready");
            }
            return mvc.perform(request).andReturn().getResponse().getStatus();
        };
    }

    private MockHttpServletRequestBuilder boostRequest(Long productId, String token, String key) {
        return post("/api/products/{productId}/boosts", productId)
                .header("Authorization", bearer(token))
                .header("Idempotency-Key", key);
    }

    private User saveUser(String email, int boostBalance) {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash("not-used-in-this-test");
        user.setRole(Role.USER);
        user.setBoostBalance(boostBalance);
        return users.saveAndFlush(user);
    }

    private Product saveProduct(User owner, String title, ListingStatus listingStatus,
                                ProductModerationStatus moderationStatus,
                                boolean moderationHidden) {
        Product product = new Product();
        product.setOwner(owner);
        product.setTitle(title);
        product.setBrand("PADO");
        product.setCategory("Jacket");
        product.setSize("M");
        product.setColor("Blue");
        product.setCondition("Like new");
        product.setPrice(new BigDecimal("420000"));
        product.setShippingFee(new BigDecimal("30000"));
        product.setDescription("Boost API integration test");
        product.setSellerLocation("District 1, HCMC");
        product.setListingStatus(listingStatus);
        product.setModerationStatus(moderationStatus);
        product.setModerationHidden(moderationHidden);
        product.setSold(listingStatus == ListingStatus.RESERVED || listingStatus == ListingStatus.SOLD);
        product.getImages().add("https://example.test/boost-api-product.jpg");
        product.getDeliveryOptions().add(DeliveryType.SHIP);
        return products.saveAndFlush(product);
    }

    private List<com.oneforall.padobackend.entity.AuditEvent> productBoostAudits(Long userId) {
        return auditEvents.findAll().stream()
                .filter(event -> event.getEventType() == AuditEventType.PRODUCT_BOOSTED)
                .filter(event -> userId.equals(event.getSubjectUserId()))
                .toList();
    }

    private String operationKey() {
        return "boost-" + UUID.randomUUID();
    }

    private String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        @Primary
        Clock fixedBoostClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
