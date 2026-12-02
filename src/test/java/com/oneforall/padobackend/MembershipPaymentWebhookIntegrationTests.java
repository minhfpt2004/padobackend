package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.payment.webhook-secret=test-payment-webhook-secret-at-least-32-bytes",
        "app.payment.sepay.webhook-secret=test-sepay-webhook-secret-at-least-32-bytes"
})
@AutoConfigureMockMvc
class MembershipPaymentWebhookIntegrationTests {
    private static final String WEBHOOK_SECRET = "test-payment-webhook-secret-at-least-32-bytes";
    private static final String SEPAY_WEBHOOK_SECRET = "test-sepay-webhook-secret-at-least-32-bytes";
    private static final Pattern TOKEN = Pattern.compile("\\\"accessToken\\\":\\\"([^\\\"]+)\\\"");
    private static final Pattern ID = Pattern.compile("\\\"id\\\":(\\d+)");
    private static final Pattern PAYMENT_CODE = Pattern.compile("\\\"paymentCode\\\":\\\"([^\\\"]+)\\\"");

    @Autowired
    MockMvc mvc;

    @Autowired
    BoostLedgerRepository boostLedger;

    @Test
    void verifiedBankTransferCreditsBoostAndActivatesMembershipExactlyOnce() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String email = "webhook-payment-" + suffix + "@pado.test";
        String password = "StrongPassword123!";
        AuthTestHelper.registerAndVerify(mvc, email, password);
        String token = login(email, password);

        PaymentRef boost = createPayment(token, "BOOST");
        webhook(boost.code(), 9000, "bank-tx-boost", null)
                .andExpect(status().isForbidden());
        webhook(boost.code(), 8000, "bank-tx-boost", WEBHOOK_SECRET)
                .andExpect(status().isConflict());
        mvc.perform(get("/api/membership/payments/{id}", boost.id())
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));
        mvc.perform(get("/api/membership/me").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.boostBalance").value(0));

        PaymentRef paidBoost = createPayment(token, "BOOST");
        webhook(paidBoost.code(), 9000, "bank-tx-boost-correct", WEBHOOK_SECRET)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.status").value("PAID"))
                .andExpect(jsonPath("$.membership.planCode").value("FREE"))
                .andExpect(jsonPath("$.membership.boostBalance").value(1));

        webhook(paidBoost.code(), 9000, "bank-tx-boost-correct", WEBHOOK_SECRET)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membership.boostBalance").value(1));
        assertThat(boostLedger.countBySourceTypeAndSourceReference(
                BoostSourceType.MEMBERSHIP_PAYMENT, String.valueOf(boost.id()))).isZero();
        assertThat(boostLedger.countBySourceTypeAndSourceReference(
                BoostSourceType.MEMBERSHIP_PAYMENT, String.valueOf(paidBoost.id()))).isEqualTo(1);

        webhook(paidBoost.code(), 9000, "different-bank-transaction", WEBHOOK_SECRET)
                .andExpect(status().isConflict());

        PaymentRef plus = createPayment(token, "PLUS");
        webhook(plus.code(), 39000, "bank-tx-plus", WEBHOOK_SECRET)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membership.planCode").value("PLUS"))
                .andExpect(jsonPath("$.membership.boostBalance").value(6))
                .andExpect(jsonPath("$.membership.startedAt").isNotEmpty())
                .andExpect(jsonPath("$.membership.expiresAt").isNotEmpty());
    }

    @Test
    void verifiedSePayWebhookExtractsPaymentCodeAndCreditsBoostExactlyOnce() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String email = "sepay-payment-" + suffix + "@pado.test";
        String password = "StrongPassword123!";
        AuthTestHelper.registerAndVerify(mvc, email, password);
        String token = login(email, password);
        PaymentRef payment = createPayment(token, "BOOST");
        String body = "{\"id\":92704,\"gateway\":\"Vietcombank\","
                + "\"transactionDate\":\"2026-12-02 12:30:00\","
                + "\"accountNumber\":\"1025835104\",\"code\":null,"
                + "\"content\":\"FT26336 " + payment.code() + " chuyen tien\","
                + "\"transferType\":\"in\",\"description\":\"\","
                + "\"transferAmount\":9000,\"accumulated\":100000,"
                + "\"referenceCode\":\"FT26336\"}";

        mvc.perform(post("/api/payment-webhooks/sepay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());

        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String signature = sePaySignature(timestamp, body);
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/payment-webhooks/sepay")
                            .header("X-SePay-Timestamp", timestamp)
                            .header("X-SePay-Signature", signature)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));
        }

        mvc.perform(get("/api/membership/payments/{id}", payment.id())
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"));
        mvc.perform(get("/api/membership/me").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.boostBalance").value(1));
        assertThat(boostLedger.countBySourceTypeAndSourceReference(
                BoostSourceType.MEMBERSHIP_PAYMENT, String.valueOf(payment.id()))).isEqualTo(1);
    }

    private PaymentRef createPayment(String token, String planCode) throws Exception {
        MvcResult result = mvc.perform(post("/api/membership/payments")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planCode\":\"" + planCode + "\",\"paymentMethod\":\"QR\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        Matcher id = ID.matcher(body);
        Matcher code = PAYMENT_CODE.matcher(body);
        if (!id.find() || !code.find()) throw new AssertionError("Payment identity not found");
        return new PaymentRef(Long.parseLong(id.group(1)), code.group(1));
    }

    private org.springframework.test.web.servlet.ResultActions webhook(
            String transferContent, int amount, String providerTransactionId, String secret) throws Exception {
        var request = post("/api/payment-webhooks/bank-transfer")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"transferContent\":\"" + transferContent + "\",\"amount\":" + amount
                        + ",\"providerTransactionId\":\"" + providerTransactionId + "\"}");
        if (secret != null) request.header("X-Payment-Webhook-Secret", secret);
        return mvc.perform(request);
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        Matcher matcher = TOKEN.matcher(result.getResponse().getContentAsString());
        if (!matcher.find()) throw new AssertionError("Access token not found");
        return matcher.group(1);
    }

    private String sePaySignature(String timestamp, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SEPAY_WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] hash = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
        return "sha256=" + HexFormat.of().formatHex(hash);
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private record PaymentRef(long id, String code) {
    }
}
