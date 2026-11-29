package com.oneforall.padobackend.config;

import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.service.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.Map;
import java.time.Instant;

@Component
public class OrderProductStateReconciler implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(OrderProductStateReconciler.class);

    private final OrderRepository orders;
    private final ProductRepository products;
    private final AuditService auditService;

    public OrderProductStateReconciler(OrderRepository orders, ProductRepository products,
                                       AuditService auditService) {
        this.orders = orders;
        this.products = products;
        this.auditService = auditService;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Map<Long, ProductOrderState> states = new HashMap<>();
        for (PurchaseOrder order : orders.findAll()) {
            if (order.getStatus() == OrderStatus.CONFIRMED
                    || order.getStatus() == OrderStatus.COMPLETED) {
                states.computeIfAbsent(order.getProductId(), ignored -> new ProductOrderState())
                        .accept(order.getStatus());
            }
        }

        int updated = 0;
        for (Map.Entry<Long, ProductOrderState> entry : states.entrySet()) {
            ListingStatus desiredStatus = entry.getValue().listingStatus();
            boolean shouldBeSold = desiredStatus == ListingStatus.RESERVED
                    || desiredStatus == ListingStatus.SOLD;
            var product = products.findById(entry.getKey()).orElse(null);
            if (product != null && (product.isSold() != shouldBeSold
                    || product.getListingStatus() != desiredStatus)) {
                product.setSold(shouldBeSold);
                product.setListingStatus(desiredStatus);
                product.setStatusChangedAt(Instant.now());
                updated++;
            }
        }
        if (updated > 0) {
            log.info("Reconciled sold state for {} products from existing orders", updated);
            auditService.recordSystemSuccess(AuditEventType.PRODUCT_STATE_RECONCILED,
                    AuditTargetType.SYSTEM, "order-product-state",
                    Map.of("updatedProductCount", updated));
        }
    }

    private static final class ProductOrderState {
        private boolean confirmed;
        private boolean completed;

        private void accept(OrderStatus status) {
            confirmed = confirmed || status == OrderStatus.CONFIRMED;
            completed = completed || status == OrderStatus.COMPLETED;
        }

        private ListingStatus listingStatus() {
            if (completed) return ListingStatus.SOLD;
            if (confirmed) return ListingStatus.RESERVED;
            return ListingStatus.PUBLISHED;
        }
    }
}
