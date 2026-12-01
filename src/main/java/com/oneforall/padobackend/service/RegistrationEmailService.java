package com.oneforall.padobackend.service;

import com.oneforall.padobackend.exception.EmailDeliveryException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class RegistrationEmailService {
    private static final Logger log = LoggerFactory.getLogger(RegistrationEmailService.class);
    static final String DELIVERY_ERROR = "Không thể gửi email xác minh. Vui lòng thử lại sau.";

    private final String provider;
    private final String resendApiKey;
    private final String from;
    private final RestClient resendClient;
    private final AppsScriptRegistrationEmailService appsScript;

    public RegistrationEmailService(
            @Value("${app.email.provider:log}") String provider,
            @Value("${app.email.resend.api-key:}") String resendApiKey,
            @Value("${app.email.from:}") String from,
            @Value("${app.email.resend.url:https://api.resend.com/emails}") String resendUrl,
            AppsScriptRegistrationEmailService appsScript
    ) {
        this.provider = provider.trim().toLowerCase(Locale.ROOT);
        this.resendApiKey = resendApiKey.trim();
        this.from = from.trim();
        this.appsScript = appsScript;
        var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
        var requestFactory = new JdkClientHttpRequestFactory(transport);
        requestFactory.setReadTimeout(Duration.ofSeconds(8));
        this.resendClient = RestClient.builder().baseUrl(resendUrl).requestFactory(requestFactory).build();
    }

    boolean usesLocalLog() {
        return "log".equals(provider);
    }

    public String sendRegistrationOtp(String email, String otp, long expiresInMinutes) {
        if (usesLocalLog()) {
            log.warn("LOCAL OTP delivery for {}: {} (expires in {} minutes)", email, otp, expiresInMinutes);
            return "LOCAL_LOG";
        }
        if ("apps-script".equals(provider)) {
            appsScript.send(email, otp, expiresInMinutes);
            return "EMAIL";
        }
        if (!"resend".equals(provider)) {
            log.error("Unsupported registration email provider");
            throw new EmailDeliveryException(DELIVERY_ERROR);
        }
        if (resendApiKey.isBlank() || from.isBlank()) {
            log.error("Registration email requires RESEND_API_KEY and EMAIL_FROM");
            throw new EmailDeliveryException(DELIVERY_ERROR);
        }

        Map<String, Object> payload = Map.of(
                "from", from,
                "to", List.of(email),
                "subject", "[PADO] Mã xác minh đăng ký",
                "text", "Mã xác minh đăng ký PADO của bạn là %s, có hiệu lực trong %d phút."
                        .formatted(otp, expiresInMinutes),
                "html", html(otp, expiresInMinutes)
        );
        try {
            resendClient.post()
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + resendApiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
            return "EMAIL";
        } catch (RestClientResponseException exception) {
            log.error("Resend rejected registration email with HTTP {}", exception.getStatusCode().value());
            throw new EmailDeliveryException(DELIVERY_ERROR);
        } catch (RestClientException exception) {
            log.error("Resend request for registration email failed ({})", exception.getClass().getSimpleName());
            throw new EmailDeliveryException(DELIVERY_ERROR);
        }
    }

    private String html(String otp, long expiresInMinutes) {
        return """
                <div style="font-family:Arial,sans-serif;max-width:480px;margin:auto;padding:24px;border:1px solid #e2e8f0;border-radius:16px">
                  <h1 style="color:#0369a1;text-align:center">PADO</h1>
                  <p>Bạn vừa yêu cầu tạo tài khoản PADO. Mã xác minh của bạn là:</p>
                  <div style="font-size:32px;font-weight:800;letter-spacing:8px;text-align:center;color:#0284c7;padding:18px;background:#f0f9ff;border-radius:12px">%s</div>
                  <p>Mã có hiệu lực trong %d phút. Không chia sẻ mã này với bất kỳ ai.</p>
                  <p style="color:#64748b;font-size:12px">Nếu bạn không thực hiện yêu cầu này, hãy bỏ qua email.</p>
                </div>
                """.formatted(otp, expiresInMinutes);
    }
}
