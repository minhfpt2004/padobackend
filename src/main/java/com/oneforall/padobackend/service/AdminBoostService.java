package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.AdminBoostAdjustmentRequest;
import com.oneforall.padobackend.dto.AdminBoostAdjustmentResponse;
import com.oneforall.padobackend.dto.AdminBoostLedgerItemResponse;
import com.oneforall.padobackend.dto.AdminBoostLedgerPageResponse;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class AdminBoostService {
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9._:-]{8,100}$");
    private static final Sort HISTORY_SORT = Sort.by(
            Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final UserRepository users;
    private final BoostLedgerRepository ledger;
    private final AuditService auditService;
    private final Clock clock;

    public AdminBoostService(UserRepository users, BoostLedgerRepository ledger,
                             AuditService auditService, Clock clock) {
        this.users = users;
        this.ledger = ledger;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public AdminBoostAdjustmentResponse adjust(Long userId, String adminEmail,
                                               String rawIdempotencyKey,
                                               AdminBoostAdjustmentRequest request) {
        Objects.requireNonNull(userId, "User id is required");
        String operationKey = normalizeIdempotencyKey(rawIdempotencyKey);
        int delta = request.delta();
        if (delta == 0) throw new BadRequestException("Boost adjustment delta must not be zero");
        String reason = normalizeReason(request.reason());

        User beneficiary = users.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        BoostLedgerEntry existing = ledger.findByUserIdAndOperationKey(userId, operationKey)
                .orElse(null);
        if (existing != null) {
            validateReplay(existing, delta, reason);
            return AdminBoostAdjustmentResponse.from(existing, true);
        }

        User actor = users.findByEmailIgnoreCase(adminEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Administrator not found"));
        int balanceBefore = beneficiary.getBoostBalance();
        int balanceAfter;
        try {
            balanceAfter = Math.addExact(balanceBefore, delta);
        } catch (ArithmeticException exception) {
            throw new ConflictException("Boost balance limit exceeded");
        }
        if (balanceAfter < 0) {
            throw new ConflictException("Boost adjustment cannot make the balance negative");
        }

        beneficiary.setBoostBalance(balanceAfter);
        users.save(beneficiary);
        BoostLedgerEntry entry = ledger.saveAndFlush(BoostLedgerEntry.adminAdjustment(
                beneficiary, actor, delta, balanceBefore, balanceAfter,
                operationKey, reason, clock.instant()));

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("ledgerEntryId", entry.getId());
        metadata.put("beneficiaryUserId", beneficiary.getId());
        metadata.put("delta", delta);
        metadata.put("balanceBefore", balanceBefore);
        metadata.put("balanceAfter", balanceAfter);
        metadata.put("reason", reason);
        auditService.recordSuccess(AuditEventType.BOOST_ADMIN_ADJUSTED, actor,
                AuditTargetType.BOOST_LEDGER, entry.getId(), metadata);
        return AdminBoostAdjustmentResponse.from(entry, false);
    }

    @Transactional(readOnly = true)
    public AdminBoostLedgerPageResponse history(Long userId, int page, int size) {
        User user = users.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        Page<AdminBoostLedgerItemResponse> result = ledger.findByUserId(
                        userId, PageRequest.of(page, size, HISTORY_SORT))
                .map(AdminBoostLedgerItemResponse::from);
        return AdminBoostLedgerPageResponse.from(userId, user.getBoostBalance(), result);
    }

    private String normalizeIdempotencyKey(String value) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException("Idempotency-Key header is required");
        }
        String normalized = value.trim();
        if (!IDEMPOTENCY_KEY.matcher(normalized).matches()) {
            throw new BadRequestException("Idempotency-Key must contain 8 to 100 safe characters");
        }
        return normalized;
    }

    private String normalizeReason(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.length() < 3 || normalized.length() > 500) {
            throw new BadRequestException("Boost adjustment reason must contain 3 to 500 characters");
        }
        return normalized;
    }

    private void validateReplay(BoostLedgerEntry entry, int delta, String reason) {
        if (entry.getSourceType() != BoostSourceType.ADMIN_ADJUSTMENT
                || entry.getDelta() != delta
                || !Objects.equals(entry.getReason(), reason)) {
            throw new ConflictException("Boost operation key was already used with different data");
        }
    }
}
