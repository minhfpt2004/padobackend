package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.AdminUpdateProductRequest;
import com.oneforall.padobackend.dto.ProductResponse;
import com.oneforall.padobackend.entity.TransactionNotification.Kind;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AdminProductService {
    private static final List<OrderStatus> ACTIVE_ORDER_STATUSES =
            List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED);

    private final ProductRepository products;
    private final UserRepository users;
    private final OrderRepository orders;
    private final ProductResponseAssembler responses;
    private final ProductModerationService moderationService;
    private final AuditService auditService;
    private final Clock clock;
    private final TransactionNotificationService notifications;

    public AdminProductService(ProductRepository products, UserRepository users,
                               OrderRepository orders, ProductResponseAssembler responses,
                               ProductModerationService moderationService,
                               AuditService auditService, Clock clock, TransactionNotificationService notifications) {
        this.products = products;
        this.users = users;
        this.orders = orders;
        this.responses = responses;
        this.moderationService = moderationService;
        this.auditService = auditService;
        this.clock = clock;
        this.notifications = notifications;
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> list(String adminEmail) {
        return responses.toResponses(
                products.findAll(Sort.by(Sort.Direction.DESC, "createdAt")), adminEmail);
    }

    @Transactional
    public ProductResponse update(Long id, AdminUpdateProductRequest request, String adminEmail) {
        User actor = users.findByEmailIgnoreCase(adminEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Admin not found"));
        Product initial = products.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        ListingStatus previousListing = initial.getListingStatus();
        ProductModerationStatus previousModeration = initial.getModerationStatus();
        String moderationKey = id + ":" + initial.getVersion();

        if (request.moderationStatus() == ProductModerationStatus.REJECTED
                && (request.moderationReason() == null || request.moderationReason().isBlank())) {
            throw new BadRequestException("Moderation reason is required when rejecting a product");
        }

        if (request.moderationStatus() == ProductModerationStatus.REJECTED
                && previousModeration != ProductModerationStatus.REJECTED) {
            moderationService.reject(id, request.moderationReason(), null, actor);
        }

        Product product = products.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        ListingStatus targetListing = previousListing == ListingStatus.RESERVED
                && request.moderationStatus() == ProductModerationStatus.REJECTED
                ? product.getListingStatus()
                : request.listingStatus();
        validateListingChange(product, targetListing, request.moderationStatus());

        product.setListingStatus(targetListing);
        product.setSold(targetListing == ListingStatus.RESERVED || targetListing == ListingStatus.SOLD);
        product.setModerationStatus(request.moderationStatus());
        product.setModerationHidden(request.moderationStatus() == ProductModerationStatus.REJECTED);
        product.setModerationReason(request.moderationStatus() == ProductModerationStatus.REJECTED
                ? request.moderationReason().trim() : null);
        product.setStatusChangedAt(clock.instant());
        Product saved = products.save(product);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("ownerUserId", product.getOwner().getId());
        metadata.put("previousListingStatus", previousListing.name());
        metadata.put("listingStatus", saved.getListingStatus().name());
        metadata.put("previousModerationStatus", previousModeration.name());
        metadata.put("moderationStatus", saved.getModerationStatus().name());
        if (saved.getModerationReason() != null) {
            metadata.put("moderationReason", saved.getModerationReason());
        }
        auditService.recordSuccess(AuditEventType.PRODUCT_ADMIN_UPDATED, actor,
                AuditTargetType.PRODUCT, saved.getId(), metadata);
        if (previousModeration != saved.getModerationStatus()
                && saved.getModerationStatus() == ProductModerationStatus.APPROVED) {
            notifications.enqueueActivity(saved.getOwner().getId(),
                    Kind.PRODUCT_APPROVED,
                    moderationKey, id, saved.getTitle(), saved.getStatusChangedAt());
        }
        return responses.toResponse(saved, adminEmail);
    }

    private void validateListingChange(Product product, ListingStatus target,
                                       ProductModerationStatus targetModeration) {
        ListingStatus current = product.getListingStatus();
        if (current == target) return;
        if (current == ListingStatus.RESERVED || current == ListingStatus.SOLD
                || target == ListingStatus.RESERVED || target == ListingStatus.SOLD) {
            throw new ConflictException("RESERVED and SOLD statuses are controlled by order workflow");
        }
        if (targetModeration == ProductModerationStatus.APPROVED
                && orders.existsByProductIdAndStatusIn(product.getId(), ACTIVE_ORDER_STATUSES)) {
            throw new ConflictException("Product with an active order cannot change listing status");
        }
    }
}
