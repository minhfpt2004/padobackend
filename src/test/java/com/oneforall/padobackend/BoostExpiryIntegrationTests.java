package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.AuditEvent;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.TransactionNotification;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.TransactionNotificationRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.BoostExpiryBatchService;
import com.oneforall.padobackend.service.BoostExpiryService;
import com.oneforall.padobackend.service.ProductBoostService;
import com.oneforall.padobackend.service.TransactionNotificationDeliveryService;
import com.oneforall.padobackend.service.TransactionNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class BoostExpiryIntegrationTests {
    private static final Instant CUTOFF = Instant.parse("2026-11-30T10:00:00Z");

    @Autowired
    BoostExpiryBatchService batchService;

    @Autowired
    BoostExpiryService expiryService;

    @Autowired
    ProductBoostService productBoostService;

    @Autowired
    ProductRepository products;

    @Autowired
    UserRepository users;

    @Autowired
    BoostLedgerRepository ledger;

    @Autowired
    AuditEventRepository auditEvents;

    @Autowired TransactionNotificationRepository notices;
    @Autowired TransactionNotificationService inbox;
    @Autowired TransactionNotificationDeliveryService delivery;

    @BeforeEach
    void cleanDatabase() {
        auditEvents.deleteAll();
        notices.deleteAll();
        ledger.deleteAll();
        products.deleteAll();
        users.deleteAll();
    }

    @Test
    void batchExpiresDueDeadlinesAndRerunIsIdempotent() {
        User owner = saveUser("expiry-batch@pado.test", 0);
        Product past = saveProduct(owner, "Past Boost", CUTOFF.minusSeconds(1));
        Product exact = saveProduct(owner, "Exact Boost", CUTOFF);
        Product future = saveProduct(owner, "Future Boost", CUTOFF.plusSeconds(1));

        BoostExpiryBatchService.BoostExpiryBatchResult first = batchService.runBatch(CUTOFF, 10);
        BoostExpiryBatchService.BoostExpiryBatchResult second = batchService.runBatch(CUTOFF, 10);

        assertThat(first.candidates()).isEqualTo(2);
        assertThat(first.expired()).isEqualTo(2);
        assertThat(second.candidates()).isZero();
        assertThat(second.expired()).isZero();
        assertThat(products.findById(past.getId()).orElseThrow().getBoostedUntil()).isNull();
        assertThat(products.findById(exact.getId()).orElseThrow().getBoostedUntil()).isNull();
        assertThat(products.findById(future.getId()).orElseThrow().getBoostedUntil())
                .isEqualTo(CUTOFF.plusSeconds(1));

        List<AuditEvent> expiryEvents = expiryEvents();
        assertThat(expiryEvents).hasSize(2);
        assertThat(expiryEvents)
                .allSatisfy(event -> {
                    assertThat(event.getSubjectUserId()).isEqualTo(owner.getId());
                    assertThat(event.getMetadata()).containsEntry("expiredAt", CUTOFF.toString());
                });
    }

    @Test
    void batchUsesOldestDeadlineOrderAndHonorsLimit() {
        User owner = saveUser("expiry-limit@pado.test", 0);
        Product oldest = saveProduct(owner, "Oldest Boost", CUTOFF.minus(3, ChronoUnit.HOURS));
        Product middle = saveProduct(owner, "Middle Boost", CUTOFF.minus(2, ChronoUnit.HOURS));
        Product newest = saveProduct(owner, "Newest Boost", CUTOFF.minus(1, ChronoUnit.HOURS));

        BoostExpiryBatchService.BoostExpiryBatchResult result = batchService.runBatch(CUTOFF, 2);

        assertThat(result.candidates()).isEqualTo(2);
        assertThat(result.expired()).isEqualTo(2);
        assertThat(products.findById(oldest.getId()).orElseThrow().getBoostedUntil()).isNull();
        assertThat(products.findById(middle.getId()).orElseThrow().getBoostedUntil()).isNull();
        assertThat(products.findById(newest.getId()).orElseThrow().getBoostedUntil()).isNotNull();
    }

    @Test
    void concurrentWorkersClearAndAuditOnlyOnce() throws Exception {
        User owner = saveUser("expiry-workers@pado.test", 0);
        Product product = saveProduct(owner, "Concurrent Expiry", CUTOFF.minusSeconds(1));

        List<Boolean> results = runConcurrently(
                () -> expiryService.expireOne(product.getId(), CUTOFF),
                () -> expiryService.expireOne(product.getId(), CUTOFF));

        assertThat(results).containsExactlyInAnyOrder(true, false);
        assertThat(products.findById(product.getId()).orElseThrow().getBoostedUntil()).isNull();
        assertThat(expiryEventsFor(product.getId())).hasSize(1);
    }

    @Test
    void realBoostNotifiesTheOwnerOnceAtTheFinalDeadlineAfterExtension() throws Exception {
        var owner = saveUser("expiry-notice-owner@pado.test", 2);
        var outsider = saveUser("expiry-notice-outsider@pado.test", 0);
        var product = saveProduct(owner, "Boost with renewal", null);
        var first = productBoostService.boostProduct(product.getId(), owner.getEmail(), "expiry-notice-0001");
        var second = productBoostService.boostProduct(product.getId(), owner.getEmail(), "expiry-notice-0002");

        assertThat(expiryService.expireOne(product.getId(), first.boostedUntil())).isFalse();
        delivery.deliverBatch(1000);
        assertThat(inbox.inbox(owner.getEmail(), 0, 10).notifications().content())
                .allSatisfy(item -> assertThat(item.kind()).isEqualTo(TransactionNotification.Kind.BOOST_APPLIED));

        var results = runConcurrently(
                () -> expiryService.expireOne(product.getId(), second.boostedUntil()),
                () -> expiryService.expireOne(product.getId(), second.boostedUntil()));
        assertThat(results).containsExactlyInAnyOrder(true, false);
        delivery.deliverBatch(1000);
        delivery.deliverBatch(1000);
        assertThat(inbox.inbox(owner.getEmail(), 0, 10).notifications().content())
                .filteredOn(item -> item.kind() == TransactionNotification.Kind.BOOST_EXPIRED)
                .singleElement().satisfies(item -> {
                    assertThat(item.boost().productId()).isEqualTo(product.getId());
                    assertThat(item.boost().boostedUntil()).isEqualTo(second.boostedUntil().truncatedTo(ChronoUnit.MICROS));
                });
        assertThat(inbox.inbox(outsider.getEmail(), 0, 10).notifications().content()).isEmpty();
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(owner.getId())).hasSize(2);
        assertThat(users.findById(owner.getId()).orElseThrow().getBoostBalance()).isZero();
    }

    @Test
    void stillClearsTheBoostWhenItsExpiryNoticeWasBackfilled() {
        var owner = saveUser("expiry-backfilled-owner@pado.test", 1);
        var product = saveProduct(owner, "Boost with an existing expiry notice", null);
        var boost = productBoostService.boostProduct(product.getId(), owner.getEmail(), "expiry-backfilled-0001");
        var debit = ledger.findById(boost.ledgerEntryId()).orElseThrow();
        var cutoff = debit.getEffectiveUntil();
        notices.saveAndFlush(TransactionNotification.forBoost(debit, TransactionNotification.Kind.BOOST_EXPIRED, cutoff));

        assertThat(expiryService.expireOne(product.getId(), cutoff)).isTrue();
        assertThat(products.findById(product.getId()).orElseThrow().getBoostedUntil()).isNull();
        delivery.deliverBatch(1000);
        assertThat(inbox.inbox(owner.getEmail(), 0, 10).notifications().content())
                .filteredOn(item -> item.kind() == TransactionNotification.Kind.BOOST_EXPIRED).hasSize(1);
    }

    @Test
    void expiryRacingWithReboostNeverClearsTheNewDeadline() throws Exception {
        User owner = saveUser("expiry-reboost@pado.test", 1);
        Product product = saveProduct(owner, "Expiry Reboost Race", Instant.now().minusSeconds(60));
        Instant beforeRace = Instant.now();

        runConcurrently(
                () -> expiryService.expireOne(product.getId(), Instant.now()),
                () -> {
                    productBoostService.boostProduct(product.getId(), owner.getEmail(),
                            "expiry-race-0001");
                    return true;
                });

        Product reloaded = products.findById(product.getId()).orElseThrow();
        assertThat(reloaded.getBoostedUntil()).isAfter(beforeRace.plus(23, ChronoUnit.HOURS));
        assertThat(users.findById(owner.getId()).orElseThrow().getBoostBalance()).isZero();
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(owner.getId())).hasSize(1);
        assertThat(expiryEventsFor(product.getId())).hasSizeLessThanOrEqualTo(1);
    }

    protected User saveUser(String email, int boostBalance) {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash("not-used-in-this-test");
        user.setRole(Role.USER);
        user.setBoostBalance(boostBalance);
        return users.saveAndFlush(user);
    }

    private Product saveProduct(User owner, String title, Instant boostedUntil) {
        Product product = new Product();
        product.setOwner(owner);
        product.setTitle(title);
        product.setBrand("PADO");
        product.setCategory("Áo");
        product.setSize("M");
        product.setColor("Đen");
        product.setCondition("Tốt");
        product.setPrice(BigDecimal.valueOf(100_000));
        product.setDescription("Boost expiry integration test");
        product.setSellerLocation("TP.HCM");
        product.setBoostedUntil(boostedUntil);
        return products.saveAndFlush(product);
    }

    private List<AuditEvent> expiryEvents() {
        return auditEvents.findAll().stream()
                .filter(event -> event.getEventType() == AuditEventType.BOOST_EXPIRED)
                .toList();
    }

    private List<AuditEvent> expiryEventsFor(Long productId) {
        return expiryEvents().stream()
                .filter(event -> String.valueOf(productId).equals(event.getTargetId()))
                .toList();
    }

    private List<Boolean> runConcurrently(BooleanTask first, BooleanTask second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> firstFuture = executor.submit(() -> runAfterSignal(first, ready, start));
            Future<Boolean> secondFuture = executor.submit(() -> runAfterSignal(second, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(firstFuture.get(10, TimeUnit.SECONDS),
                    secondFuture.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private boolean runAfterSignal(BooleanTask task, CountDownLatch ready,
                                   CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Concurrent Boost expiry test did not start");
        }
        return task.run();
    }

    @FunctionalInterface
    private interface BooleanTask {
        boolean run() throws Exception;
    }
}
