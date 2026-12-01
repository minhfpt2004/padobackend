package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.TransactionNotificationResponse;
import com.oneforall.padobackend.service.TransactionNotificationService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/transaction-notifications")
public class TransactionNotificationController {
    private final TransactionNotificationService notifications;

    public TransactionNotificationController(TransactionNotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping
    TransactionNotificationResponse.Inbox inbox(Authentication actor,
            @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int size) {
        return notifications.inbox(actor.getName(), page, size);
    }

    @PutMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void markRead(Authentication actor, @PathVariable @Positive long id) {
        notifications.markRead(actor.getName(), id);
    }
}
