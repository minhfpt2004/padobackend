package com.oneforall.padobackend;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:pado-registration-apps-script;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.email.provider=apps-script",
        "app.email.apps-script.secret=" + RegistrationAppsScriptIntegrationTests.TEST_SECRET,
        "app.auth.otp.fixed-code=ignore-this-in-email-mode",
        "app.auth.otp.expose-code=true"
})
@AutoConfigureMockMvc
class RegistrationAppsScriptIntegrationTests {
    static final String TEST_SECRET = "local-apps-script-integration-test-key";
    private static final String SUCCESS_EMAIL = "apps-script-ok@example.test";
    private static final String REJECTED_EMAIL = "apps-script-rejected@example.test";
    private static final Map<String, String> OUTBOX = new ConcurrentHashMap<>();
    private static final HttpServer APPS_SCRIPT = startProvider();

    @Autowired
    MockMvc mvc;

    @DynamicPropertySource
    static void providerUrl(DynamicPropertyRegistry registry) {
        registry.add("app.email.apps-script.url", () -> "http://127.0.0.1:" + APPS_SCRIPT.getAddress().getPort() + "/exec");
    }

    @AfterAll
    static void stopProvider() {
        APPS_SCRIPT.stop(0);
    }

    @Test
    void sendsSignedEmailAndUsesTheDeliveredOtpToFinishRegistration() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration(SUCCESS_EMAIL)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.deliveryMode").value("EMAIL"))
                .andExpect(jsonPath("$.developmentOtp").doesNotExist());

        String sent = OUTBOX.get(SUCCESS_EMAIL);
        assertThat(sent).isNotNull();
        long timestamp = JsonPath.<Number>read(sent, "$.timestamp").longValue();
        assertThat(timestamp).isBetween(Instant.now().minusSeconds(90).getEpochSecond(), Instant.now().getEpochSecond());
        String payload = JsonPath.read(sent, "$.payload");
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] signature = hmac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8));
        assertThat(JsonPath.<String>read(sent, "$.signature")).isEqualTo(Base64.getEncoder().encodeToString(signature));
        assertThat(JsonPath.<Integer>read(payload, "$.expiresInMinutes")).isPositive();
        String otp = JsonPath.read(payload, "$.otp");
        assertThat(otp).matches("[0-9]{6}");

        mvc.perform(post("/api/auth/register/verify").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + SUCCESS_EMAIL + "\",\"otp\":\"" + otp + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.email").value(SUCCESS_EMAIL));
    }

    @Test
    void rollsBackRegistrationWhenAppsScriptReportsFailureWithHttp200() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration(REJECTED_EMAIL)))
                .andExpect(status().isServiceUnavailable());

        assertThat(OUTBOX).containsKey(REJECTED_EMAIL);
        mvc.perform(post("/api/auth/register/resend").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + REJECTED_EMAIL + "\"}"))
                .andExpect(status().isNotFound());
    }

    private static String registration(String email) {
        return "{\"email\":\"" + email + "\",\"password\":\"FixturePassword123!\",\"displayName\":\"Email Test\"}";
    }

    private static HttpServer startProvider() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/exec", exchange -> {
                try (exchange) {
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    String payload = JsonPath.read(body, "$.payload");
                    String recipient = JsonPath.read(payload, "$.email");
                    OUTBOX.put(recipient, body);
                    byte[] response = ("{\"ok\":" + !REJECTED_EMAIL.equals(recipient) + "}").getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
