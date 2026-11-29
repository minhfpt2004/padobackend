package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditSource;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.config.OrderProductStateReconciler;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.ProductLifecycleMigrationService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class ProductLifecycleMigrationIntegrationTests {
    @Autowired
    ProductLifecycleMigrationService migrationService;

    @Autowired
    AppSchemaMigrationRepository migrations;

    @Autowired
    ProductRepository products;

    @Autowired
    OrderRepository orders;

    @Autowired
    UserRepository users;

    @Autowired
    AuditEventRepository auditEvents;

    @Autowired
    EntityManager entityManager;

    @Autowired
    OrderProductStateReconciler orderProductStateReconciler;

    @Test
    @Transactional
    void migratesLegacyFlagsAndOrdersOnceWithDeterministicPrecedence() {
        migrations.deleteById(ProductLifecycleMigrationService.MIGRATION_VERSION);
        migrations.flush();
        User owner = users.findByEmailIgnoreCase("admin@pado.test").orElseThrow();

        Product published = products.save(product(owner, "Migration published", false, false));
        Product legacySold = products.save(product(owner, "Migration legacy sold", true, false));
        Product reserved = products.save(product(owner, "Migration reserved", false, false));
        Product completed = products.save(product(owner, "Migration completed", false, false));
        Product rejected = products.save(product(owner, "Migration rejected", false, true));
        products.flush();

        orders.save(order(owner, reserved, OrderStatus.CONFIRMED));
        orders.save(order(owner, completed, OrderStatus.CONFIRMED));
        orders.save(order(owner, completed, OrderStatus.COMPLETED));
        orders.flush();

        ProductLifecycleMigrationService.MigrationResult result = migrationService.migrateIfNeeded();
        entityManager.flush();
        entityManager.clear();

        assertThat(result.applied()).isTrue();
        assertThat(migrations.existsById(ProductLifecycleMigrationService.MIGRATION_VERSION)).isTrue();
        assertThat(products.findById(published.getId()).orElseThrow().getListingStatus())
                .isEqualTo(ListingStatus.PUBLISHED);
        assertThat(products.findById(legacySold.getId()).orElseThrow().getListingStatus())
                .isEqualTo(ListingStatus.SOLD);
        assertThat(products.findById(reserved.getId()).orElseThrow().getListingStatus())
                .isEqualTo(ListingStatus.RESERVED);
        assertThat(products.findById(completed.getId()).orElseThrow().getListingStatus())
                .isEqualTo(ListingStatus.SOLD);
        assertThat(products.findById(rejected.getId()).orElseThrow().getModerationStatus())
                .isEqualTo(ProductModerationStatus.REJECTED);
        var migrationAudits = auditEvents.findAll().stream()
                .filter(event -> event.getEventType() == AuditEventType.PRODUCT_STATUS_MIGRATED)
                .toList();
        assertThat(migrationAudits).hasSize(1);
        var migrationAudit = migrationAudits.getFirst();
        assertThat(migrationAudit.getSource()).isEqualTo(AuditSource.SYSTEM);
        assertThat(migrationAudit.getActorUserId()).isNull();
        assertThat(migrationAudit.getSubjectUserId()).isNull();
        assertThat(migrationAudit.getTargetType()).isEqualTo(AuditTargetType.SYSTEM);
        assertThat(migrationAudit.getTargetId()).isEqualTo("product-lifecycle");
        assertThat(migrationAudit.getRequestId()).isNull();
        assertThat(migrationAudit.getMetadata())
                .containsEntry("migrationVersion", ProductLifecycleMigrationService.MIGRATION_VERSION)
                .containsEntry("productCount", result.productCount());
        assertThat(result.productCount()).isGreaterThanOrEqualTo(5);
        assertThat(migrationAudit.getMetadata().get("listingCounts")).isInstanceOf(java.util.Map.class);
        assertThat(migrationAudit.getMetadata().get("moderationCounts")).isInstanceOf(java.util.Map.class);

        Product changedAfterMigration = products.findById(published.getId()).orElseThrow();
        changedAfterMigration.setListingStatus(ListingStatus.PAUSED);
        products.saveAndFlush(changedAfterMigration);

        ProductLifecycleMigrationService.MigrationResult secondRun = migrationService.migrateIfNeeded();
        entityManager.clear();

        assertThat(secondRun.applied()).isFalse();
        assertThat(products.findById(published.getId()).orElseThrow().getListingStatus())
                .isEqualTo(ListingStatus.PAUSED);
        assertThat(auditEvents.findAll().stream()
                .filter(event -> event.getEventType() == AuditEventType.PRODUCT_STATUS_MIGRATED))
                .hasSize(1);
    }

    @Test
    @Transactional
    void pendingOrderDoesNotOverwriteListingState() throws Exception {
        User owner = users.findByEmailIgnoreCase("admin@pado.test").orElseThrow();
        Product soldProduct = product(owner, "Pending order keeps sold status", true, false);
        soldProduct.setListingStatus(ListingStatus.SOLD);
        soldProduct = products.saveAndFlush(soldProduct);
        orders.saveAndFlush(order(owner, soldProduct, OrderStatus.PENDING));

        orderProductStateReconciler.run(null);
        entityManager.flush();
        entityManager.clear();

        Product reloaded = products.findById(soldProduct.getId()).orElseThrow();
        assertThat(reloaded.getListingStatus()).isEqualTo(ListingStatus.SOLD);
        assertThat(reloaded.isSold()).isTrue();
    }

    private Product product(User owner, String title, boolean sold, boolean moderationHidden) {
        Product product = new Product();
        product.setOwner(owner);
        product.setTitle(title);
        product.setBrand("Pado");
        product.setCategory("Jacket");
        product.setSize("M");
        product.setColor("Blue");
        product.setCondition("Like new");
        product.setPrice(new BigDecimal("320000"));
        product.setShippingFee(new BigDecimal("15000"));
        product.setDescription("Legacy product for lifecycle migration test");
        product.setSellerLocation("District 1, HCMC");
        product.setSold(sold);
        product.setModerationHidden(moderationHidden);
        product.getImages().add("https://example.test/migration-product.jpg");
        product.getDeliveryOptions().add(DeliveryType.SHIP);
        return product;
    }

    private PurchaseOrder order(User owner, Product product, OrderStatus status) {
        PurchaseOrder order = new PurchaseOrder();
        order.setProductId(product.getId());
        order.setBuyerId(owner.getId());
        order.setSellerId(owner.getId());
        order.setBuyerEmail(owner.getEmail());
        order.setSellerEmail(owner.getEmail());
        order.setProductTitle(product.getTitle());
        order.setProductImageUrl(product.getImages().getFirst());
        order.setItemPrice(product.getPrice());
        order.setShippingFee(product.getShippingFee());
        order.setTotalAmount(product.getPrice().add(product.getShippingFee()));
        order.setDeliveryType(DeliveryType.SHIP);
        order.setStatus(status);
        order.setBuyerName("Migration Buyer");
        order.setBuyerPhone("0908123456");
        order.setDeliveryAddress("District 1, HCMC");
        return order;
    }
}
