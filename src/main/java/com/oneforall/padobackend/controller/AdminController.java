package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.AdminBoostAdjustmentRequest;
import com.oneforall.padobackend.dto.AdminBoostAdjustmentResponse;
import com.oneforall.padobackend.dto.AdminBoostLedgerPageResponse;
import com.oneforall.padobackend.dto.AdminCreateUserRequest;
import com.oneforall.padobackend.dto.AdminUpdateUserRequest;
import com.oneforall.padobackend.dto.UserResponse;
import com.oneforall.padobackend.service.AdminBoostService;
import com.oneforall.padobackend.service.AdminService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/users")
public class AdminController {
    private final AdminService adminService;
    private final AdminBoostService adminBoostService;

    public AdminController(AdminService adminService, AdminBoostService adminBoostService) {
        this.adminService = adminService;
        this.adminBoostService = adminBoostService;
    }

    @GetMapping
    List<UserResponse> listUsers() {
        return adminService.listUsers();
    }

    @PostMapping
    UserResponse createUser(@Valid @RequestBody AdminCreateUserRequest request,
                            Authentication authentication) {
        return adminService.createUser(request, authentication.getName());
    }

    @PatchMapping("/{id}")
    UserResponse updateUser(@PathVariable Long id,
                            @Valid @RequestBody AdminUpdateUserRequest request,
                            Authentication authentication) {
        return adminService.updateUser(id, request, authentication.getName());
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> deleteUser(@PathVariable Long id, Authentication authentication) {
        adminService.deleteUser(id, authentication.getName());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{userId}/boost-adjustments")
    AdminBoostAdjustmentResponse adjustBoost(
            @PathVariable @Positive Long userId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody AdminBoostAdjustmentRequest request,
            Authentication authentication) {
        return adminBoostService.adjust(userId, authentication.getName(), idempotencyKey, request);
    }

    @GetMapping("/{userId}/boost-ledger")
    AdminBoostLedgerPageResponse boostLedger(
            @PathVariable @Positive Long userId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return adminBoostService.history(userId, page, size);
    }
}
