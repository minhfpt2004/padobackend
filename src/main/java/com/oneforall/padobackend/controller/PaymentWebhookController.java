package com.oneforall.padobackend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oneforall.padobackend.dto.MockPaymentConfirmationResponse;
import com.oneforall.padobackend.dto.PaymentWebhookRequest;
import com.oneforall.padobackend.dto.SePayWebhookRequest;
import com.oneforall.padobackend.dto.SePayWebhookResponse;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.service.MembershipPaymentService;
import com.oneforall.padobackend.service.SePayWebhookVerifier;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
@RequestMapping("/api/payment-webhooks")
public class PaymentWebhookController {
    private final MembershipPaymentService payments;
    private final SePayWebhookVerifier sePayVerifier;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PaymentWebhookController(MembershipPaymentService payments, SePayWebhookVerifier sePayVerifier) {
        this.payments = payments;
        this.sePayVerifier = sePayVerifier;
    }

    @PostMapping("/bank-transfer")
    MockPaymentConfirmationResponse confirmBankTransfer(
            @RequestHeader(name = "X-Payment-Webhook-Secret", required = false) String secret,
            @Valid @RequestBody PaymentWebhookRequest request) {
        return payments.confirmByProvider(request, secret);
    }

    @PostMapping("/sepay")
    SePayWebhookResponse confirmSePay(
            @RequestHeader(name = "X-SePay-Timestamp", required = false) String timestamp,
            @RequestHeader(name = "X-SePay-Signature", required = false) String signature,
            @RequestBody byte[] rawBody) {
        sePayVerifier.verify(timestamp, signature, rawBody);
        try {
            payments.confirmBySePay(objectMapper.readValue(rawBody, SePayWebhookRequest.class));
        } catch (IOException exception) {
            throw new BadRequestException("Malformed SePay webhook payload");
        }
        return new SePayWebhookResponse(true);
    }
}
