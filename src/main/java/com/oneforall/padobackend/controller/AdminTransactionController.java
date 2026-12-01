package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.TransactionEventResponse;
import com.oneforall.padobackend.dto.TransactionListQuery;
import com.oneforall.padobackend.dto.TransactionPageResponse;
import com.oneforall.padobackend.dto.TransactionResponse;
import com.oneforall.padobackend.dto.TransactionSummaryResponse;
import com.oneforall.padobackend.entity.TransactionReasonCode;
import com.oneforall.padobackend.service.AdminTransactionActionService;
import com.oneforall.padobackend.service.AdminTransactionActionService.Action;
import com.oneforall.padobackend.service.TransactionQueryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/admin/transactions")
public class AdminTransactionController {
    private final TransactionQueryService transactions;
    private final AdminTransactionActionService actions;

    public AdminTransactionController(TransactionQueryService transactions, AdminTransactionActionService actions) {
        this.transactions = transactions;
        this.actions = actions;
    }

    @GetMapping
    TransactionPageResponse<TransactionResponse> list(Authentication actor,
                                                      @Valid @ModelAttribute TransactionListQuery query) {
        return transactions.adminList(actor.getName(), query);
    }

    @GetMapping("/summary")
    TransactionSummaryResponse summary(Authentication actor,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return transactions.adminSummary(actor.getName(), from, to);
    }

    @GetMapping("/{id}")
    TransactionResponse detail(Authentication actor, @PathVariable @Positive long id) {
        return transactions.adminDetail(actor.getName(), id);
    }

    @GetMapping("/{id}/events")
    TransactionPageResponse<TransactionEventResponse> events(
            Authentication actor, @PathVariable @Positive long id,
            @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return transactions.adminEvents(actor.getName(), id, page, size);
    }

    @PostMapping("/{id}/confirm")
    TransactionResponse confirm(Authentication actor, @PathVariable @Positive long id,
                                @Valid @RequestBody ActionRequest request) {
        return actions.apply(actor.getName(), id, Action.CONFIRM, request.reason(), null);
    }

    @PostMapping("/{id}/complete")
    TransactionResponse complete(Authentication actor, @PathVariable @Positive long id,
                                 @Valid @RequestBody ActionRequest request) {
        return actions.apply(actor.getName(), id, Action.COMPLETE, request.reason(), null);
    }

    @PostMapping("/{id}/cancel")
    TransactionResponse cancel(Authentication actor, @PathVariable @Positive long id,
                               @Valid @RequestBody ActionRequest request) {
        return actions.apply(actor.getName(), id, Action.CANCEL, request.reason(), null);
    }

    @PostMapping("/{id}/reject")
    TransactionResponse reject(Authentication actor, @PathVariable @Positive long id,
                               @Valid @RequestBody RejectionRequest request) {
        return actions.apply(actor.getName(), id, Action.REJECT, request.reason(), request.reasonCode());
    }

    public record ActionRequest(@NotBlank @Size(max = 2000) String reason) {}

    public record RejectionRequest(@NotBlank @Size(max = 2000) String reason, TransactionReasonCode reasonCode) {}
}
