package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.entity.AppSchemaMigration;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.BoostLedgerEntryType;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.MembershipPayment;
import com.oneforall.padobackend.entity.MembershipPlan;
import com.oneforall.padobackend.entity.PaymentMethod;
import com.oneforall.padobackend.entity.PaymentStatus;
import com.oneforall.padobackend.entity.TransactionEventType;
import com.oneforall.padobackend.entity.TransactionNotification.Kind;
import com.oneforall.padobackend.entity.TransactionPaymentMethod;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.MembershipPlanRepository;
import com.oneforall.padobackend.repository.TransactionEventRepository;
import com.oneforall.padobackend.repository.TransactionNotificationRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.seed.MembershipSeedFixture.Plan;
import com.oneforall.padobackend.seed.MembershipSeedFixture.Scenario;
import com.oneforall.padobackend.service.AuditService;
import com.oneforall.padobackend.service.FinancialTransactionService;
import com.oneforall.padobackend.service.MembershipPaymentService;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;

@Service
public class MembershipTransactionSeedService {
    static final String PAYMENTS_MARKER = "SEED:" + MembershipSeedFixture.BATCH_ID + ":PAYMENTS";
    static final String PAYMENT_KEY_PREFIX = "SEED:MEMBERSHIP:" + MembershipSeedFixture.REPORT_MONTH + ":v1:";
    private static final String PAYMENT_CODE_PREFIX = MembershipPayment.SEED_PAYMENT_CODE_PREFIX
            + MembershipSeedFixture.REPORT_MONTH.toString().replace("-", "") + "V1";

    private final MembershipAccountSeedService accounts;
    private final UserRepository users;
    private final MembershipPlanRepository plans;
    private final MembershipPaymentRepository payments;
    private final FinancialTransactionRepository ledger;
    private final TransactionEventRepository events;
    private final BoostLedgerRepository boostLedger;
    private final TransactionNotificationRepository notifications;
    private final AppSchemaMigrationRepository migrations;
    private final MembershipPaymentService checkout;
    private final AuditService audit;
    private final Clock clock;

