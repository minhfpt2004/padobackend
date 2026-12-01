package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.CreateOrderRequest;
import com.oneforall.padobackend.dto.OrderResponse;
import com.oneforall.padobackend.dto.UpdateOrderStatusRequest;
import com.oneforall.padobackend.service.OrderService;
import com.oneforall.padobackend.service.LegacyTransactionReadService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    private final OrderService orderService;
    private final LegacyTransactionReadService reads;

    public OrderController(OrderService orderService, LegacyTransactionReadService reads) {
        this.orderService = orderService;
        this.reads = reads;
    }

    @PostMapping
    ResponseEntity<OrderResponse> create(@Valid @RequestBody CreateOrderRequest request,
                                         @RequestHeader(name = "Idempotency-Key", required = false) String key,
                                         Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(reads.refreshOrder(authentication.getName(),
                        orderService.create(request, authentication.getName(), key)));
    }

    @GetMapping("/purchases")
    List<OrderResponse> purchases(Authentication authentication) {
        return reads.purchases(authentication.getName());
    }

    @GetMapping("/sales")
    List<OrderResponse> sales(Authentication authentication) {
        return reads.sales(authentication.getName());
    }

    @GetMapping("/sales/pending")
    List<OrderResponse> pendingSales(Authentication authentication) {
        return reads.pendingSales(authentication.getName());
    }

    @GetMapping("/{id}")
    OrderResponse findById(@PathVariable Long id, Authentication authentication) {
        return reads.order(authentication.getName(), id);
    }

    @PatchMapping("/{id}/status")
    OrderResponse updateStatus(@PathVariable Long id,
                               @Valid @RequestBody UpdateOrderStatusRequest request,
                               Authentication authentication) {
        return orderService.updateStatus(id, request.status(), authentication.getName(), request.reason());
    }
}
