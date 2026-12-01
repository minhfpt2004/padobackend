package com.oneforall.padobackend.seed;

import com.jayway.jsonpath.JsonPath;
import com.oneforall.padobackend.entity.AuditEvent;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.BoostLedgerEntryType;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.MembershipPayment;
import com.oneforall.padobackend.entity.PaymentStatus;
import com.oneforall.padobackend.entity.TransactionEvent;
import com.oneforall.padobackend.entity.TransactionEventType;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.entity.TransactionType;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.TransactionEventRepository;
import com.oneforall.padobackend.repository.TransactionNotificationRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;
import static java.util.function.Function.identity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:pado-membership-transactions;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.membership-seed.enabled=true",
        "app.membership-seed.password=" + MembershipAccountSeedIntegrationTests.PASSWORD,
        "app.payment.mock-enabled=false",
        "app.payment.vietqr.account-number="
})
@ActiveProfiles("demo")
@AutoConfigureMockMvc
class MembershipTransactionSeedIntegrationTests {
    @Autowired
    MembershipTransactionSeedService seed;
    @Autowired
    UserRepository users;
    @Autowired
    MembershipPaymentRepository payments;
    @Autowired
    FinancialTransactionRepository ledger;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionEventRepository events;
    @Autowired
    BoostLedgerRepository boost;
    @Autowired
    TransactionNotificationRepository notifications;
    @Autowired
    AuditEventRepository audit;
    @Autowired
    JwtService jwt;
    @Autowired
    MockMvc mvc;

