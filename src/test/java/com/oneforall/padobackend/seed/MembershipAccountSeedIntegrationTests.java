package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:pado-membership-seed;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.membership-seed.enabled=false"
})
@ActiveProfiles("local")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MembershipAccountSeedIntegrationTests {
    static final String PASSWORD = "FixtureAccountTest!123";
    private static final String DOMAIN_SUFFIX = "@" + MembershipSeedFixture.EMAIL_DOMAIN;

    @Autowired
    MembershipAccountSeedService seed;
    @Autowired
    MembershipTransactionSeedService transactionSeed;
    @Autowired
    UserRepository users;
    @Autowired
    MembershipPaymentRepository payments;
    @Autowired
    FinancialTransactionRepository transactions;
    @Autowired
    AppSchemaMigrationRepository migrations;
    @Autowired
    PasswordEncoder passwords;
    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EntityManager entityManager;

    @BeforeAll
    void preparePhase3Accounts() {
        assertThat(seed.prepareAccounts(PASSWORD).createdUsers()).isEqualTo(80);
    }

    @Test
    void prepares80AccountsAndRepeatingTheBatchDoesNotWriteMoreRows() {
        assertThat(migrations.existsById(MembershipAccountSeedService.ACCOUNTS_MARKER)).isTrue();
        var before = users.findByEmailEndingWithIgnoreCase(DOMAIN_SUFFIX);
        assertThat(before).hasSize(80).extracting(User::getPasswordHash).doesNotHaveDuplicates();
        var scenario = MembershipSeedFixture.scenarios().getFirst();
        var user = users.findByEmailIgnoreCase(scenario.email()).orElseThrow();
        assertThat(user.getDisplayName()).isEqualTo(scenario.displayName());
        assertThat(user.getCustomerCode()).isEqualTo(scenario.customerCode());
        assertThat(user.getUsername()).isEqualTo(scenario.username());
        assertThat(user.getLocationLabel()).isEqualTo(scenario.locationLabel());
        assertThat(user.getCreatedAt()).isEqualTo(scenario.registeredAt());
        assertThat(user.getRole()).isEqualTo(Role.USER);
        assertThat(passwords.matches(PASSWORD, user.getPasswordHash())).isTrue();

        var result = seed.prepareAccounts(PASSWORD);

        assertThat(result).isEqualTo(new MembershipAccountSeedService.Result(0, 80, 80, 2_220_000));
        assertThat(users.findByEmailEndingWithIgnoreCase(DOMAIN_SUFFIX)).extracting(User::getId)
                .containsExactlyInAnyOrderElementsOf(before.stream().map(User::getId).toList());
        assertThat(payments.count()).isZero();
        assertThat(transactions.count()).isZero();
    }

    @Test
    @Transactional
    void completesTheExistingPhase3BatchWithoutChangingAccountIds() {
        var emails = MembershipSeedFixture.scenarios().stream().map(MembershipSeedFixture.Scenario::email).toList();
        var unrelated = new User();
        unrelated.setEmail("nguoidung.khac789@gmail.com");
        unrelated.setPasswordHash("fixture-hash");
        long unrelatedId = users.saveAndFlush(unrelated).getId();
        var beforeIds = users.findByCanonicalEmails(emails).stream().map(User::getId).toList();

        assertThat(transactionSeed.seed(PASSWORD))
                .isEqualTo(new MembershipTransactionSeedService.Result(0, 80, 80, 0, 2_220_000));
        assertThat(users.findByCanonicalEmails(emails)).extracting(User::getId)
                .containsExactlyInAnyOrderElementsOf(beforeIds);
        assertThat(payments.findByUserIdOrderByCreatedAtDesc(unrelatedId)).isEmpty();
        assertThat(payments.count()).isEqualTo(80);
        assertThat(transactions.count()).isEqualTo(80);
    }

    @ParameterizedTest
    @ValueSource(strings = {"current", "previous", "legacy"})
    @Transactional
    void refreshesPreviousSeedProfilesAndPaymentContactsInPlace(String sourceFormat) {
        transactionSeed.seed(PASSWORD);
        var scenario = MembershipSeedFixture.scenarios().getFirst();
        long userId = users.findByEmailIgnoreCase(scenario.email()).orElseThrow().getId();
        long paymentId = payments.findByUserIdOrderByCreatedAtDesc(userId).getFirst().getId();
        var transactionId = transactions.findByIdempotencyKey(
                MembershipTransactionSeedService.PAYMENT_KEY_PREFIX + scenario.legacyEmail()).orElseThrow().getId();
        users.flush();
        for (var account : MembershipSeedFixture.scenarios()) {
            jdbc.update("update users set email = ? where email = ?",
                    "seed-test-" + account.customerCode() + "@pado.invalid", account.email());
        }
        for (var account : MembershipSeedFixture.scenarios()) {
            String oldEmail = switch (sourceFormat) {
                case "current" -> account.currentEmail();
                case "previous" -> account.previousEmail();
                case "legacy" -> account.legacyEmail();
                default -> throw new IllegalArgumentException(sourceFormat);
            };
            jdbc.update("""
                    update users set email = ?, display_name = ?, customer_code = null, username = null
                    where email = ?
                    """, oldEmail, account.sourceDisplayName(),
                    "seed-test-" + account.customerCode() + "@pado.invalid");
            jdbc.update("""
                    update membership_payments set user_email = ?
                    where user_id = (select id from users where email = ?)
                    """, oldEmail, oldEmail);
        }
        // Match a new application startup against an old database.
        entityManager.clear();

        assertThat(transactionSeed.seed(PASSWORD).existingPayments()).isEqualTo(80);
        assertThat(users.findByEmailIgnoreCase(scenario.email()).orElseThrow().getId()).isEqualTo(userId);
        assertThat(users.findByEmailEndingWithIgnoreCase("@" + MembershipSeedFixture.LEGACY_EMAIL_DOMAIN)).isEmpty();
        assertThat(users.findByEmailEndingWithIgnoreCase("@" + MembershipSeedFixture.PREVIOUS_EMAIL_DOMAIN)).isEmpty();
        assertThat(users.findByEmailIgnoreCase(scenario.email()).orElseThrow().getCustomerCode())
                .isEqualTo(scenario.customerCode());
        assertThat(users.findByEmailIgnoreCase(scenario.email()).orElseThrow().getUsername())
                .isEqualTo(scenario.username());
        assertThat(payments.findById(paymentId).orElseThrow().getUserEmail()).isEqualTo(scenario.email());
        assertThat(transactions.findById(transactionId).orElseThrow().getReferenceId()).isEqualTo(paymentId);
        assertThat(transactionSeed.seed(PASSWORD).createdPayments()).isZero();
    }

    @Test
    @Transactional
    void rejectsAnOccupiedNamespaceWithoutABatchMarker() {
        migrations.deleteById(MembershipAccountSeedService.ACCOUNTS_MARKER);
        migrations.flush();

        assertThatThrownBy(() -> seed.prepareAccounts(PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without the batch marker")
                .hasMessageContaining(DOMAIN_SUFFIX);
        assertThat(users.findByEmailEndingWithIgnoreCase(DOMAIN_SUFFIX)).hasSize(80);
    }

    @Test
    @Transactional
    void detectsAccountDriftWithoutOverwritingTheAccount() {
        String email = MembershipSeedFixture.scenarios().getFirst().email();
        jdbc.update("update users set display_name = ? where email = ?", "Tên đã sửa", email);

        assertThatThrownBy(() -> seed.prepareAccounts(PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(email);
        assertThat(users.findByEmailIgnoreCase(email).orElseThrow().getDisplayName()).isEqualTo("Tên đã sửa");
    }

    @Test
    @Transactional
    void abortsIfTheCatalogPriceDiffers() {
        jdbc.update("update membership_plans set price = 39000 where code = 'BOOST'");

        assertThatThrownBy(() -> seed.prepareAccounts(PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("catalog does not match the fixture for BOOST");
    }

    @Test
    void rejectsAnInvalidSeedPassword() {
        assertThatThrownBy(() -> seed.prepareAccounts("too-short"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEMBERSHIP_SEED_PASSWORD");
    }
}
