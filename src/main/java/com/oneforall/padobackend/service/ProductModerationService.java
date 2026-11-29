package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ProductModerationService {
    private static final List<OrderStatus> OPEN_ORDER_STATUSES =
            List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED);

    private final ProductRepository products;
    private final OrderRepository orders;
    private final ProductListingLifecycleService lifecycleService;
    private final AuditService auditService;

    public ProductModerationService(ProductRepository products, OrderRepository orders,
                                    ProductListingLifecycleService lifecycleService,
                                    AuditService auditService) {
        this.products = products;
        this.orders = orders;
        this.lifecycleService = lifecycleService;
        this.auditService = auditService;
    }

    @Transactional
    public void reject(Long productId, String reason, Long reportId, User admin) {
        Product product = products.findByIdForUpdate(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        List<PurchaseOrder> openOrders = orders.findByProductIdAndStatusInForUpdate(
                productId, OPEN_ORDER_STATUSES);
        Instant moderatedAt = Instant.now();
        List<PurchaseOrder> confirmedOrders = openOrders.stream()
                .filter(order -> order.getStatus() == OrderStatus.CONFIRMED)
                .toList();

        if (!confirmedOrders.isEmpty()) {
            lifecycleService.releaseReservationForOrder(
                    productId, confirmedOrders.getFirst().getId(), admin, moderatedAt);
        }

        for (PurchaseOrder order : openOrders) {
            OrderStatus previousStatus = order.getStatus();
            order.setStatus(OrderStatus.CANCELLED);
            order.setCancelledAt(moderatedAt);
            auditCancelledOrder(order, previousStatus, reportId, admin);
        }
        orders.saveAll(openOrders);

        product.setModerationHidden(true);
        product.setModerationStatus(ProductModerationStatus.REJECTED);
        product.setStatusChangedAt(moderatedAt);
        product.setModerationReason(reason.trim());
        products.save(product);

        long pendingCount = openOrders.size() - confirmedOrders.size();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("reportId", reportId);
        metadata.put("ownerUserId", product.getOwner().getId());
        metadata.put("cancelledPendingOrderCount", pendingCount);
        metadata.put("cancelledConfirmedOrderCount", confirmedOrders.size());
        auditService.recordSuccess(AuditEventType.PRODUCT_MODERATION_HIDDEN, admin,
                AuditTargetType.PRODUCT, product.getId(), metadata);
    }

    private void auditCancelledOrder(PurchaseOrder order, OrderStatus previousStatus,
                                     Long reportId, User admin) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("productId", order.getProductId());
        metadata.put("buyerUserId", order.getBuyerId());
        metadata.put("sellerUserId", order.getSellerId());
        metadata.put("previousStatus", previousStatus.name());
        metadata.put("status", OrderStatus.CANCELLED.name());
        metadata.put("totalAmount", order.getTotalAmount());
        metadata.put("deliveryType", order.getDeliveryType().name());
        metadata.put("reason", "PRODUCT_MODERATION_REJECTED");
        metadata.put("reportId", reportId);
        auditService.recordSuccess(AuditEventType.ORDER_CANCELLED, admin,
                AuditTargetType.ORDER, order.getId(), metadata);
    }
}
