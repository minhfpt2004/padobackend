package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.AppSchemaMigration;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Service
public class ProductLifecycleMigrationService {
    public static final String MIGRATION_VERSION = "P0_03_PRODUCT_LIFECYCLE_V1";

    private final ProductRepository products;
    private final OrderRepository orders;
    private final AppSchemaMigrationRepository migrations;
    private final AuditService auditService;

    public ProductLifecycleMigrationService(ProductRepository products, OrderRepository orders,
                                            AppSchemaMigrationRepository migrations,
                                            AuditService auditService) {
        this.products = products;
        this.orders = orders;
        this.migrations = migrations;
        this.auditService = auditService;
    }

    @Transactional
    public MigrationResult migrateIfNeeded() {
        if (migrations.existsById(MIGRATION_VERSION)) {
            return MigrationResult.skipped();
        }

        Set<Long> completedProductIds = Set.copyOf(
                orders.findDistinctProductIdsByStatus(OrderStatus.COMPLETED));
        Set<Long> confirmedProductIds = Set.copyOf(
                orders.findDistinctProductIdsByStatus(OrderStatus.CONFIRMED));
        Instant migratedAt = Instant.now();
        Map<ListingStatus, Integer> listingCounts = new EnumMap<>(ListingStatus.class);
        Map<ProductModerationStatus, Integer> moderationCounts =
                new EnumMap<>(ProductModerationStatus.class);

        var allProducts = products.findAll();
        for (Product product : allProducts) {
            ListingStatus listingStatus = listingStatus(
                    product, completedProductIds, confirmedProductIds);
            ProductModerationStatus moderationStatus = product.isModerationHidden()
                    ? ProductModerationStatus.REJECTED
                    : ProductModerationStatus.APPROVED;
            product.setListingStatus(listingStatus);
            product.setModerationStatus(moderationStatus);
            product.setStatusChangedAt(product.getUpdatedAt() == null
                    ? migratedAt
                    : product.getUpdatedAt());
            listingCounts.merge(listingStatus, 1, Integer::sum);
            moderationCounts.merge(moderationStatus, 1, Integer::sum);
        }
        products.saveAll(allProducts);

        String summary = "products=" + allProducts.size()
                + ", listing=" + listingCounts
                + ", moderation=" + moderationCounts;
        migrations.save(new AppSchemaMigration(MIGRATION_VERSION, migratedAt, summary));

        if (!allProducts.isEmpty()) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("migrationVersion", MIGRATION_VERSION);
            metadata.put("productCount", allProducts.size());
            metadata.put("listingCounts", stringKeyMap(listingCounts));
            metadata.put("moderationCounts", stringKeyMap(moderationCounts));
            auditService.recordSystemSuccess(AuditEventType.PRODUCT_STATUS_MIGRATED,
                    AuditTargetType.SYSTEM, "product-lifecycle", metadata);
        }

        return new MigrationResult(true, allProducts.size(), Map.copyOf(listingCounts),
                Map.copyOf(moderationCounts));
    }

    private ListingStatus listingStatus(Product product, Set<Long> completedProductIds,
                                        Set<Long> confirmedProductIds) {
        if (completedProductIds.contains(product.getId())) return ListingStatus.SOLD;
        if (confirmedProductIds.contains(product.getId())) return ListingStatus.RESERVED;
        if (product.isSold()) return ListingStatus.SOLD;
        return ListingStatus.PUBLISHED;
    }

    private Map<String, Integer> stringKeyMap(Map<? extends Enum<?>, Integer> counts) {
        Map<String, Integer> values = new LinkedHashMap<>();
        counts.forEach((key, value) -> values.put(key.name(), value));
        return values;
    }

    public record MigrationResult(
            boolean applied,
            int productCount,
            Map<ListingStatus, Integer> listingCounts,
            Map<ProductModerationStatus, Integer> moderationCounts
    ) {
        static MigrationResult skipped() {
            return new MigrationResult(false, 0, Map.of(), Map.of());
        }
    }
}
