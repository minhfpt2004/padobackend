package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.BoostHistoryPageResponse;
import com.oneforall.padobackend.dto.BoostLedgerItemResponse;
import com.oneforall.padobackend.dto.BoostProductResponse;
import com.oneforall.padobackend.service.ProductBoostService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api")
public class ProductBoostController {
    private final ProductBoostService boostService;

    public ProductBoostController(ProductBoostService boostService) {
        this.boostService = boostService;
    }

    @PostMapping("/products/{productId}/boosts")
    BoostProductResponse boostProduct(
            @PathVariable @Positive Long productId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {
        return boostService.boostProduct(
                productId, authentication.getName(), idempotencyKey);
    }

    @GetMapping("/boosts/me")
    BoostHistoryPageResponse history(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Authentication authentication) {
        return boostService.history(authentication.getName(), page, size);
    }

    @GetMapping("/boosts/me/{entryId}")
    BoostLedgerItemResponse historyEntry(@PathVariable @Positive Long entryId, Authentication authentication) {
        return boostService.historyEntry(authentication.getName(), entryId);
    }
}
