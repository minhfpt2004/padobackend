package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.entity.AppSchemaMigration;
import com.oneforall.padobackend.entity.BillingCycle;
import com.oneforall.padobackend.entity.MembershipPlan;
import com.oneforall.padobackend.entity.MembershipPayment;
import com.oneforall.padobackend.entity.MembershipPlanStatus;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.entity.UserModerationStatus;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.MembershipPlanRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.seed.MembershipSeedFixture.Plan;
import com.oneforall.padobackend.seed.MembershipSeedFixture.Scenario;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;

@Service
public class MembershipAccountSeedService {
    static final String ACCOUNTS_MARKER = "SEED:" + MembershipSeedFixture.BATCH_ID + ":ACCOUNTS";
    private static final String FREE = "FREE";
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private final Environment environment;
    private final JdbcTemplate jdbc;
    private final MembershipPlanRepository plans;
    private final UserRepository users;
    private final BoostLedgerRepository boosts;
    private final MembershipPaymentRepository payments;
    private final AppSchemaMigrationRepository migrations;
    private final PasswordEncoder passwords;
    private final Clock clock;

    public MembershipAccountSeedService(Environment environment, JdbcTemplate jdbc,
                                        MembershipPlanRepository plans, UserRepository users, BoostLedgerRepository boosts,
                                        MembershipPaymentRepository payments, AppSchemaMigrationRepository migrations, PasswordEncoder passwords,
                                        Clock clock) {
        this.environment = environment;
        this.jdbc = jdbc;
        this.plans = plans;
        this.users = users;
        this.boosts = boosts;
        this.payments = payments;
        this.migrations = migrations;
        this.passwords = passwords;
        this.clock = clock;
    }

    @Transactional
    public Result prepareAccounts(String password) {
        if (!environment.matchesProfiles("(local | demo) & !prod & !production")) {
            throw new IllegalStateException("MEMBERSHIP_SEED_ENABLED requires a local or demo profile");
        }
        String jdbcUrl = jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getURL());
        if (!isAllowedDatabase(jdbcUrl)) {
            throw new IllegalStateException("Membership seed requires a loopback PostgreSQL or in-memory H2 database");
        }
        if (password == null || password.isBlank() || password.length() < 12
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("MEMBERSHIP_SEED_PASSWORD requires at least 12 characters and at most 72 UTF-8 bytes");
        }

        List<Scenario> scenarios = MembershipSeedFixture.scenarios();
        MembershipPlan free = lockAndValidateCatalog();
        List<User> existing = users.findByCanonicalEmails(scenarios.stream().map(Scenario::email).toList());
        List<User> legacy = users.findByEmailEndingWithIgnoreCaseOrderById("@" + MembershipSeedFixture.LEGACY_EMAIL_DOMAIN);
        List<User> previous = users.findByEmailEndingWithIgnoreCaseOrderById("@" + MembershipSeedFixture.PREVIOUS_EMAIL_DOMAIN);
        boolean settled = migrations.existsById(MembershipTransactionSeedService.PAYMENTS_MARKER);
        if (migrations.existsById(ACCOUNTS_MARKER)) {
            if (legacy.isEmpty() && previous.isEmpty()) {
                validateExistingAccounts(scenarios, existing, password, settled, Scenario::email);
            } else {
                if (!isLocalDatabase(jdbcUrl) || !existing.isEmpty() || (!legacy.isEmpty() && !previous.isEmpty())) {
                    throw new IllegalStateException("Seed email refresh requires a local database, one source batch and unused email addresses");
                }
                var source = legacy.isEmpty() ? previous : legacy;
                Function<Scenario, String> sourceEmail = legacy.isEmpty() ? Scenario::previousEmail : Scenario::legacyEmail;
                validateExistingAccounts(scenarios, source, password, settled, sourceEmail);
                refreshLegacyEmails(scenarios, source, settled, sourceEmail);
            }
            return new Result(0, scenarios.size(), scenarios.size(), MembershipSeedFixture.EXPECTED_REVENUE_VND);
        }
        if (settled) {
            throw new IllegalStateException("Membership seed payments exist without the account batch marker");
        }
        if (!existing.isEmpty() || !legacy.isEmpty() || !previous.isEmpty()) {
            String email = !existing.isEmpty() ? existing.getFirst().getEmail()
                    : !legacy.isEmpty() ? legacy.getFirst().getEmail() : previous.getFirst().getEmail();
            throw new IllegalStateException("Membership seed email already belongs to an account without the batch marker: " + email);
        }

