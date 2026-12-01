package com.oneforall.padobackend;

import com.oneforall.padobackend.config.TransactionLedgerSchemaFilterProvider;
import com.oneforall.padobackend.dto.CreateMembershipPaymentRequest;
import com.oneforall.padobackend.dto.CreateOrderRequest;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.PaymentMethod;
import com.oneforall.padobackend.entity.PaymentStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.TransactionReasonCode;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.entity.TransactionType;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ForbiddenException;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.TransactionEventRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.MembershipPaymentService;
import com.oneforall.padobackend.service.OrderService;
import com.oneforall.padobackend.service.TransactionLedgerMigrationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Opt-in integration gate. Uses two disposable PostgreSQL databases on loopback only.
@EnabledIfSystemProperty(named = "pado.phase1.postgres.port", matches = "[0-9]{1,5}")
class TransactionLedgerPostgresGate {
    private static final String CLEAN_DB = "pado_p007_phase1_test";
    private static final String LEGACY_DB = "pado_p007_phase1_legacy_test";
    private static final String USER = "pado";
    private static final String PASSWORD = "pado_phase1_test";
    private static final String VERSION = TransactionLedgerMigrationService.VERSION;
    private static final String DOMAIN_VERSION = TransactionLedgerMigrationService.INTEGRATION_VERSION;
    private static final Instant NOW = Instant.parse("2026-11-30T18:00:00Z");
    private static final Instant LEGACY_CREATED = Instant.parse("2020-01-01T00:00:00Z");
    private static final Instant LEGACY_UPDATED = Instant.parse("2020-01-02T00:00:00Z");

    @Test
    void cleanSchemaConcurrentMigrationAndRestart() throws Exception {
        var jdbc = freshDatabase(CLEAN_DB);
        try (var context = start(CLEAN_DB, false)) {
            assertThat(relation(jdbc, "financial_transactions")).isNull();
            assertThat(relation(jdbc, "transaction_events")).isNull();
            assertThat(relation(jdbc, "transaction_notifications")).isNull();
            var service = context.getBean(TransactionLedgerMigrationService.class);
            var barrier = new CyclicBarrier(2);
            try (var threads = Executors.newFixedThreadPool(2)) {
                var first = threads.submit(() -> {
                    barrier.await(15, TimeUnit.SECONDS);
                    return service.migrateIfNeeded();
                });
                var second = threads.submit(() -> {
                    barrier.await(15, TimeUnit.SECONDS);
                    return service.migrateIfNeeded();
                });
                assertThat(first.get(45, TimeUnit.SECONDS).isPresent()
                        ^ second.get(45, TimeUnit.SECONDS).isPresent()).isTrue();
            }
            assertThat(count(jdbc, "financial_transactions")).isZero();
            assertThat(count(jdbc, "transaction_events")).isZero();
            assertSingleMarkerAndAudit(jdbc);
            assertThat(jdbc.queryForObject("""
                    select count(*) from pg_class where relnamespace = 'public'::regnamespace
                    and relname in ('financial_transactions', 'transaction_events') and relrowsecurity
                    """, Long.class)).isEqualTo(2L);
            service.migrateIntegrationIfNeeded().orElseThrow();
            var notificationBarrier = new CyclicBarrier(2);
            try (var threads = Executors.newFixedThreadPool(2)) {
                Callable<Boolean> migrate = () -> {
                    notificationBarrier.await(15, TimeUnit.SECONDS);
                    return service.migrateNotificationsIfNeeded();
                };
                var first = threads.submit(migrate);
                var second = threads.submit(migrate);
                assertThat(first.get(45, TimeUnit.SECONDS) ^ second.get(45, TimeUnit.SECONDS)).isTrue();
            }
        }
        try (var context = start(CLEAN_DB, true)) {
            assertSingleMarkerAndAudit(jdbc);
            assertThat(context.getBean(FinancialTransactionRepository.class).count()).isZero();
            assertDomainMarker(jdbc);
            assertThat(count(jdbc, "transaction_notifications")).isZero();
            assertThat(jdbc.queryForObject("""
                    select count(*) from app_schema_migrations where version = ?
                    """, Long.class, TransactionLedgerMigrationService.NOTIFICATIONS_VERSION)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("""
                    select relrowsecurity from pg_class where oid = 'public.transaction_notifications'::regclass
                    """, Boolean.class)).isTrue();
            exercisePaymentRaces(context, jdbc);
            exerciseOrderRaces(context, jdbc);
        }
    }

