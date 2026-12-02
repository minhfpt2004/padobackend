package com.oneforall.padobackend.service;

import com.oneforall.padobackend.exception.ForbiddenException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

@Component
public class SePayWebhookVerifier {
    private static final String SIGNATURE_PREFIX = "sha256=";
    private final byte[] secret;
    private final long maxClockSkewSeconds;

    public SePayWebhookVerifier(
            @Value("${app.payment.sepay.webhook-secret:}") String secret,
            @Value("${app.payment.sepay.max-clock-skew-seconds:300}") long maxClockSkewSeconds) {
        this.secret = secret.trim().getBytes(StandardCharsets.UTF_8);
        this.maxClockSkewSeconds = maxClockSkewSeconds;
    }

    public void verify(String timestampHeader, String signatureHeader, byte[] rawBody) {
        if (secret.length == 0 || maxClockSkewSeconds < 1 || timestampHeader == null
                || signatureHeader == null || rawBody == null) {
            throw invalidSignature();
        }

        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader);
        } catch (NumberFormatException exception) {
            throw invalidSignature();
        }
        long now = Instant.now().getEpochSecond();
        if (timestamp < now - maxClockSkewSeconds || timestamp > now + maxClockSkewSeconds) {
            throw new ForbiddenException("Expired SePay webhook signature");
        }

        String expected = SIGNATURE_PREFIX + sign(timestampHeader, rawBody);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                signatureHeader.trim().toLowerCase().getBytes(StandardCharsets.US_ASCII))) {
            throw invalidSignature();
        }
    }

    private String sign(String timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(rawBody));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", exception);
        }
    }

    private ForbiddenException invalidSignature() {
        return new ForbiddenException("Invalid SePay webhook signature");
    }
}
