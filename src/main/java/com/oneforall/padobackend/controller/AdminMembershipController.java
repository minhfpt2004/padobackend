package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.MembershipPaymentResponse;
import com.oneforall.padobackend.dto.MembershipPlanResponse;
import com.oneforall.padobackend.dto.MockPaymentConfirmationResponse;
import com.oneforall.padobackend.dto.UpsertMembershipPlanRequest;
import com.oneforall.padobackend.service.MembershipPaymentService;
import com.oneforall.padobackend.service.MembershipPlanService;
import com.oneforall.padobackend.service.LegacyTransactionReadService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/membership")
public class AdminMembershipController {
    private final MembershipPlanService planService;
    private final MembershipPaymentService paymentService;
    private final LegacyTransactionReadService reads;

    public AdminMembershipController(MembershipPlanService planService, MembershipPaymentService paymentService,
                                     LegacyTransactionReadService reads) {
        this.planService = planService;
        this.paymentService = paymentService;
        this.reads = reads;
    }

    @GetMapping("/plans")
    List<MembershipPlanResponse> plans() {
        return planService.allPlans();
    }

    @PostMapping("/plans")
    ResponseEntity<MembershipPlanResponse> create(@Valid @RequestBody UpsertMembershipPlanRequest request,
                                                  Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(planService.create(request, authentication.getName()));
    }

    @PutMapping("/plans/{code}")
    MembershipPlanResponse update(@PathVariable String code,
                                  @Valid @RequestBody UpsertMembershipPlanRequest request,
                                  Authentication authentication) {
        return planService.update(code, request, authentication.getName());
    }

    @DeleteMapping("/plans/{code}")
    MembershipPlanResponse hide(@PathVariable String code, Authentication authentication) {
        return planService.hide(code, authentication.getName());
    }

    @GetMapping("/payments")
    List<MembershipPaymentResponse> payments(Authentication authentication) {
        return reads.adminPayments(authentication.getName());
    }

    @PostMapping("/payments/{paymentId}/confirm")
    MockPaymentConfirmationResponse confirmPayment(@PathVariable Long paymentId,
                                                    Authentication authentication) {
        return paymentService.confirmByAdmin(paymentId, authentication.getName());
    }
}