    public MembershipTransactionSeedService(MembershipAccountSeedService accounts, UserRepository users,
                                            MembershipPlanRepository plans, MembershipPaymentRepository payments,
                                            FinancialTransactionRepository ledger, TransactionEventRepository events,
                                            BoostLedgerRepository boostLedger, TransactionNotificationRepository notifications,
                                            AppSchemaMigrationRepository migrations, MembershipPaymentService checkout,
                                            AuditService audit, Clock clock) {
        this.accounts = accounts;
        this.users = users;
        this.plans = plans;
        this.payments = payments;
        this.ledger = ledger;
        this.events = events;
        this.boostLedger = boostLedger;
        this.notifications = notifications;
        this.migrations = migrations;
        this.checkout = checkout;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public Result seed(String password) {
        var accountResult = accounts.prepareAccounts(password);
        List<Scenario> scenarios = MembershipSeedFixture.scenarios();
        var payerByEmail = users.findByCanonicalEmails(scenarios.stream().map(Scenario::email).toList())
                .stream().collect(toMap(User::getEmail, identity()));
        var plansByCode = plans.findAllById(Arrays.stream(Plan.values()).map(Plan::name).toList())
                .stream().collect(toMap(MembershipPlan::getCode, identity()));
        var paymentRows = payments.findByUserIdIn(payerByEmail.values().stream().map(User::getId).toList());
        var transactionRows = ledger.findByIdempotencyKeyStartingWith(PAYMENT_KEY_PREFIX);

        if (migrations.existsById(PAYMENTS_MARKER)) {
            validateCompleted(scenarios, payerByEmail, plansByCode, paymentRows, transactionRows);
            return new Result(accountResult.createdUsers(), accountResult.existingUsers(), 0,
                    transactionRows.size(), MembershipSeedFixture.EXPECTED_REVENUE_VND);
        }
        if (!paymentRows.isEmpty() || !transactionRows.isEmpty()) {
            throw new IllegalStateException("Membership seed found payments or ledger rows without its batch marker");
        }

        for (int index = 0; index < scenarios.size(); index++) {
            Scenario scenario = scenarios.get(index);
            User payer = payerByEmail.get(scenario.email());
            if (boostLedger.existsByUserId(payer.getId())) {
                throw new IllegalStateException("Membership seed account already has Boost activity: " + scenario.email());
            }
            audit.recordSuccessAt(AuditEventType.REGISTRATION_VERIFIED, payer, AuditTargetType.USER, payer.getId(),
                    Map.of("membershipPlan", "FREE", "seedBatch", MembershipSeedFixture.BATCH_ID,
                            "seedSimulation", true), scenario.registeredAt());
            long paymentId = checkout.simulateSeedPayment(payer, plansByCode.get(scenario.plan().name()),
                    paymentCode(index), paymentKey(scenario), scenario.paymentCreatedAt(), scenario.paidAt());
            long transactionId = ledger.findByReferenceTypeAndReferenceId(TransactionReferenceType.MEMBERSHIP_PAYMENT, paymentId)
                    .orElseThrow().getId();
            if (notifications.archiveUnpublished(transactionId, scenario.paidAt()) != 2) {
                throw new IllegalStateException("Membership seed expected two notifications for " + scenario.email());
            }
        }
        migrations.save(new AppSchemaMigration(PAYMENTS_MARKER, clock.instant(),
                "Simulated " + scenarios.size() + " membership payments for "
                        + MembershipSeedFixture.EXPECTED_REVENUE_VND + " VND"));
        return new Result(accountResult.createdUsers(), accountResult.existingUsers(), scenarios.size(), 0,
                MembershipSeedFixture.EXPECTED_REVENUE_VND);
    }

    private void validateCompleted(List<Scenario> scenarios, Map<String, User> payerByEmail,
                                   Map<String, MembershipPlan> plansByCode,
                                   List<MembershipPayment> payments, List<FinancialTransaction> transactions) {
        if (payments.size() != scenarios.size() || transactions.size() != scenarios.size()) {
            throw new IllegalStateException("Membership seed payment and ledger counts differ from the fixture");
        }
        var byCode = payments.stream().collect(toMap(MembershipPayment::getPaymentCode, identity()));
        var byKey = transactions.stream().collect(toMap(FinancialTransaction::getIdempotencyKey, identity()));
        for (int index = 0; index < scenarios.size(); index++) {
            var scenario = scenarios.get(index);
            var payment = byCode.get(paymentCode(index));
            var transaction = byKey.get(paymentKey(scenario));
            var plan = plansByCode.get(scenario.plan().name());
            if (!matchesPayment(payment, scenario, payerByEmail.get(scenario.email()).getId())
                    || !matchesTransaction(transaction, payment, plan)
                    || !matchesBenefitsAndTimeline(transaction, payment)) {
                throw new IllegalStateException("Membership seed payment or ledger differs for " + scenario.email());
            }
        }
    }

    private static boolean matchesPayment(MembershipPayment payment, Scenario scenario, Long userId) {
        return payment != null && payment.isSeedSimulation() && payment.getStatus() == PaymentStatus.PAID
                && payment.getPaymentMethod() == PaymentMethod.QR && userId.equals(payment.getUserId())
                && scenario.email().equals(payment.getUserEmail())
                && scenario.plan().name().equals(payment.getPlanCode())
                && Objects.equals(payment.getBoostQuotaSnapshot(), scenario.plan().boostQuota())
                && payment.getAmount().compareTo(BigDecimal.valueOf(scenario.plan().amountVnd())) == 0
                && scenario.paymentCreatedAt().equals(payment.getCreatedAt()) && scenario.paidAt().equals(payment.getPaidAt());
    }

    private static boolean matchesTransaction(FinancialTransaction transaction, MembershipPayment payment, MembershipPlan plan) {
        return transaction != null && transaction.getStatus() == TransactionStatus.SUCCEEDED
                && transaction.getType() == FinancialTransactionService.paymentType(plan)
                && transaction.getReferenceType() == TransactionReferenceType.MEMBERSHIP_PAYMENT
                && payment.getId().equals(transaction.getReferenceId()) && payment.getUserId().equals(transaction.getPayerId())
                && transaction.getPaymentMethod() == TransactionPaymentMethod.QR && "VND".equals(transaction.getCurrency())
                && transaction.getAmount().compareTo(payment.getAmount()) == 0
                && payment.getCreatedAt().equals(transaction.getCreatedAt()) && payment.getPaidAt().equals(transaction.getCompletedAt());
    }

    private boolean matchesBenefitsAndTimeline(FinancialTransaction transaction, MembershipPayment payment) {
        var credit = boostLedger.findBySourceTypeAndSourceReference(
                BoostSourceType.MEMBERSHIP_PAYMENT, payment.getId().toString()).orElse(null);
        if (credit == null || credit.getEntryType() != BoostLedgerEntryType.CREDIT
                || !payment.getUserId().equals(credit.getUserId())
                || credit.getDelta() != payment.getBoostQuotaSnapshot() || credit.getBalanceBefore() != 0
                || credit.getBalanceAfter() != credit.getDelta()
                || !payment.getPaidAt().equals(credit.getCreatedAt())) {
            return false;
        }
        var timeline = events.findByTransactionIdOrderByCreatedAtAscIdAsc(transaction.getId(), PageRequest.of(0, 3));
        if (timeline.getTotalElements() != 2) return false;
        var created = timeline.getContent().get(0);
        var confirmed = timeline.getContent().get(1);
        return created.getEventType() == TransactionEventType.TRANSACTION_CREATED
                && created.getToStatus() == TransactionStatus.PENDING && payment.getCreatedAt().equals(created.getCreatedAt())
                && confirmed.getEventType() == TransactionEventType.PAYMENT_CONFIRMED
                && confirmed.getFromStatus() == TransactionStatus.PENDING && confirmed.getToStatus() == TransactionStatus.SUCCEEDED
                && payment.getPaidAt().equals(confirmed.getCreatedAt())
                && hasArchivedNotifications(transaction, payment);
    }

    private boolean hasArchivedNotifications(FinancialTransaction transaction, MembershipPayment payment) {
        var notices = notifications.findByTransactionIdOrderByIdAsc(transaction.getId());
        return notices.size() == 2 && notices.get(0).getKind() == Kind.CREATED
                && notices.get(1).getKind() == Kind.SUCCEEDED
                && notices.stream().allMatch(notice -> payment.getUserId().equals(notice.getRecipientId())
                && notice.getCreatedAt().equals(notice.getPublishedAt()) && payment.getPaidAt().equals(notice.getReadAt()));
    }

    static String paymentCode(int index) {
        return PAYMENT_CODE_PREFIX + String.format(Locale.ROOT, "%04d", index + 1);
    }

    private static String paymentKey(Scenario scenario) {
        // Keep the original identifier so changing the contact address never creates another payment.
        return PAYMENT_KEY_PREFIX + scenario.legacyEmail();
    }

    public record Result(int createdUsers, int existingUsers, int createdPayments, int existingPayments, int revenueVnd) {}
}
