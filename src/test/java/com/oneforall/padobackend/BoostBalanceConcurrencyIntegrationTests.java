package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.BoostBalanceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class BoostBalanceConcurrencyIntegrationTests {
    @Autowired
    BoostBalanceService balanceService;

    @Autowired
    UserRepository users;

    @Autowired
    BoostLedgerRepository ledger;

    @Autowired
    AuditEventRepository auditEvents;

    @Test
    void concurrentCreditsSerializeOnUserWithoutLostUpdate() throws Exception {
        User user = saveUser("boost-concurrent-distinct@pado.test");

        runConcurrently(
                () -> balanceService.creditMembership(user.getId(), user, 5, 910_001L),
                () -> balanceService.creditMembership(user.getId(), user, 7, 910_002L));

        assertThat(users.findById(user.getId()).orElseThrow().getBoostBalance()).isEqualTo(12);
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(user.getId()))
                .hasSize(2)
                .extracting(entry -> entry.getDelta())
                .containsExactlyInAnyOrder(5, 7);
    }

    @Test
    void concurrentReplayCreatesOneLedgerAndOneAudit() throws Exception {
        User user = saveUser("boost-concurrent-replay@pado.test");
        long paymentId = 920_001L;

        runConcurrently(
                () -> balanceService.creditMembership(user.getId(), user, 5, paymentId),
                () -> balanceService.creditMembership(user.getId(), user, 5, paymentId));

        assertThat(users.findById(user.getId()).orElseThrow().getBoostBalance()).isEqualTo(5);
        assertThat(ledger.countBySourceTypeAndSourceReference(
                BoostSourceType.MEMBERSHIP_PAYMENT, String.valueOf(paymentId))).isEqualTo(1);
        assertThat(auditEvents.findAll().stream()
                .filter(event -> event.getEventType() == AuditEventType.BOOST_CREDITED)
                .filter(event -> event.getSubjectUserId() != null
                        && event.getSubjectUserId().equals(user.getId())))
                .hasSize(1);
    }

    private User saveUser(String email) {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash("not-used-in-this-test");
        user.setRole(Role.USER);
        return users.saveAndFlush(user);
    }

    private void runConcurrently(ThrowingTask first, ThrowingTask second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> firstFuture = executor.submit(() -> runAfterSignal(first, ready, start));
            Future<?> secondFuture = executor.submit(() -> runAfterSignal(second, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            firstFuture.get(10, TimeUnit.SECONDS);
            secondFuture.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void runAfterSignal(ThrowingTask task, CountDownLatch ready, CountDownLatch start) {
        ready.countDown();
        try {
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Concurrent Boost test did not start");
            }
            task.run();
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        }
    }

    @FunctionalInterface
    private interface ThrowingTask {
        void run() throws Exception;
    }
}
