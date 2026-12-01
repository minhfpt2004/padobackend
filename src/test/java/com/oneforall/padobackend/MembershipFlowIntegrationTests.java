package com.oneforall.padobackend;

import com.oneforall.padobackend.config.MembershipPlanInitializer;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.containsString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MembershipFlowIntegrationTests {
    private static final Pattern TOKEN = Pattern.compile("\\\"accessToken\\\":\\\"([^\\\"]+)\\\"");
    private static final Pattern ID = Pattern.compile("\\\"id\\\":(\\d+)");

    @Autowired
    MockMvc mvc;

    @Autowired
    BoostLedgerRepository boostLedger;

    @Autowired
    FinancialTransactionRepository transactions;

    @Autowired
    MembershipPlanInitializer catalog;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EntityManager entityManager;

    @Test
    void mockPaymentPersistsAndActivatesMembershipOrBoostExactlyOnce() throws Exception {
        assertCatalogPrices();

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String email = "membership-" + suffix + "@pado.test";
        String password = "StrongPassword123!";
        register(email, password);
        String token = login(email, password);

        mvc.perform(get("/api/membership/me").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("FREE"))
                .andExpect(jsonPath("$.boostBalance").value(0));

        mvc.perform(post("/api/membership/payments")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planCode\":\"FREE\",\"paymentMethod\":\"QR\"}"))
                .andExpect(status().isBadRequest());

        long boostPaymentId = createPayment(token, "BOOST", 9000);
        mvc.perform(post("/api/membership/payments/{id}/mock-confirm", boostPaymentId)
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.status").value("PAID"))
                .andExpect(jsonPath("$.payment.mockPayment").value(true))
                .andExpect(jsonPath("$.membership.planCode").value("FREE"))
                .andExpect(jsonPath("$.membership.boostBalance").value(1));
        var boostCredit = boostLedger.findBySourceTypeAndSourceReference(
                BoostSourceType.MEMBERSHIP_PAYMENT, String.valueOf(boostPaymentId)).orElseThrow();
        assertThat(boostCredit.getDelta()).isEqualTo(1);
        assertThat(boostCredit.getBalanceBefore()).isZero();
        assertThat(boostCredit.getBalanceAfter()).isEqualTo(1);

        mvc.perform(post("/api/membership/payments/{id}/mock-confirm", boostPaymentId)
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membership.boostBalance").value(1));
        assertThat(boostLedger.countBySourceTypeAndSourceReference(
                BoostSourceType.MEMBERSHIP_PAYMENT, String.valueOf(boostPaymentId))).isEqualTo(1);

        long plusPaymentId = createPayment(token, "PLUS", 39000);
        mvc.perform(post("/api/membership/payments/{id}/mock-confirm", plusPaymentId)
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membership.planCode").value("PLUS"))
                .andExpect(jsonPath("$.membership.boostBalance").value(6))
                .andExpect(jsonPath("$.membership.startedAt").isNotEmpty())
                .andExpect(jsonPath("$.membership.expiresAt").isNotEmpty());
        var plusCredit = boostLedger.findBySourceTypeAndSourceReference(
                BoostSourceType.MEMBERSHIP_PAYMENT, String.valueOf(plusPaymentId)).orElseThrow();
        assertThat(plusCredit.getBalanceBefore()).isEqualTo(1);
        assertThat(plusCredit.getBalanceAfter()).isEqualTo(6);

        mvc.perform(get("/api/auth/me").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipPlanCode").value("PLUS"))
                .andExpect(jsonPath("$.boostBalance").value(6));

        mvc.perform(get("/api/membership/payments").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[*].status", hasItem("PAID")));

        long cancelledId = createPayment(token, "PRO", 99000);
        mvc.perform(delete("/api/membership/payments/{id}", cancelledId)
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(post("/api/membership/payments/{id}/mock-confirm", cancelledId)
                        .header("Authorization", bearer(token)))
                .andExpect(status().isConflict());

        long adminConfirmedId = createPayment(token, "PRO", 99000);
        String adminToken = login("admin@pado.test", "AdminTestPassword123!");
        mvc.perform(post("/api/admin/membership/payments/{id}/confirm", adminConfirmedId)
                        .header("Authorization", bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.status").value("PAID"))
                .andExpect(jsonPath("$.membership.planCode").value("PRO"))
                .andExpect(jsonPath("$.membership.boostBalance").value(21));
    }

    @Test
    @Transactional
    void upgradesExistingCatalogOnceAndHonorsPendingBoostCombo() throws Exception {
        jdbc.update("delete from app_schema_migrations where version = ?", MembershipPlanInitializer.PRICING_VERSION);
        jdbc.update("update membership_plans set price = 39000, boost_quota = 5 where code = 'BOOST'");
        jdbc.update("update membership_plans set price = 29000 where code = 'PLUS'");
        jdbc.update("update membership_plans set price = 79000 where code = 'PRO'");
        String email = "legacy-boost-" + UUID.randomUUID() + "@pado.test";
        String password = "StrongPassword123!";
        register(email, password);
        String token = login(email, password);
        long legacyPayment = createPayment(token, "BOOST", 39000);
        entityManager.flush();
        jdbc.update("update membership_payments set boost_quota_snapshot = null where id = ?", legacyPayment);
        entityManager.clear();

        catalog.run(null);
        assertCatalogPrices();

        mvc.perform(post("/api/membership/payments/{id}/mock-confirm", legacyPayment)
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.amount").value(39000))
                .andExpect(jsonPath("$.membership.boostBalance").value(5));
        assertThat(transactions.findByReferenceTypeAndReferenceId(TransactionReferenceType.MEMBERSHIP_PAYMENT,
                legacyPayment).orElseThrow().getAmount()).isEqualByComparingTo("39000");
        createPayment(token, "BOOST", 9000);

        entityManager.flush();
        jdbc.update("update membership_plans set price = 42000 where code = 'PLUS'");
        entityManager.clear();
        catalog.run(null);
        assertThat(jdbc.queryForObject("select price from membership_plans where code = 'PLUS'", BigDecimal.class))
                .isEqualByComparingTo("42000");
    }

    private void assertCatalogPrices() throws Exception {
        mvc.perform(get("/api/membership/plans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code == 'FREE' && @.price == 0)]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.code == 'BOOST' && @.price == 9000 && @.boostQuota == 1)]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.code == 'PLUS' && @.price == 39000 && @.boostQuota == 5)]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.code == 'PRO' && @.price == 99000 && @.boostQuota == 15)]").isNotEmpty());
    }

    private long createPayment(String token, String planCode, int amount) throws Exception {
        ResultActions action = mvc.perform(post("/api/membership/payments")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planCode\":\"" + planCode + "\",\"paymentMethod\":\"QR\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.amount").value(amount))
                .andExpect(jsonPath("$.qrImageUrl").value(containsString("?amount=" + amount + "&")))
                .andExpect(jsonPath("$.transferContent").value(org.hamcrest.Matchers.startsWith("PADO")))
                .andExpect(jsonPath("$.bankName").value("Vietcombank"));
        MvcResult result = action.andReturn();
        Matcher matcher = ID.matcher(result.getResponse().getContentAsString());
        if (!matcher.find()) throw new AssertionError("Payment id not found");
        long paymentId = Long.parseLong(matcher.group(1));
        assertThat(transactions.findByReferenceTypeAndReferenceId(TransactionReferenceType.MEMBERSHIP_PAYMENT,
                paymentId).orElseThrow().getAmount()).isEqualByComparingTo(BigDecimal.valueOf(amount));
        return paymentId;
    }

    private void register(String email, String password) throws Exception {
        AuthTestHelper.registerAndVerify(mvc, email, password);
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(authBody(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        Matcher matcher = TOKEN.matcher(result.getResponse().getContentAsString());
        if (!matcher.find()) throw new AssertionError("Access token not found");
        return matcher.group(1);
    }

    private String authBody(String email, String password) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }
}
