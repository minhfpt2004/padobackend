package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.ProductResponse;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.ListingTransition;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ForbiddenException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ProductListingLifecycleService {
    private static final List<OrderStatus> ACTIVE_ORDER_STATUSES =
            List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED);

    private final ProductRepository products;
    private final UserRepository users;
    private final OrderRepository orders;
    private final ProductResponseAssembler responseAssembler;
    private final AuditService auditService;

    public ProductListingLifecycleService(ProductRepository products, UserRepository users,
                                          OrderRepository orders,
                                          ProductResponseAssembler responseAssembler,
                                          AuditService auditService) {
        this.products = products;
        this.users = users;
        this.orders = orders;
        this.responseAssembler = responseAssembler;
        this.auditService = auditService;
    }

    @Transactional
    public ProductResponse publish(Long productId, String actorEmail) {
        return transition(productId, actorEmail, ListingTransition.PUBLISH);
    }

    @Transactional
    public ProductResponse pause(Long productId, String actorEmail) {
        return transition(productId, actorEmail, ListingTransition.PAUSE);
    }

    @Transactional
    public ProductResponse republish(Long productId, String actorEmail) {
        return transition(productId, actorEmail, ListingTransition.REPUBLISH);
    }

    @Transactional
    public ProductResponse archive(Long productId, String actorEmail) {
        return transition(productId, actorEmail, ListingTransition.ARCHIVE);
    }

    @Transactional
    public void reserveForOrder(Long productId, Long orderId, User actor, Instant changedAt) {
        transitionForOrder(productId, orderId, actor, changedAt, ListingTransition.RESERVE);
    }

    @Transactional
    public void completeSaleForOrder(Long productId, Long orderId, User actor, Instant changedAt) {
        transitionForOrder(productId, orderId, actor, changedAt, ListingTransition.COMPLETE_SALE);
    }

    @Transactional
    public void releaseReservationForOrder(Long productId, Long orderId, User actor,
                                           Instant changedAt) {
        transitionForOrder(productId, orderId, actor, changedAt,
                ListingTransition.RELEASE_RESERVATION);
    }

    private ProductResponse transition(Long productId, String actorEmail,
                                       ListingTransition transition) {
        if (transition.authority() != ListingTransition.Authority.OWNER) {
            throw new IllegalArgumentException("Only owner transitions are supported by this service");
        }

        User actor = users.findByEmailIgnoreCase(actorEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        Product product = products.findByIdForUpdate(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        if (!product.getOwner().getId().equals(actor.getId())) {
            throw new ForbiddenException("Only the product owner can change listing status");
        }
        if (blocksWhenOrdersAreActive(transition)
                && orders.existsByProductIdAndStatusIn(productId, ACTIVE_ORDER_STATUSES)) {
            throw new ConflictException("Product with an active order cannot apply transition "
                    + transition.name());
        }

        Product saved = applyTransition(product, actor, transition, Instant.now(), null);
        return responseAssembler.toResponse(saved, actorEmail);
    }

    private void transitionForOrder(Long productId, Long orderId, User actor, Instant changedAt,
                                    ListingTransition transition) {
        if (transition.authority() != ListingTransition.Authority.ORDER) {
            throw new IllegalArgumentException("Only order transitions are supported by this method");
        }
        Product product = products.findByIdForUpdate(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        if (transition == ListingTransition.RESERVE
                && !ListingLifecyclePolicy.isPurchasable(
                product.getListingStatus(), product.getModerationStatus())) {
            throw new ConflictException("Moderated or unavailable product cannot be reserved");
        }
        applyTransition(product, actor, transition, changedAt, orderId);
    }

    private Product applyTransition(Product product, User actor, ListingTransition transition,
                                    Instant changedAt, Long orderId) {
        ListingStatus previousStatus = product.getListingStatus();
        ListingStatus nextStatus;
        try {
            nextStatus = ListingLifecyclePolicy.transition(previousStatus, transition);
        } catch (IllegalArgumentException exception) {
            throw new ConflictException("Cannot apply listing transition " + transition
                    + " from status " + previousStatus);
        }

        product.setListingStatus(nextStatus);
        product.setSold(nextStatus == ListingStatus.RESERVED || nextStatus == ListingStatus.SOLD);
        product.setStatusChangedAt(changedAt == null ? Instant.now() : changedAt);
        Product saved = products.save(product);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("ownerUserId", product.getOwner().getId());
        metadata.put("previousStatus", previousStatus.name());
        metadata.put("newStatus", nextStatus.name());
        metadata.put("moderationStatus", product.getModerationStatus().name());
        metadata.put("transition", transition.name());
        if (orderId != null) metadata.put("orderId", orderId);
        if (actor == null) {
            auditService.recordSystemSuccess(auditEvent(transition), AuditTargetType.PRODUCT, saved.getId(), metadata);
        } else {
            auditService.recordSuccess(auditEvent(transition), actor, AuditTargetType.PRODUCT, saved.getId(), metadata);
        }
        return saved;
    }

    private boolean blocksWhenOrdersAreActive(ListingTransition transition) {
        return transition == ListingTransition.PAUSE || transition == ListingTransition.ARCHIVE;
    }

    private AuditEventType auditEvent(ListingTransition transition) {
        return switch (transition) {
            case PUBLISH -> AuditEventType.PRODUCT_PUBLISHED;
            case PAUSE -> AuditEventType.PRODUCT_PAUSED;
            case REPUBLISH -> AuditEventType.PRODUCT_REPUBLISHED;
            case ARCHIVE -> AuditEventType.PRODUCT_ARCHIVED;
            case RESERVE -> AuditEventType.PRODUCT_RESERVED;
            case COMPLETE_SALE -> AuditEventType.PRODUCT_SOLD;
            case RELEASE_RESERVATION -> AuditEventType.PRODUCT_RESERVATION_RELEASED;
        };
    }
}
