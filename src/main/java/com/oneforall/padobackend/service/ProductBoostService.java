package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.BoostHistoryPageResponse;
import com.oneforall.padobackend.dto.BoostLedgerItemResponse;
import com.oneforall.padobackend.dto.BoostProductResponse;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ForbiddenException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class ProductBoostService {
    private static final Pattern IDEMPOTENCY_KEY =
            Pattern.compile("^[A-Za-z0-9._:-]{8,100}$");
    private static final Sort HISTORY_SORT = Sort.by(
            Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final UserRepository users;
    private final ProductRepository products;
    private final BoostLedgerRepository ledger;
    private final AuditService auditService;
    private final TransactionNotificationService notifications;
    private final Clock clock;
    private final Duration boostDuration;

    public ProductBoostService(UserRepository users, ProductRepository products,
                               BoostLedgerRepository ledger, AuditService auditService,
                               TransactionNotificationService notifications,
                               Clock clock,
                               @Value("${app.boost.duration-hours:24}") long durationHours) {
        if (durationHours <= 0) {
            throw new IllegalArgumentException("Boost duration must be positive");
        }
        this.users = users;
        this.products = products;
        this.ledger = ledger;
        this.auditService = auditService;
        this.notifications = notifications;
        this.clock = clock;
        this.boostDuration = Duration.ofHours(durationHours);
    }

    @Transactional
    public BoostProductResponse boostProduct(Long productId, String actorEmail,
                                             String rawIdempotencyKey) {
        Objects.requireNonNull(productId, "Product id is required");
        String operationKey = normalizeIdempotencyKey(rawIdempotencyKey);
        User actor = users.findByEmailIgnoreCaseForUpdate(actorEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        BoostLedgerEntry existing = ledger
                .findByUserIdAndOperationKey(actor.getId(), operationKey)
                .orElse(null);
        if (existing != null) {
            validateProductReplay(existing, productId);
            return BoostProductResponse.from(existing, true);
        }

        Product product = products.findByIdForUpdate(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        if (!product.getOwner().getId().equals(actor.getId())) {
            throw new ForbiddenException("Only the product owner can Boost this listing");
        }
        if (!ListingLifecyclePolicy.isPubliclyVisible(
                product.getListingStatus(), product.getModerationStatus())
                || product.isModerationHidden()) {
            throw new ConflictException("Only a published and approved listing can be Boosted");
        }
        int balanceBefore = actor.getBoostBalance();
        if (balanceBefore < 1) throw new ConflictException("Insufficient Boost balance");

        Instant now = clock.instant();
        Instant effectiveFrom = product.getBoostedUntil() != null
                && product.getBoostedUntil().isAfter(now)
                ? product.getBoostedUntil() : now;
        Instant boostedUntil;
        try {
            boostedUntil = effectiveFrom.plus(boostDuration);
        } catch (DateTimeException | ArithmeticException exception) {
            throw new ConflictException("Boost deadline limit exceeded");
        }
        int balanceAfter = balanceBefore - 1;

        actor.setBoostBalance(balanceAfter);
        product.setBoostedUntil(boostedUntil);
        users.save(actor);
        products.save(product);
        BoostLedgerEntry entry = ledger.saveAndFlush(BoostLedgerEntry.productBoost(
                actor, product, balanceBefore, balanceAfter, operationKey,
                effectiveFrom, boostedUntil, now));

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("ledgerEntryId", entry.getId());
        metadata.put("beneficiaryUserId", actor.getId());
        metadata.put("productId", product.getId());
        metadata.put("delta", entry.getDelta());
        metadata.put("balanceBefore", balanceBefore);
        metadata.put("balanceAfter", balanceAfter);
        metadata.put("boostedUntil", boostedUntil.toString());
        auditService.recordSuccess(AuditEventType.PRODUCT_BOOSTED, actor,
                AuditTargetType.PRODUCT, product.getId(), metadata);
        notifications.enqueueBoostApplied(entry);
        return BoostProductResponse.from(entry, false);
    }

    @Transactional(readOnly = true)
    public BoostHistoryPageResponse history(String email, int page, int size) {
        User user = users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        Page<BoostLedgerItemResponse> result = ledger.findByUserId(
                user.getId(), PageRequest.of(page, size, HISTORY_SORT))
                .map(BoostLedgerItemResponse::from);
        return BoostHistoryPageResponse.from(user.getBoostBalance(), result);
    }

    @Transactional(readOnly = true)
    public BoostLedgerItemResponse historyEntry(String email, Long entryId) {
        User user = users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        return ledger.findByIdAndUserId(entryId, user.getId()).map(BoostLedgerItemResponse::from)
                .orElseThrow(() -> new ResourceNotFoundException("Boost entry not found"));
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

    private void validateProductReplay(BoostLedgerEntry entry, Long productId) {
        if (entry.getSourceType() != BoostSourceType.PRODUCT_BOOST
                || !Objects.equals(entry.getProductId(), productId)) {
            throw new ConflictException("Boost operation key was already used with different data");
        }
    }
}
