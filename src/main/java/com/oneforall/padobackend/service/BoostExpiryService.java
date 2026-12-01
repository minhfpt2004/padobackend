package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@Service
public class BoostExpiryService {
    private final ProductRepository products;
    private final BoostLedgerRepository boosts;
    private final AuditService auditService;
    private final TransactionNotificationService notifications;

    public BoostExpiryService(ProductRepository products, BoostLedgerRepository boosts, AuditService auditService,
                              TransactionNotificationService notifications) {
        this.products = products;
        this.boosts = boosts;
        this.auditService = auditService;
        this.notifications = notifications;
    }

    @Transactional
    public boolean expireOne(Long productId, Instant cutoff) {
        Objects.requireNonNull(productId, "Product id is required");
        Objects.requireNonNull(cutoff, "Boost expiry cutoff is required");

        Product product = products.findByIdForUpdate(productId).orElse(null);
        if (product == null) return false;

        Instant previousDeadline = product.getBoostedUntil();
        if (previousDeadline == null || previousDeadline.isAfter(cutoff)) return false;

        product.setBoostedUntil(null);
        products.save(product);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("beneficiaryUserId", product.getOwner().getId());
        metadata.put("productId", product.getId());
        metadata.put("boostedUntil", previousDeadline.toString());
        metadata.put("expiredAt", cutoff.toString());
        auditService.recordSystemSuccess(AuditEventType.BOOST_EXPIRED,
                AuditTargetType.PRODUCT, String.valueOf(product.getId()), metadata);
        boosts.findFirstByProductIdAndUserIdAndSourceTypeAndEffectiveUntilOrderByIdDesc(
                        productId, product.getOwner().getId(), BoostSourceType.PRODUCT_BOOST, previousDeadline)
                .ifPresent(entry -> notifications.enqueueBoostExpired(entry, cutoff));
        return true;
    }
}
