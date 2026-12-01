package com.oneforall.padobackend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oneforall.padobackend.exception.EmailDeliveryException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

@Service
class AppsScriptRegistrationEmailService {
    private static final Logger log = LoggerFactory.getLogger(AppsScriptRegistrationEmailService.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(6);

    private final String webAppUrl;
    private final String secret;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    AppsScriptRegistrationEmailService(
            @Value("${app.email.apps-script.url:}") String webAppUrl,
            @Value("${app.email.apps-script.secret:}") String secret
    ) {
        this.webAppUrl = webAppUrl.trim();
        this.secret = secret.trim();
    }

    void send(String email, String otp, long expiresInMinutes) {
        try {
            var endpoint = URI.create(webAppUrl);
            if (secret.length() < 32 || !isWebAppEndpoint(endpoint)) {
                log.error("Registration email requires an Apps Script /exec URL and APPS_SCRIPT_OTP_SECRET");
                throw new EmailDeliveryException(RegistrationEmailService.DELIVERY_ERROR);
            }

            long timestamp = Instant.now().getEpochSecond();
            String payload = json.writeValueAsString(new OtpMail(email, otp, expiresInMinutes));
            String signature = sign(timestamp, payload);
            String body = json.writeValueAsString(new SignedRequest(timestamp, payload, signature));
            var request = HttpRequest.newBuilder(endpoint)
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 302 || response.statusCode() == 303) {
                response = readContentServiceResponse(response);
            }
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                var result = json.readTree(response.body());
                if (result != null && result.path("ok").booleanValue()) {
                    return;
                }
            }
            log.error("Apps Script did not confirm registration email delivery (HTTP {})", response.statusCode());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            log.warn("Apps Script registration email request was interrupted");
        } catch (IOException | GeneralSecurityException | IllegalArgumentException exception) {
            log.error("Apps Script registration email request failed ({})", exception.getClass().getSimpleName());
        }
        throw new EmailDeliveryException(RegistrationEmailService.DELIVERY_ERROR);
    }

    private String sign(long timestamp, String payload) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] signature = mac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(signature);
    }

    private HttpResponse<String> readContentServiceResponse(HttpResponse<String> response)
            throws IOException, InterruptedException {
        // ContentService redirects to a one-time URL. Fetch it with a GET and omit the signed body.
        URI location = URI.create(response.headers().firstValue("Location").orElse(""));
        if (!isGoogleHttps(location, "script.googleusercontent.com")) {
            return response;
        }
        var request = HttpRequest.newBuilder(location).timeout(REQUEST_TIMEOUT).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    static boolean isWebAppEndpoint(URI endpoint) {
        if (isGoogleHttps(endpoint, "script.google.com")) {
            return endpoint.getRawPath().matches("/(?:macros|a/macros/[A-Za-z0-9.-]+)/s/[A-Za-z0-9_-]+/exec")
                    && endpoint.getQuery() == null && endpoint.getFragment() == null;
        }
        return "http".equalsIgnoreCase(endpoint.getScheme()) && "127.0.0.1".equals(endpoint.getHost())
                && endpoint.getUserInfo() == null;
    }

    private static boolean isGoogleHttps(URI uri, String host) {
        return "https".equalsIgnoreCase(uri.getScheme()) && host.equalsIgnoreCase(uri.getHost())
                && uri.getUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    private record OtpMail(String email, String otp, long expiresInMinutes) {}

    private record SignedRequest(long timestamp, String payload, String signature) {}
}