    @Test
    void legacyStartupRollsBackInvalidDataThenBackfillsExactlyOnce() {
        var jdbc = freshDatabase(LEGACY_DB);
        try (var ignored = start(LEGACY_DB, false)) {
            insertOrder(jdbc, "PENDING", 100);
            insertOrder(jdbc, "CONFIRMED", 200);
            insertOrder(jdbc, "COMPLETED", 300);
            insertOrder(jdbc, "CANCELLED", 400);
            insertPayment(jdbc, "BOOST", "PAID", "QR", 39000, "PAID-BOOST");
            jdbc.execute("""
                    insert into boost_ledger_entries (
                        user_id, entry_type, source_type, delta, balance_before, balance_after,
                        source_reference, operation_key, created_at
                    )
                    select user_id, 'CREDIT', 'MEMBERSHIP_PAYMENT', 5, 0, 5,
                        cast(id as text), 'MEMBERSHIP_PAYMENT:' || id, created_at
                    from membership_payments where payment_code = 'PAID-BOOST'
                    """);
            insertPayment(jdbc, "PLUS", "PENDING", "QR", 29000, "PENDING-PLUS");
            insertPayment(jdbc, "BOOST", "PENDING", "MOMO", 39000, "PENDING-BOOST");
            insertPayment(jdbc, "PLUS", "PAID", "QR", 29000, "PAID-PLUS");
            insertPayment(jdbc, "MISSING", "CANCELLED", "QR", -1, "CANCELLED-UNKNOWN");
            jdbc.execute("""
                    alter table audit_events drop constraint audit_events_event_type_check,
                    add constraint audit_events_event_type_check check
                        (event_type <> 'FINANCIAL_TRANSACTION_BACKFILLED')
                    """);
        }

        assertThatThrownBy(() -> start(LEGACY_DB, true).close())
                .hasStackTraceContaining("ck_financial_transactions_values");
        assertThat(relation(jdbc, "financial_transactions")).isNull();
        assertThat(relation(jdbc, "transaction_events")).isNull();
        assertThat(jdbc.queryForObject("select count(*) from app_schema_migrations where version = ?",
                Long.class, VERSION)).isZero();
        assertThat(jdbc.queryForObject("""
                select pg_get_constraintdef(oid) from pg_constraint
                where conrelid = 'audit_events'::regclass and conname = 'audit_events_event_type_check'
                """, String.class)).contains("<>");

        jdbc.update("update membership_payments set amount = 12000 where payment_code = 'CANCELLED-UNKNOWN'");
        try (var context = start(LEGACY_DB, false)) {
            insertOrder(jdbc, "PENDING", 500);
            jdbc.update("update purchase_orders set seller_id = 44 where total_amount = 500");
            insertPayment(jdbc, "PLUS", "PENDING", "QR", 29000, "DRIFTED-PLUS");
            jdbc.update("update membership_payments set user_id = 55 where payment_code = 'DRIFTED-PLUS'");
            context.getBean(TransactionLedgerMigrationService.class).migrateIfNeeded().orElseThrow();
            jdbc.update("update purchase_orders set status = 'CONFIRMED' where total_amount = 500");
            jdbc.update("update membership_payments set status = 'PAID' where payment_code = 'DRIFTED-PLUS'");
            insertPayment(jdbc, "BOOST", "PENDING", "QR", 39000, "POST-V1-BOOST");
            jdbc.update("update membership_payments set user_id = 55 where payment_code = 'POST-V1-BOOST'");
        }
        try (var context = start(LEGACY_DB, true)) {
            assertSingleMarkerAndAudit(jdbc);
            assertDomainMarker(jdbc);
            var transactionRepo = context.getBean(FinancialTransactionRepository.class);
            var eventRepo = context.getBean(TransactionEventRepository.class);
            assertThat(transactionRepo.count()).isEqualTo(12L);
            assertThat(count(jdbc, "transaction_events")).isEqualTo(14L);
            assertThat(count(jdbc, "boost_ledger_entries")).isEqualTo(1L);
            assertThat(count(jdbc, "transaction_notifications")).isZero();

            Instant cutover = jdbc.queryForObject("select applied_at from app_schema_migrations where version = ?",
                    OffsetDateTime.class, VERSION).toInstant();
            var orders = transactionRepo
                    .findByTypeAndSellerIdOrderByCreatedAtDescIdDesc(TransactionType.ORDER_PAYMENT, 22L,
                            PageRequest.of(0, 4)).getContent();
            assertThat(orders).extracting(t -> t.getStatus().name())
                    .containsExactly("CANCELLED", "SUCCEEDED", "PROCESSING", "PENDING");
            assertThat(orders.get(0).getCancelledAt()).isEqualTo(LEGACY_UPDATED);
            assertThat(orders.get(1).getCompletedAt()).isEqualTo(LEGACY_UPDATED);
            assertThat(orders.get(2).getExpiresAt()).isEqualTo(cutover.plus(Duration.ofDays(7)));
            assertThat(orders.get(3).getExpiresAt()).isEqualTo(cutover.plus(Duration.ofHours(24)));
            assertThat(orders.get(3).getCreatedAt()).isEqualTo(LEGACY_CREATED);
            assertThat(transactionRepo.findByReferenceTypeAndReferenceId(TransactionReferenceType.ORDER,
                    orders.get(3).getReferenceId())).map(t -> t.getId()).contains(orders.get(3).getId());
            assertThat(eventRepo.findByTransactionIdOrderByCreatedAtAscIdAsc(
                    orders.get(2).getId(), PageRequest.of(0, 2))).singleElement().satisfies(event -> {
                        assertThat(event.getMetadata()).containsEntry("reservationMismatch", true);
                        assertThat(event.getFromStatus()).isNull();
                        assertThat(event.getActorRole().name()).isEqualTo("SYSTEM");
                    });

            var payments = transactionRepo.findByPayerIdOrderByCreatedAtDescIdDesc(33L, PageRequest.of(0, 2));
            assertThat(payments.getTotalElements()).isEqualTo(5);
            assertThat(payments.getContent()).extracting(t -> t.getStatus().name())
                    .containsExactly("CANCELLED", "SUCCEEDED");
            assertThat(payments.getContent().get(1).getCompletedAt()).isEqualTo(LEGACY_CREATED);
            assertThat(payments.getContent().getFirst().getCancelledAt()).isEqualTo(LEGACY_CREATED);
            assertThat(eventRepo.findByTransactionIdOrderByCreatedAtAscIdAsc(
                    payments.getContent().getFirst().getId(), PageRequest.of(0, 2))).singleElement()
                    .satisfies(event -> assertThat(event.getMetadata())
                            .containsEntry("classification", "MISSING_PLAN")
                            .containsEntry("terminalTimestampInferred", true));
            assertThat(eventRepo.findByTransactionIdOrderByCreatedAtAscIdAsc(
                    payments.getContent().get(1).getId(), PageRequest.of(0, 2))).singleElement()
                    .satisfies(event -> assertThat(event.getMetadata()).containsEntry("boostCreditCheck", "MISSING"));
            var pending = transactionRepo.findByPayerIdOrderByCreatedAtDescIdDesc(33L, PageRequest.of(1, 2));
            assertThat(pending.getContent()).extracting(t -> t.getType())
                    .containsExactly(TransactionType.BOOST_PURCHASE, TransactionType.MEMBERSHIP_PAYMENT);
            assertThat(pending.getContent().get(0).getExpiresAt()).isEqualTo(cutover.plus(Duration.ofMinutes(32)));
            assertThat(pending.getContent().get(1).getExpiresAt()).isEqualTo(cutover.plus(Duration.ofMinutes(31)));
            var paidBoost = transactionRepo.findByPayerIdOrderByCreatedAtDescIdDesc(33L, PageRequest.of(2, 2))
                    .getContent().getFirst();
            assertThat(paidBoost.getType()).isEqualTo(TransactionType.BOOST_PURCHASE);
            assertThat(eventRepo.findByTransactionIdOrderByCreatedAtAscIdAsc(paidBoost.getId(), PageRequest.of(0, 2)))
                    .singleElement().satisfies(event -> assertThat(event.getMetadata())
                            .containsEntry("boostCreditCheck", "OK"));
            assertThat(jdbc.queryForObject("""
                    select status from membership_payments where payment_code = 'PAID-PLUS'
                    """, String.class)).isEqualTo("PAID");
            assertThat(transactionRepo.findByTypeAndSellerIdOrderByCreatedAtDescIdDesc(
                    TransactionType.ORDER_PAYMENT, 44L, PageRequest.of(0, 1))).singleElement()
                    .satisfies(t -> assertThat(t.getStatus()).isEqualTo(TransactionStatus.PROCESSING));
            assertThat(transactionRepo.findByPayerIdOrderByCreatedAtDescIdDesc(55L, PageRequest.of(0, 2)))
                    .extracting(t -> t.getStatus()).containsExactly(TransactionStatus.PENDING, TransactionStatus.SUCCEEDED);
            assertThat(jdbc.queryForObject("""
                    select count(*) from transaction_events where metadata->>'legacyCutover' = 'true'
                    """, Long.class)).isEqualTo(2L);
            assertThatThrownBy(() -> jdbc.update("""
                    update financial_transactions set pending_stage = null where status = 'PENDING'
                    """)).isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.update("""
                    update financial_transactions set reference_id = ?
                    where id = ?
                    """, orders.get(2).getReferenceId(), orders.get(3).getId()))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.update("delete from transaction_events"))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        try (var ignored = start(LEGACY_DB, true)) {
            assertSingleMarkerAndAudit(jdbc);
            assertDomainMarker(jdbc);
            assertThat(count(jdbc, "financial_transactions")).isEqualTo(12L);
            assertThat(count(jdbc, "transaction_events")).isEqualTo(14L);
            assertThat(count(jdbc, "boost_ledger_entries")).isEqualTo(1L);
        }
    }

    private static JdbcTemplate freshDatabase(String database) {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(url(database), USER, PASSWORD));
        assertThat(relation(jdbc, "purchase_orders"))
                .as("The PostgreSQL gate requires a fresh disposable database").isNull();
        return jdbc;
    }

    private static String relation(JdbcTemplate jdbc, String table) {
        return jdbc.queryForObject("select cast(to_regclass(?) as text)", String.class, "public." + table);
    }

    private static long count(JdbcTemplate jdbc, String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    private static void assertSingleMarkerAndAudit(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("select count(*) from app_schema_migrations where version = ?",
                Long.class, VERSION)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
                select count(*) from audit_events where event_type = 'FINANCIAL_TRANSACTION_BACKFILLED'
                and target_id = ?
                """, Long.class, VERSION)).isEqualTo(1L);
    }

    private static void assertDomainMarker(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("select count(*) from app_schema_migrations where version = ?",
                Long.class, DOMAIN_VERSION)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
                select count(*) from audit_events where event_type = 'FINANCIAL_TRANSACTION_BACKFILLED'
                and target_id = ?
                """, Long.class, DOMAIN_VERSION)).isEqualTo(1L);
    }

    private static void exercisePaymentRaces(ConfigurableApplicationContext context, JdbcTemplate jdbc) throws Exception {
        var service = context.getBean(MembershipPaymentService.class);
        var users = context.getBean(UserRepository.class);
        User payer = saveUser(users, "payer-phase2@test.invalid");
        String email = payer.getEmail();
        var boost = new CreateMembershipPaymentRequest("BOOST", PaymentMethod.MOMO);
        var plus = new CreateMembershipPaymentRequest("PLUS", PaymentMethod.MOMO);
        var creations = race(() -> service.create(email, boost, "boost-attempt"),
                () -> service.create(email, boost, "boost-attempt"));
        Long paymentId = creations.getFirst().id();
        assertThat(creations.getLast().id()).isEqualTo(paymentId);
        assertThatThrownBy(() -> service.create(email, plus, "boost-attempt")).isInstanceOf(ConflictException.class);
        assertThat(race(() -> service.confirmMock(email, paymentId), () -> service.confirmMock(email, paymentId)))
                .allSatisfy(result -> assertThat(result.payment().status()).isEqualTo(PaymentStatus.PAID));
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(5);
        assertThat(eventCount(jdbc, "TX-PAY-" + paymentId, "TRANSACTION_CREATED")).isEqualTo(1);
        assertThat(eventCount(jdbc, "TX-PAY-" + paymentId, "PAYMENT_CONFIRMED")).isEqualTo(1);
        assertThat(count(jdbc, "boost_ledger_entries")).isEqualTo(1);

        long distinctA = service.create(email, boost, "second-attempt").id();
        long distinctB = service.create(email, boost, "third-attempt").id();
        race(() -> service.confirmMock(email, distinctA), () -> service.confirmMock(email, distinctB));
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(15);

        long timedOut = service.create(email, plus, "timeout-attempt").id();
        atDeadline(jdbc, "TX-PAY-" + timedOut);
        race(() -> applies(() -> service.confirmMock(email, timedOut)), () -> service.expire(timedOut));
        assertThat(service.findOne(email, timedOut).status()).isEqualTo(PaymentStatus.FAILED);
        assertThat(eventCount(jdbc, "TX-PAY-" + timedOut, "TRANSACTION_TIMED_OUT")).isEqualTo(1);
        assertThat(eventCount(jdbc, "TX-PAY-" + timedOut, "PAYMENT_CONFIRMED")).isZero();
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(15);
        var replay = service.create(email, plus, "timeout-attempt");
        assertThat(replay.id()).isEqualTo(timedOut);
        assertThat(replay.status()).isEqualTo(PaymentStatus.FAILED);
        var retry = service.create(email, plus, "new-attempt-after-timeout");
        assertThat(retry.id()).isNotEqualTo(timedOut);
        assertThat(retry.status()).isEqualTo(PaymentStatus.PENDING);
        var newDeadline = jdbc.queryForObject("""
                select expires_at from financial_transactions where transaction_code = ?
                """, OffsetDateTime.class, "TX-PAY-" + retry.id());
        assertThat(newDeadline.toInstant()).isAfter(NOW);

        long rollback = service.create(email, plus, "rollback-attempt").id();
        jdbc.execute("""
                create function fail_test_credit() returns trigger language plpgsql as $$
                begin raise exception 'test Boost credit rollback'; end;
                $$
                """);
        jdbc.execute("""
                create trigger fail_test_credit before insert on boost_ledger_entries
                for each row execute function fail_test_credit()
                """);
        try {
            assertThatThrownBy(() -> service.confirmMock(email, rollback))
                    .hasStackTraceContaining("test Boost credit rollback");
        } finally {
            jdbc.execute("drop trigger fail_test_credit on boost_ledger_entries");
            jdbc.execute("drop function fail_test_credit()");
        }
        assertThat(context.getBean(MembershipPaymentRepository.class).findById(rollback).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.PENDING);
        assertThat(eventCount(jdbc, "TX-PAY-" + rollback, "PAYMENT_CONFIRMED")).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from audit_events
                where event_type = 'FINANCIAL_TRANSACTION_SUCCEEDED' and metadata->>'transactionCode' = ?
                """, Long.class, "TX-PAY-" + rollback)).isZero();
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(15);
        assertThat(service.confirmMock(email, rollback).payment().status()).isEqualTo(PaymentStatus.PAID);
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(20);

        long competing = service.create(email, boost, "confirm-or-cancel").id();
        var terminal = race(() -> applies(() -> service.confirmMock(email, competing)),
                () -> applies(() -> service.cancel(email, competing)));
        assertThat(terminal).containsExactlyInAnyOrder(true, false);
        boolean paid = terminal.getFirst();
        assertThat(service.findOne(email, competing).status())
                .isEqualTo(paid ? PaymentStatus.PAID : PaymentStatus.CANCELLED);
        assertThat(eventCount(jdbc, "TX-PAY-" + competing, "PAYMENT_CONFIRMED")).isEqualTo(paid ? 1 : 0);
        assertThat(eventCount(jdbc, "TX-PAY-" + competing, "TRANSACTION_CANCELLED")).isEqualTo(paid ? 0 : 1);
        int expectedBalance = paid ? 25 : 20;
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(expectedBalance);

        User admin = saveUser(users, "admin-phase2@test.invalid");
        admin.setRole(Role.ADMIN);
        users.saveAndFlush(admin);
        long mismatch = service.create(email, plus, "payment-mismatch").id();
        assertThatThrownBy(() -> service.rejectByAdmin(mismatch, email,
                TransactionReasonCode.PAYMENT_MISMATCH, "Amount does not match"))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.rejectByAdmin(mismatch, admin.getEmail(),
                TransactionReasonCode.TIMEOUT, "Amount does not match"))
                .isInstanceOf(BadRequestException.class);
        assertThat(service.rejectByAdmin(mismatch, admin.getEmail(),
                TransactionReasonCode.PAYMENT_MISMATCH, "Amount does not match").status())
                .isEqualTo(PaymentStatus.FAILED);
        assertThat(service.rejectByAdmin(mismatch, admin.getEmail(),
                TransactionReasonCode.PAYMENT_MISMATCH, " Amount does not match ").status())
                .isEqualTo(PaymentStatus.FAILED);
        assertThatThrownBy(() -> service.rejectByAdmin(mismatch, admin.getEmail(),
                TransactionReasonCode.ADMIN_REJECTED, "Amount does not match"))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.confirmByAdmin(mismatch, admin.getEmail()))
                .isInstanceOf(ConflictException.class);
        var mismatchLedger = context.getBean(FinancialTransactionRepository.class)
                .findByReferenceTypeAndReferenceId(TransactionReferenceType.MEMBERSHIP_PAYMENT, mismatch)
                .orElseThrow();
        assertThat(mismatchLedger.getReasonCode()).isEqualTo(TransactionReasonCode.PAYMENT_MISMATCH);
        assertThat(eventCount(jdbc, "TX-PAY-" + mismatch, "TRANSACTION_FAILED")).isEqualTo(1);
        assertThat(financialAuditCount(jdbc, "TX-PAY-" + mismatch, "FINANCIAL_TRANSACTION_FAILED")).isEqualTo(1);
        assertThat(users.findById(payer.getId()).orElseThrow().getBoostBalance()).isEqualTo(expectedBalance);
    }

    private static void exerciseOrderRaces(ConfigurableApplicationContext context, JdbcTemplate jdbc) throws Exception {
        var orders = context.getBean(OrderService.class);
        var users = context.getBean(UserRepository.class);
        var products = context.getBean(ProductRepository.class);
        var seller = saveUser(users, "seller-phase2@test.invalid");
        var buyer1 = saveUser(users, "buyer1-phase2@test.invalid");
        var buyer2 = saveUser(users, "buyer2-phase2@test.invalid");
        Product product = new Product();
        product.setOwner(seller);
        product.setTitle("Order race");
        product.setBrand("Pado");
        product.setCategory("Coat");
        product.setSize("M");
        product.setColor("Black");
        product.setCondition("Used");
        product.setDescription("Test fixture");
        product.setSellerLocation("HCMC");
        product.setPrice(BigDecimal.valueOf(10000));
        product.getDeliveryOptions().add(DeliveryType.MEETUP);
        Long productId = products.saveAndFlush(product).getId();
        var request = new CreateOrderRequest(productId, DeliveryType.MEETUP,
                "Buyer", "123456789", null, "HCMC", null, null, null);
        var created = race(() -> orders.create(request, buyer1.getEmail(), "order-attempt"),
                () -> orders.create(request, buyer1.getEmail(), "order-attempt"));
        long first = created.getFirst().id();
        assertThat(created.getLast().id()).isEqualTo(first);
        long second = orders.create(request, buyer2.getEmail(), "order-attempt").id();
        verifyCandidateRollback(jdbc, orders, products, productId, first, second, seller.getEmail());
        var winners = race(
                () -> applies(() -> orders.updateStatus(first, OrderStatus.CONFIRMED, seller.getEmail(), null)),
                () -> applies(() -> orders.updateStatus(second, OrderStatus.CONFIRMED, seller.getEmail(), null)));
        assertThat(winners).containsExactlyInAnyOrder(true, false);
        long winner = winners.getFirst() ? first : second;
        long loser = winners.getFirst() ? second : first;
        User buyer = winners.getFirst() ? buyer1 : buyer2;
        assertThat(eventCount(jdbc, "TX-ORD-" + loser, "TRANSACTION_CANCELLED")).isEqualTo(1);
        assertThat(products.findById(productId).orElseThrow().getListingStatus()).isEqualTo(ListingStatus.RESERVED);

        atDeadline(jdbc, "TX-ORD-" + winner);
        race(() -> applies(() -> orders.updateStatus(winner, OrderStatus.COMPLETED, buyer.getEmail(), null)),
                () -> orders.expire(winner));
        assertThat(orders.findById(winner, buyer.getEmail()).status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(eventCount(jdbc, "TX-ORD-" + winner, "TRANSACTION_TIMED_OUT")).isEqualTo(1);
        assertThat(eventCount(jdbc, "TX-ORD-" + winner, "ORDER_COMPLETED")).isZero();
        assertThat(products.findById(productId).orElseThrow().getListingStatus()).isEqualTo(ListingStatus.PUBLISHED);

        long competing = orders.create(request, buyer.getEmail(), "fresh-order").id();
        orders.updateStatus(competing, OrderStatus.CONFIRMED, seller.getEmail(), "Agreed on pickup");
        orders.updateStatus(competing, OrderStatus.CONFIRMED, seller.getEmail(), " Agreed on pickup ");
        assertThatThrownBy(() -> orders.updateStatus(competing, OrderStatus.CONFIRMED,
                seller.getEmail(), "Changed the pickup terms")).isInstanceOf(ConflictException.class);
        assertThat(eventCount(jdbc, "TX-ORD-" + competing, "ORDER_ACCEPTED")).isEqualTo(1);
        assertThat(financialAuditCount(jdbc, "TX-ORD-" + competing, "FINANCIAL_TRANSACTION_PROCESSING")).isEqualTo(1);
        var terminal = race(
                () -> applies(() -> orders.updateStatus(competing, OrderStatus.COMPLETED, buyer.getEmail(), null)),
                () -> applies(() -> orders.updateStatus(competing, OrderStatus.CANCELLED, seller.getEmail(), null)));
        assertThat(terminal).containsExactlyInAnyOrder(true, false);
        assertThat(products.findById(productId).orElseThrow().getListingStatus())
                .isEqualTo(terminal.getFirst() ? ListingStatus.SOLD : ListingStatus.PUBLISHED);
    }

    private static void verifyCandidateRollback(JdbcTemplate jdbc, OrderService orders, ProductRepository products,
                                                long productId, long first, long second, String sellerEmail) {
        jdbc.execute("""
                create function fail_test_candidate_cancellation() returns trigger language plpgsql as $$
                begin raise exception 'test candidate cancellation rollback'; end;
                $$
                """);
        jdbc.execute("""
                create trigger fail_test_candidate_cancellation before insert on transaction_events
                for each row when (new.event_type = 'TRANSACTION_CANCELLED')
                execute function fail_test_candidate_cancellation()
                """);
        try {
            assertThatThrownBy(() -> orders.updateStatus(first, OrderStatus.CONFIRMED, sellerEmail, null))
                    .hasStackTraceContaining("test candidate cancellation rollback");
        } finally {
            jdbc.execute("drop trigger fail_test_candidate_cancellation on transaction_events");
            jdbc.execute("drop function fail_test_candidate_cancellation()");
        }

        assertThat(products.findById(productId).orElseThrow().getListingStatus()).isEqualTo(ListingStatus.PUBLISHED);
        for (long id : List.of(first, second)) {
            String code = "TX-ORD-" + id;
            assertThat(orders.findById(id, sellerEmail).status()).isEqualTo(OrderStatus.PENDING);
            assertThat(jdbc.queryForObject("select status from financial_transactions where transaction_code = ?",
                    String.class, code)).isEqualTo("PENDING");
            assertThat(eventCount(jdbc, code, "ORDER_ACCEPTED")).isZero();
            assertThat(eventCount(jdbc, code, "TRANSACTION_CANCELLED")).isZero();
            assertThat(financialAuditCount(jdbc, code, "FINANCIAL_TRANSACTION_PROCESSING")).isZero();
            assertThat(financialAuditCount(jdbc, code, "FINANCIAL_TRANSACTION_CANCELLED")).isZero();
        }
    }

    private static User saveUser(UserRepository users, String email) {
        User user = new User();
        user.setRole(Role.USER);
        user.setEmail(email);
        user.setPasswordHash("test-only");
        return users.saveAndFlush(user);
    }

    private static long eventCount(JdbcTemplate jdbc, String code, String event) {
        return jdbc.queryForObject("""
                select count(*) from transaction_events e join financial_transactions t on t.id = e.transaction_id
                where t.transaction_code = ? and e.event_type = ?
                """, Long.class, code, event);
    }

    private static long financialAuditCount(JdbcTemplate jdbc, String code, String event) {
        return jdbc.queryForObject("""
                select count(*) from audit_events where event_type = ? and metadata->>'transactionCode' = ?
                """, Long.class, event, code);
    }

    private static void atDeadline(JdbcTemplate jdbc, String code) {
        jdbc.update("update financial_transactions set expires_at = ? where transaction_code = ?",
                NOW.atOffset(ZoneOffset.UTC), code);
    }

    private static boolean applies(Runnable action) {
        try {
            action.run();
            return true;
        } catch (ConflictException conflict) {
            return false;
        }
    }

    private static <T> List<T> race(Callable<T> first, Callable<T> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> { barrier.await(10, TimeUnit.SECONDS); return first.call(); });
            var two = executor.submit(() -> { barrier.await(10, TimeUnit.SECONDS); return second.call(); });
            return List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class GateClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    private static ConfigurableApplicationContext start(String database, boolean migration) {
        return new SpringApplicationBuilder(PadobackendApplication.class, GateClock.class)
                .run("--server.port=0", "--spring.datasource.url=" + url(database),
                        "--spring.datasource.username=" + USER, "--spring.datasource.password=" + PASSWORD,
                        "--spring.datasource.driver-class-name=org.postgresql.Driver",
                        "--spring.jpa.hibernate.ddl-auto=update",
                        "--spring.jpa.properties.hibernate.hbm2ddl.schema_filter_provider="
                                + TransactionLedgerSchemaFilterProvider.class.getName(),
                        "--app.migrations.transaction-ledger.enabled=" + migration,
                        "--app.transaction.membership-payment-timeout-minutes=31",
                        "--app.transaction.boost-purchase-timeout-minutes=32",
                        "--app.seed.enabled=false", "--app.admin.email=", "--app.admin.password=",
                        "--app.audit.retention.enabled=false", "--app.boost.expiry.enabled=false",
                        "--app.transaction.notifications.enabled=false",
                        "--debug=false", "--logging.level.root=WARN");
    }

    private static String url(String database) {
        int port = Integer.parseInt(System.getProperty("pado.phase1.postgres.port"));
        return "jdbc:postgresql://127.0.0.1:" + port + "/" + database;
    }

    private static void insertOrder(JdbcTemplate jdbc, String status, int amount) {
        jdbc.update("""
                insert into purchase_orders (
                    product_id, buyer_id, seller_id, buyer_email, seller_email, product_title,
                    item_price, shipping_fee, total_amount, delivery_type, status, buyer_name,
                    buyer_phone, created_at, updated_at
                )
                values (101, 11, 22, 'buyer@test.invalid', 'seller@test.invalid', 'Legacy item',
                    ?, 0, ?, 'MEETUP', ?, 'Buyer', '123456789', '2020-01-01T00:00:00Z', '2020-01-02T00:00:00Z')
                """, amount, amount, status);
    }

    private static void insertPayment(JdbcTemplate jdbc, String planCode, String status, String method,
                                      int amount, String code) {
        jdbc.update("""
                insert into membership_payments (
                    payment_code, user_id, user_email, plan_code, plan_name, amount,
                    payment_method, status, mock_payment, created_at
                )
                values (?, 33, 'payer@test.invalid', ?, ?, ?, ?, ?, false, '2020-01-01T00:00:00Z')
                """, code, planCode, planCode, amount, method, status);
    }
}
