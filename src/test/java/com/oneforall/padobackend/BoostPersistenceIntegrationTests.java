package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.AuditCategory;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditSource;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostLedgerEntryType;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.BoostBalanceService;
import com.oneforall.padobackend.service.BoostOpeningBalanceMigrationService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

@SpringBootTest
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class BoostPersistenceIntegrationTests {
    @Autowired
    BoostLedgerRepository ledger;

    @Autowired
    UserRepository users;

    @Autowired
    ProductRepository products;

    @Autowired
    AppSchemaMigrationRepository migrations;

    @Autowired
    AuditEventRepository auditEvents;

    @Autowired
    BoostBalanceService balanceService;

    @Autowired
    BoostOpeningBalanceMigrationService migrationService;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void schemaHasNamedConstraintsIndexesAndBoostedUntilColumn() {
        assertThat(constraintNames("BOOST_LEDGER_ENTRIES")).contains(
                "UK_BOOST_LEDGER_USER_OPERATION",
                "UK_BOOST_LEDGER_SOURCE",
                "CK_BOOST_LEDGER_BALANCES");
        assertThat(indexNames("BOOST_LEDGER_ENTRIES")).contains(
                "IDX_BOOST_LEDGER_USER_CREATED",
                "IDX_BOOST_LEDGER_PRODUCT_CREATED");
        assertThat(indexNames("PRODUCTS")).contains("IDX_PRODUCTS_BOOST_FEED");
        assertThat(columnNames("PRODUCTS")).contains("BOOSTED_UNTIL");
    }

    @Test
    void persistsImmutableOpeningSnapshotAndProductDeadline() {
        User owner = saveUser("boost-persist-owner@pado.test", 6);
        Instant migratedAt = Instant.parse("2026-11-30T04:00:00Z");
        BoostLedgerEntry saved = ledger.saveAndFlush(
                BoostLedgerEntry.openingBalance(owner, 6, migratedAt));
        Product product = product(owner, "Boost persistence product");
        Instant boostedUntil = migratedAt.plus(24, ChronoUnit.HOURS);
        product.setBoostedUntil(boostedUntil);
        product = products.saveAndFlush(product);
        Long productId = product.getId();

        entityManager.clear();

        BoostLedgerEntry reloaded = ledger.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getUserId()).isEqualTo(owner.getId());
        assertThat(reloaded.getActorUserId()).isNull();
        assertThat(reloaded.getEntryType()).isEqualTo(BoostLedgerEntryType.CREDIT);
        assertThat(reloaded.getSourceType()).isEqualTo(BoostSourceType.OPENING_BALANCE);
        assertThat(reloaded.getDelta()).isEqualTo(6);
        assertThat(reloaded.getBalanceBefore()).isZero();
        assertThat(reloaded.getBalanceAfter()).isEqualTo(6);
        assertThat(reloaded.getOperationKey()).isEqualTo("OPENING_BALANCE:" + owner.getId());
        assertThat(reloaded.getCreatedAt()).isCloseTo(migratedAt, within(1, ChronoUnit.MICROS));
        assertThat(products.findById(productId).orElseThrow().getBoostedUntil())
                .isCloseTo(boostedUntil, within(1, ChronoUnit.MICROS));
    }

    @Test
    void uniqueOperationAndSourceRejectDuplicateOpeningEntry() {
        User owner = saveUser("boost-unique-owner@pado.test", 3);
        ledger.saveAndFlush(BoostLedgerEntry.openingBalance(owner, 3, Instant.now()));

        assertThatThrownBy(() -> ledger.saveAndFlush(
                BoostLedgerEntry.openingBalance(owner, 3, Instant.now())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseRejectsInconsistentBalanceSnapshot() {
        User owner = saveUser("boost-check-owner@pado.test", 0);
        Instant now = Instant.now();

        assertThatThrownBy(() -> jdbc.update("""
                        insert into boost_ledger_entries
                            (user_id, entry_type, source_type, delta, balance_before,
                             balance_after, operation_key, created_at)
                        values (?, 'CREDIT', 'ADMIN_ADJUSTMENT', 1, 0, 2, ?, ?)
                        """,
                owner.getId(), "INVALID_BALANCE:" + owner.getId(), now))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void migratesPositiveOpeningBalancesExactlyOnceWithoutChangingUserBalance() {
        migrations.deleteById(BoostOpeningBalanceMigrationService.MIGRATION_VERSION);
        migrations.flush();
        User positive = saveUser("boost-migration-positive@pado.test", 7);
        User zero = saveUser("boost-migration-zero@pado.test", 0);

        BoostOpeningBalanceMigrationService.MigrationResult result =
                migrationService.migrateIfNeeded();
        entityManager.flush();
        entityManager.clear();

        assertThat(result.applied()).isTrue();
        assertThat(result.migratedUserCount()).isEqualTo(1);
        assertThat(result.totalOpeningBalance()).isEqualTo(7);
        assertThat(users.findById(positive.getId()).orElseThrow().getBoostBalance()).isEqualTo(7);
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(positive.getId()))
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.getSourceType()).isEqualTo(BoostSourceType.OPENING_BALANCE);
                    assertThat(entry.getBalanceBefore()).isZero();
                    assertThat(entry.getBalanceAfter()).isEqualTo(7);
                });
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(zero.getId())).isEmpty();
        assertThat(migrations.existsById(BoostOpeningBalanceMigrationService.MIGRATION_VERSION))
                .isTrue();

        var migrationAudit = auditEvents.findAll().stream()
                .filter(event -> event.getEventType()
                        == AuditEventType.BOOST_OPENING_BALANCE_MIGRATED)
                .toList();
        assertThat(migrationAudit).singleElement().satisfies(event -> {
            assertThat(event.getCategory()).isEqualTo(AuditCategory.BOOST);
            assertThat(event.getSource()).isEqualTo(AuditSource.SYSTEM);
            assertThat(event.getTargetType()).isEqualTo(AuditTargetType.SYSTEM);
            assertThat(event.getMetadata()).containsEntry("migratedUserCount", 1);
            assertThat(((Number) event.getMetadata().get("totalOpeningBalance")).longValue())
                    .isEqualTo(7L);
        });

        assertThat(migrationService.migrateIfNeeded().applied()).isFalse();
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(positive.getId())).hasSize(1);
    }

    @Test
    void membershipCreditUsesLockedBalanceLedgerAndAuditAndReplaysSafely() {
        User beneficiary = saveUser("boost-credit-user@pado.test", 2);
        User actor = saveUser("boost-credit-admin@pado.test", 0);
        actor.setRole(Role.ADMIN);
        users.save(actor);
        long paymentId = 900_001L;

        BoostBalanceService.MembershipCreditResult first = balanceService.creditMembership(
                beneficiary.getId(), actor, 5, paymentId);
        BoostBalanceService.MembershipCreditResult replay = balanceService.creditMembership(
                beneficiary.getId(), actor, 5, paymentId);
        entityManager.flush();
        entityManager.clear();

        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.ledgerEntry().getId()).isEqualTo(first.ledgerEntry().getId());
        assertThat(users.findById(beneficiary.getId()).orElseThrow().getBoostBalance()).isEqualTo(7);
        assertThat(ledger.countBySourceTypeAndSourceReference(
                BoostSourceType.MEMBERSHIP_PAYMENT, String.valueOf(paymentId))).isEqualTo(1);

        BoostLedgerEntry entry = ledger.findById(first.ledgerEntry().getId()).orElseThrow();
        assertThat(entry.getActorUserId()).isEqualTo(actor.getId());
        assertThat(entry.getBalanceBefore()).isEqualTo(2);
        assertThat(entry.getBalanceAfter()).isEqualTo(7);
        assertThat(auditEvents.findAll().stream()
                .filter(event -> event.getEventType() == AuditEventType.BOOST_CREDITED)
                .filter(event -> String.valueOf(entry.getId()).equals(event.getTargetId())))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getCategory()).isEqualTo(AuditCategory.BOOST);
                    assertThat(event.getTargetType()).isEqualTo(AuditTargetType.BOOST_LEDGER);
                    assertThat(event.getActorUserId()).isEqualTo(actor.getId());
                    assertThat(event.getSubjectUserId()).isEqualTo(beneficiary.getId());
                    assertThat(event.getMetadata()).containsEntry("balanceBefore", 2)
                            .containsEntry("balanceAfter", 7);
                });
    }

    private List<String> constraintNames(String table) {
        return jdbc.queryForList("""
                select constraint_name from information_schema.table_constraints
                where upper(table_name) = ?
                """, String.class, table);
    }

    private List<String> indexNames(String table) {
        return jdbc.queryForList("""
                select index_name from information_schema.indexes
                where upper(table_name) = ?
                """, String.class, table);
    }

    private List<String> columnNames(String table) {
        return jdbc.queryForList("""
                select column_name from information_schema.columns
                where upper(table_name) = ?
                """, String.class, table);
    }

    private User saveUser(String email, int boostBalance) {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash("not-used-in-this-test");
        user.setRole(Role.USER);
        user.setBoostBalance(boostBalance);
        return users.save(user);
    }

    private Product product(User owner, String title) {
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
        product.setDescription("Boost persistence integration test");
        product.setSellerLocation("District 1, HCMC");
        product.setSold(false);
        product.getImages().add("https://example.test/boost-product.jpg");
        product.getDeliveryOptions().add(DeliveryType.SHIP);
        return product;
    }
}