    @Test
    void startupWritesACompleteBatchAndReplayKeepsTheSameRows() {
        var before = ledger.findByIdempotencyKeyStartingWith(MembershipTransactionSeedService.PAYMENT_KEY_PREFIX);
        var paymentIds = payments.findAll().stream().map(MembershipPayment::getId).toList();
        long auditCount = audit.count();
        assertThat(before).hasSize(80);
        assertThat(payments.findAll().stream().collect(groupingBy(MembershipPayment::getPlanCode, counting())))
                .containsExactlyInAnyOrderEntriesOf(Map.of("BOOST", 50L, "PLUS", 20L, "PRO", 10L));
        assertThat(jdbc.queryForObject("select count(*) from transaction_events", Long.class)).isEqualTo(160);
        assertThat(boost.count()).isEqualTo(80);
        assertThat(notifications.count()).isEqualTo(160);
        Set<Long> payerIds = before.stream().map(FinancialTransaction::getPayerId).collect(toSet());
        var batchAudit = audit.findAll().stream().filter(event -> payerIds.contains(event.getSubjectUserId())).toList();
        assertThat(batchAudit).allSatisfy(event -> assertThat(event.getCreatedAt())
                .isBetween(MembershipSeedFixture.REPORT_FROM.minusSeconds(21 * 86_400L), MembershipSeedFixture.REPORT_TO));
        assertThat(batchAudit.stream().collect(groupingBy(AuditEvent::getEventType, counting())))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        AuditEventType.REGISTRATION_VERIFIED, 80L, AuditEventType.MEMBERSHIP_PAYMENT_CREATED, 80L,
                        AuditEventType.FINANCIAL_TRANSACTION_CREATED, 80L, AuditEventType.FINANCIAL_TRANSACTION_SUCCEEDED, 80L,
                        AuditEventType.MEMBERSHIP_PAYMENT_CONFIRMED, 80L, AuditEventType.BOOST_CREDITED, 80L,
                        AuditEventType.MEMBERSHIP_ACTIVATED, 30L));

        var replay = seed.seed(MembershipAccountSeedIntegrationTests.PASSWORD);

        assertThat(replay).isEqualTo(new MembershipTransactionSeedService.Result(0, 80, 0, 80, 2_220_000));
        assertThat(ledger.findByIdempotencyKeyStartingWith(MembershipTransactionSeedService.PAYMENT_KEY_PREFIX))
                .extracting(FinancialTransaction::getId)
                .containsExactlyInAnyOrderElementsOf(before.stream().map(FinancialTransaction::getId).toList());
        assertThat(jdbc.queryForObject("select count(*) from transaction_events", Long.class)).isEqualTo(160);
        assertThat(boost.count()).isEqualTo(80);
        assertThat(notifications.count()).isEqualTo(160);
        assertThat(payments.findAll()).extracting(MembershipPayment::getId)
                .containsExactlyInAnyOrderElementsOf(paymentIds);
        assertThat(audit.count()).isEqualTo(auditCount);
    }

    @Test
    @Transactional(readOnly = true)
    void reconcilesEverySeedAccountPaymentLedgerTimelineAndBoostCredit() {
        var accountByEmail = users.findByCanonicalEmails(MembershipSeedFixture.scenarios().stream()
                        .map(MembershipSeedFixture.Scenario::email).toList())
                .stream().collect(toMap(User::getEmail, identity()));
        var paymentByUserId = payments.findAll().stream().collect(toMap(MembershipPayment::getUserId, identity()));
        var transactionByPaymentId = ledger.findByIdempotencyKeyStartingWith(MembershipTransactionSeedService.PAYMENT_KEY_PREFIX)
                .stream().collect(toMap(FinancialTransaction::getReferenceId, identity()));

        for (var scenario : MembershipSeedFixture.scenarios()) {
            var account = accountByEmail.get(scenario.email());
            assertThat(account).as("account %s", scenario.email()).isNotNull();
            var payment = paymentByUserId.get(account.getId());
            assertThat(payment).as("payment for %s", scenario.email()).isNotNull();
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
            assertThat(payment.getPlanCode()).isEqualTo(scenario.plan().name());
            assertThat(payment.getAmount()).isEqualByComparingTo(BigDecimal.valueOf(scenario.plan().amountVnd()));
            assertThat(payment.getCreatedAt()).isEqualTo(scenario.paymentCreatedAt());
            assertThat(payment.getPaidAt()).isEqualTo(scenario.paidAt());

            var transaction = transactionByPaymentId.get(payment.getId());
            assertThat(transaction).as("ledger for %s", payment.getPaymentCode()).isNotNull();
            boolean isBoost = scenario.plan() == MembershipSeedFixture.Plan.BOOST;
            assertThat(transaction.getReferenceType()).isEqualTo(TransactionReferenceType.MEMBERSHIP_PAYMENT);
            assertThat(transaction.getPayerId()).isEqualTo(account.getId());
            assertThat(transaction.getType()).isEqualTo(isBoost
                    ? TransactionType.BOOST_PURCHASE : TransactionType.MEMBERSHIP_PAYMENT);
            assertThat(transaction.getStatus()).isEqualTo(TransactionStatus.SUCCEEDED);
            assertThat(transaction.getAmount()).isEqualByComparingTo(payment.getAmount());
            assertThat(transaction.getCompletedAt()).isEqualTo(scenario.paidAt());
            assertThat(transaction.getPendingStage()).isNull();
            assertThat(transaction.getExpiresAt()).isNull();

            var timeline = events.findByTransactionIdOrderByCreatedAtAscIdAsc(transaction.getId(), PageRequest.of(0, 3));
            assertThat(timeline.getContent()).extracting(TransactionEvent::getEventType)
                    .containsExactly(TransactionEventType.TRANSACTION_CREATED, TransactionEventType.PAYMENT_CONFIRMED);
            assertThat(timeline.getContent()).extracting(TransactionEvent::getToStatus)
                    .containsExactly(TransactionStatus.PENDING, TransactionStatus.SUCCEEDED);
            assertThat(timeline.getContent()).extracting(TransactionEvent::getCreatedAt)
                    .containsExactly(scenario.paymentCreatedAt(), scenario.paidAt());

            assertThat(boost.findByUserIdOrderByCreatedAtDescIdDesc(account.getId())).singleElement().satisfies(credit -> {
                assertThat(credit.getEntryType()).isEqualTo(BoostLedgerEntryType.CREDIT);
                assertThat(credit.getSourceType()).isEqualTo(BoostSourceType.MEMBERSHIP_PAYMENT);
                assertThat(credit.getSourceReference()).isEqualTo(payment.getId().toString());
                assertThat(credit.getBalanceBefore()).isZero();
                assertThat(credit.getDelta()).isEqualTo(scenario.plan().boostQuota());
                assertThat(credit.getBalanceAfter()).isEqualTo(account.getBoostBalance());
                assertThat(credit.getCreatedAt()).isEqualTo(scenario.paidAt());
            });
            assertThat(account.getMembershipPlan().getCode()).isEqualTo(isBoost ? "FREE" : scenario.plan().name());
            assertThat(account.getMembershipStartedAt()).isEqualTo(isBoost ? null : scenario.paidAt());
            assertThat(account.getMembershipExpiresAt()).isEqualTo(isBoost ? null : scenario.paidAt().plus(30, ChronoUnit.DAYS));
        }
    }

    @Test
    void adminListReturnsAll80SuccessfulSeedTransactionsAcrossFourPages() throws Exception {
        String adminAuth = "Bearer " + jwt.generateToken(users.findByEmailIgnoreCase("admin@pado.test").orElseThrow());
        List<Long> listedIds = new ArrayList<>();
        for (int page = 0; page < 4; page++) {
            var response = mvc.perform(get("/api/admin/transactions").header("Authorization", adminAuth)
                            .param("status", "SUCCEEDED")
                            .param("from", MembershipSeedFixture.REPORT_FROM.toString())
                            .param("to", MembershipSeedFixture.REPORT_TO.toString())
                            .param("page", Integer.toString(page)).param("size", "20"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements").value(80))
                    .andExpect(jsonPath("$.totalPages").value(4))
                    .andExpect(jsonPath("$.content.length()").value(20))
                    .andExpect(jsonPath("$.last").value(page == 3))
                    .andReturn();
            List<Number> ids = JsonPath.read(response.getResponse().getContentAsString(), "$.content[*].id");
            ids.stream().map(Number::longValue).forEach(listedIds::add);
        }
        assertThat(listedIds).containsExactlyInAnyOrderElementsOf(
                ledger.findByIdempotencyKeyStartingWith(MembershipTransactionSeedService.PAYMENT_KEY_PREFIX)
                        .stream().map(FinancialTransaction::getId).toList());
    }

    @Test
    void servesTheSeedThroughPaymentHistoryTransactionDetailsAndAdminSummary() throws Exception {
        var scenario = MembershipSeedFixture.scenarios().getFirst();
        var payer = users.findByEmailIgnoreCase(scenario.email()).orElseThrow();
        var payment = payments.findByUserIdOrderByCreatedAtDesc(payer.getId()).getFirst();
        var transaction = ledger.findByReferenceTypeAndReferenceId(TransactionReferenceType.MEMBERSHIP_PAYMENT,
                payment.getId()).orElseThrow();
        String payerAuth = "Bearer " + jwt.generateToken(payer);
        String adminAuth = "Bearer " + jwt.generateToken(users.findByEmailIgnoreCase("admin@pado.test").orElseThrow());

        mvc.perform(get("/api/membership/payments").header("Authorization", payerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("PAID"))
                .andExpect(jsonPath("$[0].amount").value(9000))
                .andExpect(jsonPath("$[0].mockPayment").value(true))
                .andExpect(jsonPath("$[0].qrImageUrl").doesNotExist())
                .andExpect(jsonPath("$[0].bankAccountNumber").doesNotExist());
        mvc.perform(get("/api/membership/me").header("Authorization", payerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("FREE"))
                .andExpect(jsonPath("$.boostBalance").value(1));
        mvc.perform(get("/api/transactions/{id}", transaction.getId()).header("Authorization", payerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("BOOST_PURCHASE"))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.completedAt").value(scenario.paidAt().toString()));
        mvc.perform(get("/api/transactions/{id}/events", transaction.getId()).header("Authorization", payerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].eventType").value("TRANSACTION_CREATED"))
                .andExpect(jsonPath("$.content[1].eventType").value("PAYMENT_CONFIRMED"));
        mvc.perform(get("/api/admin/transactions/summary").header("Authorization", adminAuth)
                        .param("from", MembershipSeedFixture.REPORT_FROM.toString())
                        .param("to", MembershipSeedFixture.REPORT_TO.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currencies[0].currency").value("VND"))
                .andExpect(jsonPath("$.currencies[0].platformRevenue").value(2_220_000))
                .andExpect(jsonPath("$.currencies[0].membershipRevenue").value(1_770_000))
                .andExpect(jsonPath("$.currencies[0].boostRevenue").value(450_000))
                .andExpect(jsonPath("$.currencies[0].completedMembershipPayments").value(30))
                .andExpect(jsonPath("$.currencies[0].completedBoostPurchases").value(50));
    }
}