        for (Scenario scenario : scenarios) {
            User user = new User();
            user.setEmail(scenario.email());
            user.setDisplayName(scenario.displayName());
            user.setLocationLabel(scenario.locationLabel());
            user.setPasswordHash(passwords.encode(password));
            user.setMembershipPlan(free);
            user.setCreatedAt(scenario.registeredAt());
            users.save(user);
        }
        migrations.save(new AppSchemaMigration(ACCOUNTS_MARKER, clock.instant(),
                "Prepared " + scenarios.size() + " membership seed accounts"));
        return new Result(scenarios.size(), 0, scenarios.size(), MembershipSeedFixture.EXPECTED_REVENUE_VND);
    }

    boolean isAllowedDatabase(String jdbcUrl) {
        return isLocalDatabase(jdbcUrl);
    }

    private void refreshLegacyEmails(List<Scenario> scenarios, List<User> legacy, boolean settled,
                                     Function<Scenario, String> sourceEmail) {
        var byEmail = legacy.stream().collect(toMap(User::getEmail, identity()));
        var byCode = payments.findByUserIdIn(legacy.stream().map(User::getId).toList()).stream()
                .collect(toMap(MembershipPayment::getPaymentCode, identity()));
        if (byCode.size() != (settled ? scenarios.size() : 0)) {
            throw new IllegalStateException("Legacy membership payments do not match the seed batch");
        }
        for (int index = 0; index < scenarios.size(); index++) {
            var scenario = scenarios.get(index);
            String oldEmail = sourceEmail.apply(scenario);
            var user = byEmail.get(oldEmail);
            if (settled) {
                var payment = byCode.get(MembershipTransactionSeedService.paymentCode(index));
                if (payment == null || !payment.isSeedSimulation() || !user.getId().equals(payment.getUserId())
                        || !oldEmail.equals(payment.getUserEmail())) {
                    throw new IllegalStateException("Legacy membership payment does not match seed account " + user.getId());
                }
                payment.setUserEmail(scenario.email());
            }
            user.setEmail(scenario.email());
        }
        // The payment runner looks up payers by their refreshed addresses in the same transaction.
        users.flush();
    }

    static boolean isLocalDatabase(String jdbcUrl) {
        if (jdbcUrl == null) return false;
        if (jdbcUrl.startsWith("jdbc:h2:mem:")) return true;
        if (!jdbcUrl.startsWith("jdbc:postgresql://")) return false;
        try {
            String host = URI.create(jdbcUrl.substring("jdbc:".length())).getHost();
            return host != null && LOOPBACK_HOSTS.stream().anyMatch(host::equalsIgnoreCase);
        } catch (IllegalArgumentException invalidUrl) {
            return false;
        }
    }

    private MembershipPlan lockAndValidateCatalog() {
        var codes = new ArrayList<>(List.of(FREE));
        for (Plan plan : Plan.values()) codes.add(plan.name());
        // A shared catalog row serializes concurrent attempts before the batch marker is read.
        Map<String, MembershipPlan> catalog = plans.findByCodeInOrderByCodeAsc(codes).stream()
                .collect(toMap(MembershipPlan::getCode, identity()));
        MembershipPlan free = requirePlan(catalog, FREE, 0, 0, BillingCycle.LIFETIME);
        for (Plan plan : Plan.values()) {
            requirePlan(catalog, plan.name(), plan.amountVnd(), plan.boostQuota(), plan.billingCycle());
        }
        return free;
    }

    private static MembershipPlan requirePlan(Map<String, MembershipPlan> catalog, String code,
                                              int amountVnd, int boostQuota, BillingCycle cycle) {
        MembershipPlan plan = catalog.get(code);
        if (plan == null || plan.getStatus() != MembershipPlanStatus.ACTIVE
                || plan.getPrice().compareTo(BigDecimal.valueOf(amountVnd)) != 0
                || plan.getBoostQuota() != boostQuota || plan.getBillingCycle() != cycle) {
            throw new IllegalStateException("Membership seed catalog does not match the fixture for " + code
                    + " (expected ACTIVE, " + amountVnd + " VND, " + boostQuota + " Boost, " + cycle + ")");
        }
        return plan;
    }

    private void validateExistingAccounts(List<Scenario> scenarios, List<User> existing, String password,
                                          boolean settled, Function<Scenario, String> sourceEmail) {
        Map<String, User> byEmail = existing.stream().collect(toMap(User::getEmail, identity()));
        for (Scenario scenario : scenarios) {
            String email = sourceEmail.apply(scenario);
            User user = byEmail.remove(email);
            if (user == null || !Objects.equals(user.getDisplayName(), scenario.displayName())
                    || !Objects.equals(user.getLocationLabel(), scenario.locationLabel())
                    || !Objects.equals(user.getCreatedAt(), scenario.registeredAt())
                    || user.getRole() != Role.USER || user.getModerationStatus() != UserModerationStatus.ACTIVE
                    || !membershipMatches(user, scenario, settled)
                    || !passwords.matches(password, user.getPasswordHash())) {
                throw new IllegalStateException("Membership seed account missing or different from the fixture: "
                        + email);
            }
        }
        if (!byEmail.isEmpty()) {
            throw new IllegalStateException("Unexpected account in membership seed namespace: "
                    + byEmail.keySet().iterator().next());
        }
    }

    private boolean membershipMatches(User user, Scenario scenario, boolean settled) {
        boolean activated = settled && scenario.plan().billingCycle() == BillingCycle.MONTHLY;
        String expectedPlan = activated ? scenario.plan().name() : FREE;
        Instant startedAt = activated ? scenario.paidAt() : null;
        Instant expiresAt = activated ? scenario.paidAt().plus(30, ChronoUnit.DAYS) : null;
        return user.getMembershipPlan() != null && expectedPlan.equals(user.getMembershipPlan().getCode())
                && user.getBoostBalance() == (settled ? boosts.balanceForUser(user.getId()) : 0)
                && Objects.equals(user.getMembershipStartedAt(), startedAt)
                && Objects.equals(user.getMembershipExpiresAt(), expiresAt);
    }

    public record Result(int createdUsers, int existingUsers, int plannedPayments, int plannedRevenueVnd) {}
}
