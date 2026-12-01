package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.TransactionNotification.Kind;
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
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ProductModerationService {
    private static final List<OrderStatus> OPEN_ORDER_STATUSES =
            List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED);

    private final ProductRepository products;
    private final OrderRepository orders;
    private final OrderService orderService;
    private final AuditService auditService;
    private final Clock clock;
    private final TransactionNotificationService notifications;

    public ProductModerationService(ProductRepository products, OrderRepository orders,
                                    OrderService orderService, AuditService auditService, Clock clock,
                                    TransactionNotificationService notifications) {
        this.products = products;
        this.orders = orders;
        this.orderService = orderService;
        this.auditService = auditService;
        this.clock = clock;
        this.notifications = notifications;
    }

    @Transactional
    public void reject(Long productId, String reason, Long reportId, User admin) {
        Product product = products.findByIdForUpdate(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        boolean newlyRejected = product.getModerationStatus() != ProductModerationStatus.REJECTED;
        String moderationKey = productId + ":" + product.getVersion();
        List<PurchaseOrder> openOrders = orders.findByProductIdAndStatusInForUpdate(
                productId, OPEN_ORDER_STATUSES);
        Instant moderatedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<PurchaseOrder> confirmedOrders = openOrders.stream()
                .filter(order -> order.getStatus() == OrderStatus.CONFIRMED)
                .toList();

        for (PurchaseOrder order : openOrders) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("previousStatus", order.getStatus().name());
            details.put("reason", "PRODUCT_MODERATION_REJECTED");
            if (reportId != null) details.put("reportId", reportId);
            orderService.cancelForModeration(order, admin, moderatedAt, details);
        }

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
        if (newlyRejected) {
            notifications.enqueueActivity(product.getOwner().getId(),
                    Kind.PRODUCT_REJECTED,
                    moderationKey, productId, product.getTitle(), moderatedAt);
        }
    }

}
