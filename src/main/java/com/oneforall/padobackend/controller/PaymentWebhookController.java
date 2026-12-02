package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.MockPaymentConfirmationResponse;
import com.oneforall.padobackend.dto.PaymentWebhookRequest;
import com.oneforall.padobackend.service.MembershipPaymentService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payment-webhooks")
public class PaymentWebhookController {
    private final MembershipPaymentService payments;

    public PaymentWebhookController(MembershipPaymentService payments) {
        this.payments = payments;
    }

    @PostMapping("/bank-transfer")
    MockPaymentConfirmationResponse confirmBankTransfer(
            @RequestHeader(name = "X-Payment-Webhook-Secret", required = false) String secret,
            @Valid @RequestBody PaymentWebhookRequest request) {
        return payments.confirmByProvider(request, secret);
    }
}
