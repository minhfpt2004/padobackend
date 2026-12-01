package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.TransactionEventResponse;
import com.oneforall.padobackend.dto.TransactionListQuery;
import com.oneforall.padobackend.dto.TransactionPageResponse;
import com.oneforall.padobackend.dto.TransactionResponse;
import com.oneforall.padobackend.service.TransactionQueryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/transactions")
public class TransactionController {
    private final TransactionQueryService transactions;

    public TransactionController(TransactionQueryService transactions) {
        this.transactions = transactions;
    }

    @GetMapping("/purchases")
    TransactionPageResponse<TransactionResponse> purchases(Authentication actor,
                                                           @Valid @ModelAttribute TransactionListQuery query) {
        return transactions.purchases(actor.getName(), query);
    }

    @GetMapping("/sales")
    TransactionPageResponse<TransactionResponse> sales(Authentication actor,
                                                       @Valid @ModelAttribute TransactionListQuery query) {
        return transactions.sales(actor.getName(), query);
    }

    @GetMapping("/{id}")
    TransactionResponse detail(Authentication actor, @PathVariable @Positive long id) {
        return transactions.participantDetail(actor.getName(), id);
    }

    @GetMapping("/{id}/events")
    TransactionPageResponse<TransactionEventResponse> events(
            Authentication actor, @PathVariable @Positive long id,
            @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return transactions.participantEvents(actor.getName(), id, page, size);
    }
}
