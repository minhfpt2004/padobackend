package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.CreateOrderRequest;
import com.oneforall.padobackend.dto.OrderResponse;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.TransactionActorRole;
import com.oneforall.padobackend.entity.TransactionEventType;
import com.oneforall.padobackend.entity.TransactionReasonCode;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ForbiddenException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.exception.TransactionExpiredException;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class OrderService {
    private static final List<OrderStatus> BUYER_ACTIVE_ORDER_STATUSES =
            List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED);

    private final OrderRepository orders;
    private final ProductRepository products;
    private final UserRepository users;
    private final AuditService auditService;
    private final ProductListingLifecycleService lifecycleService;
    private final OrderResponseAssembler responseAssembler;
    private final FinancialTransactionService ledger;

    public OrderService(OrderRepository orders, ProductRepository products, UserRepository users,
                        AuditService auditService,
                        ProductListingLifecycleService lifecycleService,
                        OrderResponseAssembler responseAssembler, FinancialTransactionService ledger) {
        this.orders = orders;
        this.products = products;
        this.users = users;
        this.auditService = auditService;
        this.lifecycleService = lifecycleService;
        this.responseAssembler = responseAssembler;
        this.ledger = ledger;
    }

    @Transactional
    public OrderResponse create(CreateOrderRequest request, String buyerEmail, String idempotencyKey) {
        User buyer = requireUser(buyerEmail);
        String deliveryAddress = clean(request.deliveryAddress());
        String meetupLocation = clean(request.meetupLocation());
        String note = clean(request.note());
        var key = FinancialTransactionService.CreationKey.from(TransactionReferenceType.ORDER,
                buyer.getId(), idempotencyKey, request.productId(), request.deliveryType(),
                request.buyerName().trim(), request.buyerPhone().trim(), deliveryAddress,
                meetupLocation, note, request.buyerLatitude(), request.buyerLongitude());
        // The fast path can replay an old order even if its listing is no longer available.
        var replay = ledger.replay(key);
        if (replay.isPresent()) return responseAssembler.toResponse(requireOrder(replay.get()), buyer.getId());
        Product product = lockProduct(request.productId());
        if (key.scope() != null) {
            users.findByIdForUpdate(buyer.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("User not found"));
            replay = ledger.replay(key);
            if (replay.isPresent()) return responseAssembler.toResponse(requireOrder(replay.get()), buyer.getId());
        }

        if (product.getOwner().getId().equals(buyer.getId())) {
            throw new ConflictException("You cannot buy your own product");
        }
        if (product.isSold()) {
            throw new ConflictException("Product is no longer available");
        }
        if (product.isModerationHidden()
                || !ListingLifecyclePolicy.isPurchasable(
                product.getListingStatus(), product.getModerationStatus())) {
            throw new ConflictException("Product is not available for purchase");
        }
        if (orders.existsByProductIdAndBuyerIdAndStatusIn(
                product.getId(), buyer.getId(), BUYER_ACTIVE_ORDER_STATUSES)) {
            throw new ConflictException("You already have an active order for this product");
        }
        if (!product.getDeliveryOptions().contains(request.deliveryType())) {
            throw new BadRequestException("Selected delivery method is not available for this product");
        }

        if (request.deliveryType() == DeliveryType.SHIP && deliveryAddress == null) {
            throw new BadRequestException("Delivery address is required for shipping");
        }
        if (request.deliveryType() == DeliveryType.MEETUP && meetupLocation == null) {
            throw new BadRequestException("Meetup location is required for direct meetup");
        }
        validateBuyerCoordinates(request.buyerLatitude(), request.buyerLongitude());

        BigDecimal shippingFee = request.deliveryType() == DeliveryType.SHIP
                ? product.getShippingFee()
                : BigDecimal.ZERO;

        PurchaseOrder order = new PurchaseOrder();
        order.setProductId(product.getId());
        order.setBuyerId(buyer.getId());
        order.setSellerId(product.getOwner().getId());
        order.setBuyerEmail(buyer.getEmail());
        order.setSellerEmail(product.getOwner().getEmail());
        order.setProductTitle(product.getTitle());
        order.setProductImageUrl(product.getImages().isEmpty() ? null : product.getImages().getFirst());
        order.setItemPrice(product.getPrice());
        order.setShippingFee(shippingFee);
        order.setTotalAmount(product.getPrice().add(shippingFee));
        order.setDeliveryType(request.deliveryType());
        order.setStatus(OrderStatus.PENDING);
        order.setBuyerName(request.buyerName().trim());
        order.setBuyerPhone(request.buyerPhone().trim());
        order.setDeliveryAddress(deliveryAddress);
        order.setMeetupLocation(meetupLocation);
        order.setNote(note);
        order.setBuyerLatitude(request.buyerLatitude());
        order.setBuyerLongitude(request.buyerLongitude());
        if (request.buyerLatitude() != null
                && product.getLatitude() != null
                && product.getLongitude() != null) {
            order.setDistanceKm(distanceKm(
                    product.getLatitude(), product.getLongitude(),
                    request.buyerLatitude(), request.buyerLongitude()));
        }

        PurchaseOrder saved = orders.save(order);
        ledger.createOrder(saved, buyer, key, ledger.now());
        auditOrder(AuditEventType.ORDER_CREATED, buyer, saved, Map.of());
        return responseAssembler.toResponse(saved, buyer.getId());
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> findPurchases(String email) {
        User buyer = requireUser(email);
        return responseAssembler.toResponses(
                orders.findByBuyerIdOrderByCreatedAtDesc(buyer.getId()), buyer.getId());
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> findSales(String email) {
        User seller = requireUser(email);
        return responseAssembler.toResponses(
                orders.findBySellerIdOrderByCreatedAtDesc(seller.getId()), seller.getId());
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> findPendingSales(String email) {
        User seller = requireUser(email);
        return responseAssembler.toResponses(
                orders.findBySellerIdAndStatusOrderByCreatedAtDesc(
                        seller.getId(), OrderStatus.PENDING), seller.getId());
    }

    @Transactional(readOnly = true)
    public OrderResponse findById(Long id, String email) {
        User actor = requireUser(email);
        PurchaseOrder order = requireOrder(id);
        verifyParticipantOrAdmin(order, actor);
        return responseAssembler.toResponse(order, actor.getId());
    }

    @Transactional(noRollbackFor = TransactionExpiredException.class)
    public OrderResponse updateStatus(Long id, OrderStatus target, String email, String reason) {
        User actor = requireUser(email);
        PurchaseOrder order = lockOrder(id);
        verifyParticipantOrAdmin(order, actor);
        TransactionActorRole role = orderRole(order, actor);
        if (target == OrderStatus.CONFIRMED && role == TransactionActorRole.BUYER) {
            throw new ForbiddenException("Only the seller can confirm this order");
        }
        if (target == OrderStatus.COMPLETED && role == TransactionActorRole.SELLER) {
            throw new ForbiddenException("Only the buyer can confirm that the order was received");
        }
        if (target == OrderStatus.PENDING) {
            throw new ConflictException("Order cannot return to pending status");
        }
        reason = clean(reason);
        if (role == TransactionActorRole.ADMIN && reason == null) {
            throw new BadRequestException("An admin order action requires a reason");
        }
        FinancialTransaction transaction = ledger.lockOrder(order);
        Instant now = ledger.now();
        if (expireLocked(order, transaction, now)) throw new TransactionExpiredException();
        switch (target) {
            case CONFIRMED -> {
                if (transaction.getStatus() == TransactionStatus.PROCESSING) {
                    ledger.verifyReplayReason(transaction, TransactionEventType.ORDER_ACCEPTED, reason);
                } else {
                    confirm(order, transaction, actor, role, reason, now);
                }
            }
            case COMPLETED -> {
                if (transaction.getStatus() == TransactionStatus.SUCCEEDED) {
                    ledger.verifyReplayReason(transaction, TransactionEventType.ORDER_COMPLETED, reason);
                } else {
                    ledger.completeOrder(transaction, actor, role, reason, now);
                    lifecycleService.completeSaleForOrder(order.getProductId(), order.getId(), actor, now);
                    order.setStatus(OrderStatus.COMPLETED);
                    order.setCompletedAt(now);
                    auditOrder(AuditEventType.ORDER_COMPLETED, actor, order,
                            FinancialTransactionService.reasonMetadata(reason));
                }
            }
            case CANCELLED -> {
                TransactionReasonCode code = switch (role) {
                    case ADMIN -> TransactionReasonCode.ADMIN_CANCELLED;
                    case SELLER -> TransactionReasonCode.SELLER_CANCELLED;
                    default -> TransactionReasonCode.USER_CANCELLED;
                };
                boolean replay = transaction.getStatus() == TransactionStatus.CANCELLED
                        && transaction.getReasonCode() == code && Objects.equals(reason, transaction.getReason());
                if (!replay) cancelLocked(order, transaction, actor, role, code, reason, now, Map.of());
            }
            default -> throw new IllegalStateException("Unsupported order action");
        }
        return responseAssembler.toResponse(order, actor.getId());
    }

    private void confirm(PurchaseOrder order, FinancialTransaction transaction, User actor,
                         TransactionActorRole role, String reason, Instant now) {
        ledger.acceptOrder(transaction, actor, role, reason, now);
        lifecycleService.reserveForOrder(order.getProductId(), order.getId(), actor, now);
        order.setStatus(OrderStatus.CONFIRMED);

        int cancelled = 0;
        for (PurchaseOrder candidate : orders.findByProductIdAndStatusInForUpdate(
                order.getProductId(), List.of(OrderStatus.PENDING))) {
            if (candidate.getId().equals(order.getId())) continue;
            FinancialTransaction candidateTransaction = ledger.lockOrder(candidate);
            if (!expireLocked(candidate, candidateTransaction, now)) {
                cancelLocked(candidate, candidateTransaction, actor, role,
                        TransactionReasonCode.ANOTHER_ORDER_CONFIRMED, null, now,
                        Map.of("confirmedOrderId", order.getId()));
                cancelled++;
            }
        }
        var metadata = new java.util.LinkedHashMap<>(FinancialTransactionService.reasonMetadata(reason));
        metadata.put("autoCancelledOrderCount", cancelled);
        auditOrder(AuditEventType.ORDER_CONFIRMED, actor, order, metadata);
    }

    // Moderation owns the product lock and locks the affected orders in ascending ID order.
    @Transactional
    public void cancelForModeration(PurchaseOrder order, User admin, Instant now, Map<String, Object> metadata) {
        FinancialTransaction transaction = ledger.lockOrder(order);
        if (!expireLocked(order, transaction, now)) {
            cancelLocked(order, transaction, admin, TransactionActorRole.ADMIN,
                    TransactionReasonCode.PRODUCT_UNAVAILABLE, null, now, metadata);
        }
    }

    @Transactional
    public boolean expire(Long id) {
        return expireBefore(id, ledger.now());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean expire(Long id, Instant cutoff) {
        return expireBefore(id, cutoff);
    }

    private boolean expireBefore(Long id, Instant cutoff) {
        PurchaseOrder order = lockOrder(id);
        FinancialTransaction transaction = ledger.lockOrder(order);
        return ledger.due(transaction, cutoff) && expireLocked(order, transaction, ledger.now());
    }

    private boolean expireLocked(PurchaseOrder order, FinancialTransaction transaction, Instant now) {
        if (!ledger.due(transaction, now)) return false;
        boolean reserved = transaction.getStatus() == TransactionStatus.PROCESSING;
        ledger.timeout(transaction, now);
        finishCancellation(order, reserved, null, now, Map.of("reason", "TIMEOUT"));
        return true;
    }

    private void cancelLocked(PurchaseOrder order, FinancialTransaction transaction, User actor,
                              TransactionActorRole role, TransactionReasonCode code, String reason,
                              Instant now, Map<String, Object> metadata) {
        boolean reserved = transaction.getStatus() == TransactionStatus.PROCESSING;
        ledger.cancel(transaction, actor, role, code, reason, now, metadata);
        var details = new java.util.LinkedHashMap<>(metadata);
        details.putIfAbsent("reason", code.name());
        finishCancellation(order, reserved, actor, now, details);
    }

    private void finishCancellation(PurchaseOrder order, boolean reserved, User actor, Instant now,
                                    Map<String, Object> metadata) {
        if (reserved) {
            lifecycleService.releaseReservationForOrder(order.getProductId(), order.getId(), actor, now);
        }
        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelledAt(now);
        auditOrder(AuditEventType.ORDER_CANCELLED, actor, order, metadata);
    }

    private PurchaseOrder lockOrder(Long id) {
        Long productId = orders.findProductId(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        lockProduct(productId);
        return orders.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
    }

    private Product lockProduct(Long id) {
        return products.findByIdForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("Product not found"));
    }

    private TransactionActorRole orderRole(PurchaseOrder order, User actor) {
        if (isAdmin(actor)) return TransactionActorRole.ADMIN;
        return order.getSellerId().equals(actor.getId()) ? TransactionActorRole.SELLER : TransactionActorRole.BUYER;
    }

    private PurchaseOrder requireOrder(Long id) {
        return orders.findById(id).orElseThrow(() -> new ResourceNotFoundException("Order not found"));
    }

    private User requireUser(String email) {
        return users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private void verifyParticipantOrAdmin(PurchaseOrder order, User actor) {
        if (!isAdmin(actor)
                && !order.getBuyerId().equals(actor.getId())
                && !order.getSellerId().equals(actor.getId())) {
            throw new ForbiddenException("You do not have access to this order");
        }
    }

    private boolean isAdmin(User user) {
        return user.getRole() == Role.ADMIN;
    }

    private void auditOrder(AuditEventType type, User actor, PurchaseOrder order,
                            Map<String, Object> additionalMetadata) {
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        metadata.put("productId", order.getProductId());
        metadata.put("buyerUserId", order.getBuyerId());
        metadata.put("sellerUserId", order.getSellerId());
        metadata.put("status", order.getStatus().name());
        metadata.put("totalAmount", order.getTotalAmount());
        metadata.put("deliveryType", order.getDeliveryType().name());
        metadata.putAll(additionalMetadata);
        if (actor == null) {
            auditService.recordSystemSuccess(type, AuditTargetType.ORDER, order.getId(), metadata);
        } else {
            auditService.recordSuccess(type, actor, AuditTargetType.ORDER, order.getId(), metadata);
        }
    }

    private String clean(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private void validateBuyerCoordinates(Double latitude, Double longitude) {
        if ((latitude == null) != (longitude == null)) {
            throw new BadRequestException("Buyer location requires both latitude and longitude or neither");
        }
        if (latitude != null && (!Double.isFinite(latitude) || !Double.isFinite(longitude))) {
            throw new BadRequestException("Invalid buyer location coordinates");
        }
    }

    private double distanceKm(double latitudeA, double longitudeA, double latitudeB, double longitudeB) {
        double latitudeDelta = Math.toRadians(latitudeB - latitudeA);
        double longitudeDelta = Math.toRadians(longitudeB - longitudeA);
        double value = Math.sin(latitudeDelta / 2) * Math.sin(latitudeDelta / 2)
                + Math.cos(Math.toRadians(latitudeA)) * Math.cos(Math.toRadians(latitudeB))
                * Math.sin(longitudeDelta / 2) * Math.sin(longitudeDelta / 2);
        double distance = 6371 * 2 * Math.asin(Math.sqrt(Math.min(1, Math.max(0, value))));
        return Math.round(distance * 100.0) / 100.0;
    }
}
