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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:pado-registration-email;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.email.provider=resend",
        "app.email.from=PADO <verify@example.test>",
        "app.email.resend.api-key=local-provider-fixture",
        "app.auth.otp.fixed-code=ignore-this-in-email-mode",
        "app.auth.otp.expose-code=true"
})
@AutoConfigureMockMvc
class RegistrationEmailDeliveryIntegrationTests {
    private static final String SUCCESS_EMAIL = "verify-email@example.test";
    private static final String REJECTED_EMAIL = "rejected-email@example.test";
    private static final Map<String, Mail> OUTBOX = new ConcurrentHashMap<>();
    private static final Pattern OTP = Pattern.compile("\\b[0-9]{6}\\b");
    private static final HttpServer RESEND = startProvider();

    @Autowired
    MockMvc mvc;

    @DynamicPropertySource
    static void providerUrl(DynamicPropertyRegistry registry) {
        registry.add("app.email.resend.url", () -> "http://127.0.0.1:" + RESEND.getAddress().getPort() + "/emails");
    }

    @AfterAll
    static void stopProvider() {
        RESEND.stop(0);
    }

    @Test
    void emailsTheCodeAndVerifiesTheRegistrationWithoutExposingTheOtpInTheApi() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration(SUCCESS_EMAIL)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.deliveryMode").value("EMAIL"))
                .andExpect(jsonPath("$.developmentOtp").doesNotExist());
        assertThat(OUTBOX.get(SUCCESS_EMAIL).requests()).isEqualTo(1);

        mvc.perform(post("/api/auth/register/resend").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + SUCCESS_EMAIL + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryMode").value("EMAIL"))
                .andExpect(jsonPath("$.developmentOtp").doesNotExist());

        Mail resent = OUTBOX.get(SUCCESS_EMAIL);
        assertThat(resent.requests()).isEqualTo(2);
        assertThat(resent.authorization()).isEqualTo("Bearer local-provider-fixture");
        assertThat(resent.type()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        assertThat(JsonPath.<String>read(resent.body(), "$.from")).isEqualTo("PADO <verify@example.test>");
        var matcher = OTP.matcher(JsonPath.<String>read(resent.body(), "$.text"));
        assertThat(matcher.find()).isTrue();
        assertThat(JsonPath.<String>read(resent.body(), "$.html")).contains(matcher.group());

        mvc.perform(post("/api/auth/register/verify").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + SUCCESS_EMAIL + "\",\"otp\":\"" + matcher.group() + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.email").value(SUCCESS_EMAIL));
    }

    @Test
    void rejectsRegistrationWhenTheProviderRejectsTheEmail() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration(REJECTED_EMAIL)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("Không thể gửi email xác minh. Vui lòng thử lại sau."));
        mvc.perform(post("/api/auth/register/resend").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + REJECTED_EMAIL + "\"}"))
                .andExpect(status().isNotFound());
        assertThat(OUTBOX.get(REJECTED_EMAIL).requests()).isEqualTo(1);
    }

    private static String registration(String email) {
        return "{\"email\":\"" + email + "\",\"password\":\"FixturePassword123!\",\"displayName\":\"Email Test\"}";
    }

    private static HttpServer startProvider() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/emails", exchange -> {
                try (exchange) {
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    String recipient = JsonPath.read(body, "$.to[0]");
                    var headers = exchange.getRequestHeaders();
                    OUTBOX.compute(recipient, (key, previous) -> new Mail(body, headers.getFirst("Authorization"),
                            headers.getFirst("Content-Type"), previous == null ? 1 : previous.requests() + 1));
                    exchange.sendResponseHeaders(REJECTED_EMAIL.equals(recipient) ? 403 : 200, -1);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private record Mail(String body, String authorization, String type, int requests) {}
}
