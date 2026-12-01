package com.oneforall.padobackend;

import com.oneforall.padobackend.audit.AuditRequestFilter;
import com.oneforall.padobackend.dto.CreateMembershipPaymentRequest;
import com.oneforall.padobackend.dto.CreateOrderRequest;
import com.oneforall.padobackend.entity.*;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.MembershipPlanRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.TransactionEventRepository;
import com.oneforall.padobackend.repository.TransactionNotificationRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.security.JwtService;
import com.oneforall.padobackend.service.AuditRetentionService;
import com.oneforall.padobackend.service.MembershipPaymentService;
import com.oneforall.padobackend.service.OrderService;
import com.oneforall.padobackend.service.TransactionNotificationDeliveryService;
import com.oneforall.padobackend.service.TransactionNotificationService;
import com.oneforall.padobackend.service.TransactionTimeoutService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TransactionApiIntegrationTests {
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired UserRepository users;
    @Autowired MembershipPlanRepository plans;
    @Autowired ProductRepository products;
    @Autowired FinancialTransactionRepository ledger;
    @Autowired AuditEventRepository audit;
    @Autowired OrderService orders;
    @Autowired MembershipPaymentService payments;
    @Autowired TransactionTimeoutService timeouts;
    @Autowired TransactionEventRepository events;
    @Autowired TransactionNotificationRepository notices;
    @Autowired TransactionNotificationService inbox;
    @Autowired TransactionNotificationDeliveryService delivery;
    @Autowired AuditRetentionService retention;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;

    @Test
    void inboxPublishesAuditedLifecycleAndScopesReadsToTheRecipient() throws Exception {
        User buyer = createUser(Role.USER);
        User seller = createUser(Role.USER);
        User outsider = createUser(Role.USER);
        User admin = createUser(Role.ADMIN);
        long orderId = createOrder(buyer, seller);
        var order = entry(TransactionReferenceType.ORDER, orderId);
        String path = "/api/transaction-notifications";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        assertThat(inbox.inbox(seller.getEmail(), 0, 10).unreadCount()).isZero();
        orders.updateStatus(orderId, OrderStatus.CONFIRMED, seller.getEmail(), null);
        orders.updateStatus(orderId, OrderStatus.COMPLETED, buyer.getEmail(), null);
        var payment = entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(buyer, "BOOST"));
        mvc.perform(action(admin, payment.getId(), "reject", "{\"reason\":\"Bank rejected transfer\"}"))
                .andExpect(status().isOk());
        delivery.deliverBatch(1000);
        delivery.deliverBatch(1000);

        mvc.perform(as(seller, get(path).param("size", "1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(3))
                .andExpect(jsonPath("$.notifications.totalPages").value(3))
                .andExpect(jsonPath("$.notifications.content[0].kind").value("SUCCEEDED"))
                .andExpect(jsonPath("$.notifications.content[0].recipientRole").value("SELLER"))
                .andExpect(jsonPath("$.notifications.content[0].referenceId").value(orderId))
                .andExpect(jsonPath("$.notifications.content[0].transactionCode").value(order.getTransactionCode()));
        assertThat(inbox.inbox(seller.getEmail(), 0, 10).notifications().content())
                .extracting(item -> item.kind().name()).containsExactly("SUCCEEDED", "CONFIRMED", "CREATED");
        var buyerInbox = inbox.inbox(buyer.getEmail(), 0, 10);
        assertThat(buyerInbox.unreadCount()).isEqualTo(5);
        long noticeId = buyerInbox.notifications().content().getFirst().id();
        mvc.perform(as(buyer, get(path)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notifications.content[0].kind").value("FAILED"))
                .andExpect(jsonPath("$.notifications.content[0].transactionType").value("BOOST_PURCHASE"))
                .andExpect(jsonPath("$.notifications.content[0].recipientRole").value("PAYER"))
                .andExpect(jsonPath("$.notifications.content[0].reason").doesNotExist())
                .andExpect(jsonPath("$.notifications.content[0].recipientId").doesNotExist());
        mvc.perform(as(outsider, get(path).param("recipientId", buyer.getId().toString())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(0));
        for (User other : new User[]{outsider, seller, admin}) {
            mvc.perform(as(other, put(path + "/{id}/read", noticeId))).andExpect(status().isNotFound());
        }
        mvc.perform(as(buyer, put(path + "/{id}/read", noticeId))).andExpect(status().isNoContent());
        var readAt = notices.findById(noticeId).orElseThrow().getReadAt();
        mvc.perform(as(buyer, put(path + "/{id}/read", noticeId))).andExpect(status().isNoContent());
        assertThat(notices.findById(noticeId).orElseThrow().getReadAt()).isEqualTo(readAt);
        assertThat(inbox.inbox(buyer.getEmail(), 0, 10).unreadCount()).isEqualTo(4);
    }

    @Test
    void membershipRemindersRespectTheCurrentDeadlineAndNotifyOncePerTerm() throws Exception {
        User member = createUser(Role.USER);
        User expired = createUser(Role.USER);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant deadline = now.plus(2, ChronoUnit.DAYS);
        Instant until = now.plus(3, ChronoUnit.DAYS);
        var plus = plans.findById("PLUS").orElseThrow();
        member.setMembershipPlan(plus);
        member.setMembershipExpiresAt(deadline);
        users.saveAndFlush(member);
        expired.setMembershipPlan(plus);
        expired.setMembershipExpiresAt(now.minusSeconds(1));
        users.saveAndFlush(expired);

        assertThat(users.findMembershipReminderCandidates(now, until, PageRequest.of(0, 100)))
                .contains(member.getId()).doesNotContain(expired.getId());
        inbox.remindMembership(member.getId(), now, now.plus(1, ChronoUnit.DAYS));
        assertThat(inbox.inbox(member.getEmail(), 0, 10).notifications().content()).isEmpty();
        inbox.remindMembership(member.getId(), now, until);
        inbox.remindMembership(member.getId(), now, until);
        inbox.remindMembership(expired.getId(), now, until);
        assertThat(users.findMembershipReminderCandidates(now, until, PageRequest.of(0, 100)))
                .doesNotContain(member.getId(), expired.getId());
        assertThat(inbox.inbox(expired.getEmail(), 0, 10).notifications().content()).isEmpty();
        mvc.perform(as(member, get("/api/transaction-notifications")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.notifications.content[0].kind").value("MEMBERSHIP_EXPIRING"))
                .andExpect(jsonPath("$.notifications.content[0].deadlineAt").value(deadline.toString()))
                .andExpect(jsonPath("$.notifications.content[0].activity.label").value(plus.getName()));

        member.setMembershipExpiresAt(now.plus(31, ChronoUnit.DAYS));
        users.saveAndFlush(member);
        inbox.remindMembership(member.getId(), now, until);
        inbox.remindMembership(member.getId(), now.plus(29, ChronoUnit.DAYS), now.plus(32, ChronoUnit.DAYS));
        assertThat(inbox.inbox(member.getEmail(), 0, 10).unreadCount()).isEqualTo(2);
    }

    @Test
    void successfulPaymentsShowThePaidPlanAndTheCreditsActuallyGranted() throws Exception {
        var payer = createUser(Role.USER);
        var admin = createUser(Role.ADMIN);
        var plus = createPayment(payer, "PLUS");
        var boost = createPayment(payer, "BOOST");
        payments.confirmByAdmin(plus, admin.getEmail(), "Plus receipt");
        payments.confirmByAdmin(boost, admin.getEmail(), "Boost receipt");
        delivery.deliverBatch(1000);

        var completed = inbox.inbox(payer.getEmail(), 0, 10).notifications().content().stream()
                .filter(item -> item.kind() == TransactionNotification.Kind.SUCCEEDED).toList();
        assertThat(completed).hasSize(2);
        assertThat(completed).filteredOn(item -> item.transactionType() == TransactionType.MEMBERSHIP_PAYMENT)
                .singleElement().satisfies(item -> {
                    assertThat(item.payment().planCode()).isEqualTo("PLUS");
                    assertThat(item.payment().planName()).isNotBlank();
                    assertThat(item.payment().boostCredits()).isEqualTo(5);
                });
        assertThat(completed).filteredOn(item -> item.transactionType() == TransactionType.BOOST_PURCHASE)
                .singleElement().satisfies(item -> {
                    assertThat(item.payment().planCode()).isEqualTo("BOOST");
                    assertThat(item.payment().boostCredits()).isEqualTo(1);
                });
        assertThat(inbox.inbox(admin.getEmail(), 0, 10).notifications().content()).isEmpty();
    }

    @Test
    void failedDeliveryRetriesAfterCommitAndAuditRetentionPreservesBusinessHistory() {
        User payer = createUser(Role.USER);
        User admin = createUser(Role.ADMIN);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            long rolledBack = createPayment(payer, "BOOST");
            assertThat(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, rolledBack).getStatus())
                    .isEqualTo(TransactionStatus.PENDING);
            delivery.deliverBatch(1000);
            status.setRollbackOnly();
        });
        assertThat(inbox.inbox(payer.getEmail(), 0, 10).notifications().totalElements()).isZero();

        long paymentId = createPayment(payer, "BOOST");
        var snapshot = entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, paymentId);
        delivery.deliverBatch(1000);
        payments.confirmByAdmin(paymentId, admin.getEmail(), "Checked once");
        long pending = jdbc.queryForObject("""
                select id from transaction_notifications where transaction_id = ? and kind = 'SUCCEEDED'
                """, Long.class, snapshot.getId());
        var failingRepository = mock(TransactionNotificationRepository.class, delegatesTo(notices));
        doAnswer(call -> {
            notices.publish(pending, call.getArgument(1));
            throw new IllegalStateException("Injected failure after publish");
        }).when(failingRepository).publish(eq(pending), any());
        deliveryAt(Instant.now(), failingRepository).deliverBatch(1000);
        assertThat(notices.findById(pending).orElseThrow().getPublishedAt()).isNull();
        assertThat(inbox.inbox(payer.getEmail(), 0, 10).unreadCount()).isEqualTo(1);
        var confirmed = ledger.findById(snapshot.getId()).orElseThrow();
        assertThat(confirmed.getStatus()).isEqualTo(TransactionStatus.SUCCEEDED);

        delivery.deliverBatch(1000);
        delivery.deliverBatch(1000);
        assertThat(inbox.inbox(payer.getEmail(), 0, 10).notifications().content())
                .extracting(item -> item.kind().name()).containsExactly("SUCCEEDED", "CREATED");
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(1);
        assertThat(ledger.findById(snapshot.getId()).orElseThrow().getVersion()).isEqualTo(confirmed.getVersion());
        assertThat(jdbc.update("""
                update audit_events set created_at = '2000-01-01 00:00:00+00'
                where target_type = 'FINANCIAL_TRANSACTION' and target_id = ?
                """, snapshot.getId().toString())).isEqualTo(2);
        assertThat(retention.purgeExpiredEvents()).isGreaterThanOrEqualTo(2);
        assertThat(jdbc.queryForObject("""
                select count(*) from audit_events where target_type = 'FINANCIAL_TRANSACTION' and target_id = ?
                """, Long.class, snapshot.getId().toString())).isZero();
        assertThat(events.findByTransactionIdOrderByCreatedAtAscIdAsc(snapshot.getId(), PageRequest.of(0, 10))
                .getContent()).extracting(TransactionEvent::getEventType)
                .containsExactly(TransactionEventType.TRANSACTION_CREATED, TransactionEventType.PAYMENT_CONFIRMED);
        assertThat(ledger.findById(snapshot.getId())).isPresent();
        assertThat(inbox.inbox(payer.getEmail(), 0, 10).unreadCount()).isEqualTo(2);
    }

    @Test
    void reminderRechecksStageAndDeadlineAndConcurrentWorkersDeliverOnce() throws Exception {
        User buyer = createUser(Role.USER);
        User seller = createUser(Role.USER);
        long orderId = createOrder(buyer, seller);
        long payerPayment = createPayment(buyer, "PLUS");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var order = expireAt(entry(TransactionReferenceType.ORDER, orderId), now.plusSeconds(600));
        var payment = expireAt(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, payerPayment), now.plusSeconds(240));
        var worker = deliveryAt(now, notices);
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { barrier.await(10, TimeUnit.SECONDS); worker.deliverBatch(1000); return true; });
            var second = executor.submit(() -> { barrier.await(10, TimeUnit.SECONDS); worker.deliverBatch(1000); return true; });
            assertThat(first.get(20, TimeUnit.SECONDS) && second.get(20, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(inbox.inbox(seller.getEmail(), 0, 10).notifications().content())
                .filteredOn(item -> item.kind() == TransactionNotification.Kind.REMIND_SELLER).hasSize(1);
        assertThat(inbox.inbox(buyer.getEmail(), 0, 10).notifications().content())
                .filteredOn(item -> item.kind() == TransactionNotification.Kind.REMIND_PAYER)
                .singleElement().satisfies(item -> assertThat(item.deadlineAt()).isEqualTo(payment.getExpiresAt()));
        var version = ledger.findById(payment.getId()).orElseThrow().getVersion();
        assertThat(version).isEqualTo(payment.getVersion());
        orders.updateStatus(orderId, OrderStatus.CONFIRMED, seller.getEmail(), null);
        expireAt(ledger.findById(order.getId()).orElseThrow(), now.plusSeconds(1800));
        var expired = expireAt(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(seller, "PLUS")), now);
        deliveryAt(now, notices).deliverBatch(1000);
        assertThat(inbox.inbox(buyer.getEmail(), 0, 10).notifications().content())
                .filteredOn(item -> item.kind() == TransactionNotification.Kind.REMIND_BUYER).hasSize(1);
        assertThat(notices.existsByTransactionIdAndKind(expired.getId(), TransactionNotification.Kind.REMIND_PAYER))
                .isFalse();
        assertThat(payments.expire(expired.getReferenceId(), now)).isTrue();
        deliveryAt(now, notices).deliverBatch(1000);
        assertThat(inbox.inbox(seller.getEmail(), 0, 10).notifications().content())
                .filteredOn(item -> item.kind() == TransactionNotification.Kind.TIMED_OUT).hasSize(1);
    }

    private TransactionNotificationDeliveryService deliveryAt(Instant instant, TransactionNotificationRepository repository) {
        return new TransactionNotificationDeliveryService(repository, ledger, Clock.fixed(instant, ZoneOffset.UTC),
                transactionManager, 60, 5);
    }

    @Test
    void participantViewsAreObjectScopedAndUseTheSameLedgerSnapshot() throws Exception {
        User buyer = createUser(Role.USER);
        User seller = createUser(Role.USER);
        User outsider = createUser(Role.USER);
        User admin = createUser(Role.ADMIN);
        long orderId = createOrder(buyer, seller);
        var order = entry(TransactionReferenceType.ORDER, orderId);
        long membershipId = createPayment(buyer, "PLUS");
        var membership = entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, membershipId);
        long boostId = createPayment(buyer, "BOOST");
        createPayment(seller, "PLUS");

        mvc.perform(get("/api/transactions/purchases")).andExpect(status().isUnauthorized());
        mvc.perform(as(buyer, get("/api/transactions/purchases").param("size", "1").param("sort", "AMOUNT_DESC")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(3))
                .andExpect(jsonPath("$.content[0].id").value(order.getId()));
        mvc.perform(as(buyer, get("/api/transactions/purchases")
                        .param("page", "1").param("size", "1").param("sort", "AMOUNT_DESC")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(membership.getId()));
        mvc.perform(as(buyer, get("/api/transactions/purchases")
                        .param("page", "2").param("size", "1").param("sort", "AMOUNT_DESC")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id")
                        .value(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, boostId).getId()));
        mvc.perform(as(buyer, get("/api/transactions/purchases").param("status", "PENDING")
                        .param("type", "MEMBERSHIP_PAYMENT").param("from", membership.getCreatedAt().toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(membership.getId()));

        mvc.perform(as(seller, get("/api/transactions/sales").param("sellerId", outsider.getId().toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(order.getId()));
        mvc.perform(as(buyer, get("/api/transactions/sales")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        for (User viewer : new User[]{buyer, seller}) {
            mvc.perform(as(viewer, get("/api/transactions/{id}", order.getId())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.transactionCode").value(order.getTransactionCode()))
                    .andExpect(jsonPath("$.amount").value(120000))
                    .andExpect(jsonPath("$.status").value("PENDING"))
                    .andExpect(jsonPath("$.pendingStage").value("AWAITING_SELLER"))
                    .andExpect(jsonPath("$.expiresAt").exists())
                    .andExpect(jsonPath("$.version").value(order.getVersion()))
                    .andExpect(jsonPath("$.reconciliation").doesNotExist())
                    .andExpect(jsonPath("$.buyerEmail").doesNotExist())
                    .andExpect(jsonPath("$.buyerPhone").doesNotExist())
                    .andExpect(jsonPath("$.idempotencyKey").doesNotExist());
            mvc.perform(as(viewer, get("/api/transactions/{id}/events", order.getId())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content[0].eventType").value("TRANSACTION_CREATED"))
                    .andExpect(jsonPath("$.content[0].audit").doesNotExist())
                    .andExpect(jsonPath("$.content[0].metadata").doesNotExist());
            mvc.perform(as(viewer, get("/api/orders/{id}", orderId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.transaction.transactionCode").value(order.getTransactionCode()))
                    .andExpect(jsonPath("$.transaction.status").value("PENDING"));
        }

        mvc.perform(as(outsider, get("/api/transactions/purchases").param("payerId", buyer.getId().toString())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(as(outsider, get("/api/transactions/{id}", order.getId())))
                .andExpect(status().isNotFound());
        mvc.perform(as(outsider, get("/api/transactions/{id}/events", order.getId())))
                .andExpect(status().isNotFound());
        mvc.perform(as(seller, get("/api/transactions/{id}", membership.getId())))
                .andExpect(status().isNotFound());
        mvc.perform(as(buyer, get("/api/admin/transactions/{id}", order.getId())))
                .andExpect(status().isForbidden());
        mvc.perform(as(buyer, get("/api/admin/transactions/{id}/events", order.getId())))
                .andExpect(status().isForbidden());
        mvc.perform(as(outsider, get("/api/admin/transactions/summary")))
                .andExpect(status().isForbidden());
        mvc.perform(as(admin, get("/api/admin/transactions/{id}", order.getId())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reconciliation.buyerId").value(buyer.getId()));
    }

    @Test
    void adminSearchHasLiteralMatchingAndValidatedPagingAndDates() throws Exception {
        User payer = createUser(Role.USER);
        User admin = createUser(Role.ADMIN);
        var payment = payments.create(payer.getEmail(), new CreateMembershipPaymentRequest("PLUS", PaymentMethod.MOMO),
                UUID.randomUUID().toString());
        var entry = entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, payment.id());
        User seller = createUser(Role.USER);
        long orderId = createOrder(payer, seller);

        mvc.perform(as(admin, get("/api/admin/transactions").param("query", payment.paymentCode().toLowerCase())
                        .param("status", "PENDING").param("type", "MEMBERSHIP_PAYMENT")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(entry.getId()))
                .andExpect(jsonPath("$.content[0].reconciliation.payerId").value(payer.getId()));
        mvc.perform(as(admin, get("/api/admin/transactions").param("query", "PD-%05d".formatted(orderId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].transactionCode").value("TX-ORD-" + orderId));
        mvc.perform(as(admin, get("/api/admin/transactions").param("query", entry.getTransactionCode().toLowerCase())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(as(admin, get("/api/admin/transactions").param("query", "%_!")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(as(admin, get("/api/admin/transactions").param("query", entry.getTransactionCode())
                        .param("to", entry.getCreatedAt().toString())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(as(admin, get("/api/admin/transactions/{id}", entry.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reconciliation.transferCode").value(payment.paymentCode()))
                .andExpect(jsonPath("$.bankAccountNumber").doesNotExist());

        mvc.perform(as(payer, get("/api/transactions/purchases").param("size", "101")))
                .andExpect(status().isBadRequest());
        mvc.perform(as(payer, get("/api/transactions/purchases").param("page", "-1")))
                .andExpect(status().isBadRequest());
        mvc.perform(as(payer, get("/api/transactions/purchases").param("sort", "payerId")))
                .andExpect(status().isBadRequest());
        mvc.perform(as(admin, get("/api/admin/transactions").param("from", "bad-date")))
                .andExpect(status().isBadRequest());
        mvc.perform(as(admin, get("/api/admin/transactions").param("from", "2022-06-02T00:00:00Z")
                        .param("to", "2022-06-01T00:00:00Z")))
                .andExpect(status().isBadRequest());
        mvc.perform(as(admin, get("/api/admin/transactions/{id}", Long.MAX_VALUE)))
                .andExpect(status().isNotFound());
    }

    @Test
    void summaryUsesCompletionRangeAndKeepsGmvAndRevenueSeparateByCurrency() throws Exception {
        User admin = createUser(Role.ADMIN);
        Instant from = Instant.parse("2022-05-31T17:00:00Z"); // June 1 at midnight in Vietnam
        Instant to = from.plusSeconds(86400);
        saveForSummary(701001, TransactionType.ORDER_PAYMENT, TransactionStatus.SUCCEEDED, "VND", 120000, from);
        saveForSummary(701002, TransactionType.MEMBERSHIP_PAYMENT, TransactionStatus.SUCCEEDED, "VND", 29000, from);
        saveForSummary(701003, TransactionType.BOOST_PURCHASE, TransactionStatus.SUCCEEDED, "VND", 39000, from);
        saveForSummary(701004, TransactionType.BOOST_PURCHASE, TransactionStatus.SUCCEEDED, "USD", 25, from);
        saveForSummary(701005, TransactionType.ORDER_PAYMENT, TransactionStatus.FAILED, "VND", 400000, from);
        saveForSummary(701006, TransactionType.ORDER_PAYMENT, TransactionStatus.REFUNDED, "VND", 500000, from);
        saveForSummary(701007, TransactionType.ORDER_PAYMENT, TransactionStatus.SUCCEEDED, "VND", 600000, to);
        saveForSummary(701008, TransactionType.ORDER_PAYMENT, TransactionStatus.SUCCEEDED, "VND", 700000,
                from.minusSeconds(1));
        saveForSummary(701009, TransactionType.BOOST_PURCHASE, TransactionStatus.SUCCEEDED, "VND", 9000, to);

        mvc.perform(as(admin, get("/api/admin/transactions/summary")
                        .param("from", from.toString()).param("to", to.toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trendGranularity").value("DAY"))
                .andExpect(jsonPath("$.currencies.length()").value(2))
                .andExpect(jsonPath("$.currencies[0].currency").value("USD"))
                .andExpect(jsonPath("$.currencies[0].platformRevenue").value(25))
                .andExpect(jsonPath("$.currencies[0].gmv").value(0))
                .andExpect(jsonPath("$.currencies[1].currency").value("VND"))
                .andExpect(jsonPath("$.currencies[1].gmv").value(120000))
                .andExpect(jsonPath("$.currencies[1].platformRevenue").value(68000))
                .andExpect(jsonPath("$.currencies[1].membershipRevenue").value(29000))
                .andExpect(jsonPath("$.currencies[1].boostRevenue").value(39000))
                .andExpect(jsonPath("$.currencies[1].completedOrders").value(1))
                .andExpect(jsonPath("$.currencies[0].revenueTrend[0].date").value("2022-06-01"))
                .andExpect(jsonPath("$.currencies[0].revenueTrend[0].amount").value(25))
                .andExpect(jsonPath("$.currencies[1].revenueTrend.length()").value(1))
                .andExpect(jsonPath("$.currencies[1].revenueTrend[0].date").value("2022-06-01"))
                .andExpect(jsonPath("$.currencies[1].revenueTrend[0].amount").value(68000));
        mvc.perform(as(admin, get("/api/admin/transactions/summary").param("to", "2000-01-01T00:00:00Z")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.currencies.length()").value(0));
        mvc.perform(as(admin, get("/api/admin/transactions/summary")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trendGranularity").value("MONTH"))
                .andExpect(jsonPath("$.currencies[0].revenueTrend[0].date").value("2022-06-01"))
                .andExpect(jsonPath("$.currencies[0].revenueTrend[0].amount").value(25));
    }

    @Test
    void adminActionsRequireReasonAndUseTheSameAuditedDomainTransitions() throws Exception {
        User payer = createUser(Role.USER);
        User admin = createUser(Role.ADMIN);
        long boostId = createPayment(payer, "BOOST");
        var boost = entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, boostId);
        String requestId = "ledger-" + UUID.randomUUID();
        mvc.perform(action(payer, boost.getId(), "confirm", "{\"reason\":\"Transferred\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(action(admin, boost.getId(), "confirm", "{\"reason\":\" \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(action(admin, boost.getId(), "confirm", "{\"reason\":\"Bank statement checked\"}")
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, requestId))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        mvc.perform(action(admin, boost.getId(), "confirm", "{\"reason\":\"Bank statement checked\"}"))
                .andExpect(status().isOk());
        mvc.perform(action(admin, boost.getId(), "confirm", "{\"reason\":\"Changed reason\"}"))
                .andExpect(status().isConflict());
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(1);
        assertThat(audit.findByRequestIdOrderByIdAsc(requestId)).anySatisfy(event -> {
            assertThat(event.getEventType()).isEqualTo(AuditEventType.FINANCIAL_TRANSACTION_SUCCEEDED);
            assertThat(event.getMetadata()).containsEntry("actionReason", "Bank statement checked")
                    .containsEntry("actorRole", "ADMIN").containsEntry("fromStatus", "PENDING")
                    .containsEntry("eventType", "PAYMENT_CONFIRMED");
        });
        mvc.perform(as(admin, get("/api/admin/transactions/{id}/events", boost.getId())
                        .param("page", "1").param("size", "1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].eventType").value("PAYMENT_CONFIRMED"))
                .andExpect(jsonPath("$.content[0].audit.actorUserId").value(admin.getId()))
                .andExpect(jsonPath("$.content[0].audit.reason").value("Bank statement checked"));

        var rejected = entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(payer, "PLUS"));
        mvc.perform(action(admin, rejected.getId(), "reject",
                        "{\"reason\":\"Credited amount differs\",\"reasonCode\":\"PAYMENT_MISMATCH\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.reasonCode").value("PAYMENT_MISMATCH"));
        mvc.perform(as(payer, get("/api/transactions/{id}", rejected.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reasonCode").value("PAYMENT_MISMATCH"))
                .andExpect(jsonPath("$.reconciliation").doesNotExist());

        var cancelled = entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(payer, "PLUS"));
        mvc.perform(action(admin, cancelled.getId(), "cancel", "{\"reason\":\"Duplicate invoice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.reasonCode").value("ADMIN_CANCELLED"));

        var expired = entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(payer, "PLUS"));
        expired.setExpiresAt(Instant.now().minusSeconds(60));
        ledger.saveAndFlush(expired);
        mvc.perform(as(admin, get("/api/admin/transactions/{id}", expired.getId())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.reasonCode").value("TIMEOUT"));
        mvc.perform(action(admin, expired.getId(), "confirm", "{\"reason\":\"Late receipt\"}"))
                .andExpect(status().isConflict());
        assertThat(ledger.findById(expired.getId()).orElseThrow().getReasonCode()).isEqualTo(TransactionReasonCode.TIMEOUT);
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(1);

        long orderId = createOrder(payer, createUser(Role.USER));
        var order = entry(TransactionReferenceType.ORDER, orderId);
        mvc.perform(action(admin, order.getId(), "reject", "{\"reason\":\"Order issue\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(action(admin, order.getId(), "confirm", "{\"reason\":\"Seller approved\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROCESSING"));
        mvc.perform(action(admin, order.getId(), "complete", "{\"reason\":\"Buyer received the item\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
    }

    @Test
    void expiredReadsRespectOwnershipAndApplyFailedBeforeFilteringAndPagination() throws Exception {
        User payer = createUser(Role.USER);
        User stranger = createUser(Role.USER);
        var older = expireAt(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(payer, "PLUS")),
                Instant.now().minusSeconds(60));
        var newer = expireAt(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(payer, "BOOST")),
                Instant.now().minusSeconds(60));
        var future = entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(payer, "PLUS"));

        mvc.perform(as(stranger, get("/api/transactions/{id}/events", newer.getId())))
                .andExpect(status().isNotFound());
        mvc.perform(as(stranger, get("/api/membership/payments/{id}", newer.getReferenceId())))
                .andExpect(status().isNotFound());
        assertThat(ledger.findById(newer.getId()).orElseThrow().getStatus()).isEqualTo(TransactionStatus.PENDING);

        mvc.perform(as(payer, get("/api/transactions/purchases").param("status", "PENDING")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(future.getId()));
        mvc.perform(as(payer, get("/api/transactions/purchases").param("status", "FAILED").param("size", "1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].id").value(newer.getId()))
                .andExpect(jsonPath("$.content[0].status").value("FAILED"))
                .andExpect(jsonPath("$.content[0].reasonCode").value("TIMEOUT"));
        assertThat(ledger.findById(older.getId()).orElseThrow().getStatus()).isEqualTo(TransactionStatus.PENDING);
        mvc.perform(as(payer, get("/api/transactions/purchases").param("status", "FAILED")
                        .param("size", "1").param("page", "1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].id").value(older.getId()));
        mvc.perform(as(payer, get("/api/transactions/{id}/events", newer.getId())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[1].eventType").value("TRANSACTION_TIMED_OUT"));
        assertTimeoutOnce(newer);
        assertTimeoutOnce(older);
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isZero();
    }

    @Test
    void legacyReadsAndIdempotentCreationReplayReloadTheTimedOutDomainState() throws Exception {
        User buyer = createUser(Role.USER);
        User seller = createUser(Role.USER);
        Long orderId = createOrder(buyer, seller);
        var order = expireAt(entry(TransactionReferenceType.ORDER, orderId), Instant.now().minusSeconds(60));
        mvc.perform(as(seller, get("/api/orders/sales/pending")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(as(buyer, get("/api/orders/{id}", orderId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.transaction.reasonCode").value("TIMEOUT"));
        assertTimeoutOnce(order);

        String key = UUID.randomUUID().toString();
        var payment = payments.create(buyer.getEmail(), new CreateMembershipPaymentRequest("PLUS", PaymentMethod.QR),
                key);
        var transaction = expireAt(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, payment.id()),
                Instant.now().minusSeconds(60));
        var historyPayment = expireAt(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(buyer, "BOOST")),
                Instant.now().minusSeconds(60));
        mvc.perform(as(buyer, post("/api/membership/payments").header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"planCode\":\"PLUS\",\"paymentMethod\":\"QR\"}")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(payment.id()))
                .andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.qrImageUrl").doesNotExist());
        mvc.perform(as(buyer, get("/api/membership/payments")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("FAILED"))
                .andExpect(jsonPath("$[1].status").value("FAILED"));
        assertTimeoutOnce(transaction);
        assertTimeoutOnce(historyPayment);
    }

    @Test
    void schedulerBatchCascadesOrderAndPaymentAndIsolatesFailedCandidates() {
        var cutoff = Instant.parse("2004-01-01T00:00:00Z");
        User buyer = createUser(Role.USER);
        User seller = createUser(Role.USER);
        long orderId = createOrder(buyer, seller);
        long productId = orders.updateStatus(orderId, OrderStatus.CONFIRMED, seller.getEmail(), null).productId();
        var order = expireAt(entry(TransactionReferenceType.ORDER, orderId), cutoff);
        var payment = expireAt(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(buyer, "BOOST")),
                cutoff.minusSeconds(1));
        var orphan = new FinancialTransaction();
        orphan.setReferenceType(TransactionReferenceType.MEMBERSHIP_PAYMENT);
        orphan.setReferenceId(Long.MAX_VALUE);
        orphan.setTransactionCode("TX-TEST-ORPHAN");
        orphan.setType(TransactionType.BOOST_PURCHASE);
        orphan.setPayerId(buyer.getId());
        orphan.setPaymentMethod(TransactionPaymentMethod.QR);
        orphan.setAmount(BigDecimal.ONE);
        orphan.setStatus(TransactionStatus.PENDING);
        orphan.setPendingStage(TransactionPendingStage.AWAITING_PAYMENT_CONFIRMATION);
        orphan.setCreatedAt(cutoff.minusSeconds(60));
        orphan.setUpdatedAt(cutoff.minusSeconds(60));
        expireAt(orphan, cutoff.minusSeconds(2));
        try {
            assertThat(timeouts.runBatch(cutoff, 2)).isEqualTo(new TransactionTimeoutService.BatchResult(2, 1, 1));
            assertThat(ledger.findById(order.getId()).orElseThrow().getStatus()).isEqualTo(TransactionStatus.PROCESSING);
            assertThat(timeouts.runBatch(cutoff, 2)).isEqualTo(new TransactionTimeoutService.BatchResult(2, 1, 1));
        } finally {
            ledger.deleteById(orphan.getId());
        }
        assertThat(timeouts.runBatch(cutoff, 2)).isEqualTo(new TransactionTimeoutService.BatchResult(0, 0, 0));
        assertThat(products.findById(productId).orElseThrow().getListingStatus()).isEqualTo(ListingStatus.PUBLISHED);
        assertThat(orders.findById(orderId, buyer.getEmail()).status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(payments.findOne(buyer.getEmail(), payment.getReferenceId()).status()).isEqualTo(PaymentStatus.FAILED);
        assertThat(users.findById(buyer.getId()).orElseThrow().getBoostBalance()).isZero();
        assertTimeoutOnce(order);
        assertTimeoutOnce(payment);
    }

    @Test
    void competingSchedulerRunsWriteOneTimeoutAndRecheckChangedDeadlines() throws Exception {
        Instant cutoff = Instant.parse("2005-01-01T00:00:00Z");
        User payer = createUser(Role.USER);
        var due = expireAt(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(payer, "PLUS")), cutoff);
        var moved = expireAt(entry(TransactionReferenceType.MEMBERSHIP_PAYMENT, createPayment(payer, "BOOST")),
                cutoff.minusSeconds(1));
        var snapshot = ledger.findDue(TransactionStatus.PENDING, cutoff, PageRequest.of(0, 10));
        assertThat(snapshot).anyMatch(item -> item.id().equals(moved.getId()));
        expireAt(moved, cutoff.plusSeconds(1));
        assertThat(payments.expire(moved.getReferenceId(), cutoff)).isFalse();

        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return timeouts.runBatch(cutoff, 2);
            });
            var second = executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return timeouts.runBatch(cutoff, 2);
            });
            var a = first.get(20, TimeUnit.SECONDS);
            var b = second.get(20, TimeUnit.SECONDS);
            assertThat(a.expired() + b.expired()).isEqualTo(1);
            assertThat(a.failed() + b.failed()).isZero();
        }
        assertTimeoutOnce(due);
        assertThat(ledger.findById(moved.getId()).orElseThrow().getStatus()).isEqualTo(TransactionStatus.PENDING);
        assertThat(timeouts.runBatch(cutoff.plusSeconds(1), 2).expired()).isEqualTo(1);
        assertTimeoutOnce(moved);
        verifyDeadlineIndexOnPostgres();
    }

    private void verifyDeadlineIndexOnPostgres() {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            if (!connection.getMetaData().getDatabaseProductName().equals("PostgreSQL")) return null;
            try (var statement = connection.createStatement()) {
                statement.execute("set enable_seqscan = off");
                try (var rows = statement.executeQuery("""
                        explain select id, reference_type, reference_id, expires_at from financial_transactions
                        where status = 'PENDING' and expires_at <= timestamptz '2005-01-01T00:00:00Z'
                        order by expires_at, id limit 100
                        """)) {
                    var plan = new ArrayList<String>();
                    while (rows.next()) plan.add(rows.getString(1));
                    assertThat(String.join("\n", plan)).contains("idx_financial_transactions_deadline");
                } finally {
                    statement.execute("reset enable_seqscan");
                }
            }
            return null;
        });
    }

    private FinancialTransaction expireAt(FinancialTransaction transaction, Instant deadline) {
        transaction.setExpiresAt(deadline);
        return ledger.saveAndFlush(transaction);
    }

    private void assertTimeoutOnce(FinancialTransaction entry) {
        assertThat(events.findByTransactionIdOrderByCreatedAtAscIdAsc(entry.getId(), PageRequest.of(0, 20)))
                .filteredOn(event -> event.getEventType() == TransactionEventType.TRANSACTION_TIMED_OUT).hasSize(1);
        assertThat(jdbc.queryForObject("""
                select count(*) from audit_events
                where event_type = 'FINANCIAL_TRANSACTION_TIMED_OUT' and target_id = ?
                """, Long.class, entry.getId().toString())).isEqualTo(1L);
    }

    private MockHttpServletRequestBuilder action(User actor, Long id, String action, String body) {
        return as(actor, post("/api/admin/transactions/{id}/{action}", id, action)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private MockHttpServletRequestBuilder as(User user, MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + jwt.generateToken(user));
    }

    private User createUser(Role role) {
        User user = new User();
        user.setEmail(UUID.randomUUID() + "@transaction.test");
        user.setPasswordHash("test-only");
        user.setRole(role);
        return users.saveAndFlush(user);
    }

    private long createOrder(User buyer, User seller) {
        Product product = new Product();
        product.setOwner(seller);
        product.setTitle("Ledger item");
        product.setBrand("PADO");
        product.setCategory("Coat");
        product.setSize("M");
        product.setColor("Black");
        product.setCondition("Used");
        product.setDescription("Ledger test fixture");
        product.setSellerLocation("HCMC");
        product.setPrice(BigDecimal.valueOf(120000));
        product.getDeliveryOptions().add(DeliveryType.MEETUP);
        long id = products.saveAndFlush(product).getId();
        return orders.create(new CreateOrderRequest(id, DeliveryType.MEETUP,
                "Buyer", "123456789", null, "HCMC", null, null, null),
                buyer.getEmail(), UUID.randomUUID().toString()).id();
    }

    private long createPayment(User user, String plan) {
        return payments.create(user.getEmail(), new CreateMembershipPaymentRequest(plan, PaymentMethod.MOMO),
                UUID.randomUUID().toString()).id();
    }

    private FinancialTransaction entry(TransactionReferenceType reference, long id) {
        return ledger.findByReferenceTypeAndReferenceId(reference, id).orElseThrow();
    }

    private void saveForSummary(long referenceId, TransactionType type, TransactionStatus state,
                                String currency, long amount, Instant timestamp) {
        var transaction = new FinancialTransaction();
        boolean order = type == TransactionType.ORDER_PAYMENT;
        transaction.setTransactionCode("TX-API-TEST-" + referenceId);
        transaction.setReferenceId(referenceId);
        transaction.setReferenceType(order ? TransactionReferenceType.ORDER : TransactionReferenceType.MEMBERSHIP_PAYMENT);
        transaction.setType(type);
        transaction.setStatus(state);
        transaction.setPaymentMethod(order ? TransactionPaymentMethod.OFF_PLATFORM : TransactionPaymentMethod.QR);
        transaction.setPayerId(700001L);
        if (order) {
            transaction.setBuyerId(700001L);
            transaction.setSellerId(700002L);
            transaction.setPayeeId(700002L);
        }
        transaction.setCurrency(currency);
        transaction.setAmount(BigDecimal.valueOf(amount));
        transaction.setCreatedAt(timestamp.minusSeconds(7 * 86400));
        transaction.setUpdatedAt(timestamp);
        if (state == TransactionStatus.FAILED) {
            transaction.setFailedAt(timestamp);
            transaction.setReasonCode(TransactionReasonCode.TIMEOUT);
        } else {
            transaction.setCompletedAt(timestamp);
            if (state == TransactionStatus.REFUNDED) transaction.setRefundedAt(timestamp.plusSeconds(1));
        }
        ledger.saveAndFlush(transaction);
    }
}
