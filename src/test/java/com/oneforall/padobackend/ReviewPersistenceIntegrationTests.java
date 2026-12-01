package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.Review;
import com.oneforall.padobackend.entity.ReviewCriterion;
import com.oneforall.padobackend.entity.ReviewModerationStatus;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.SellerReviewResponse;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.ReviewRepository;
import com.oneforall.padobackend.repository.SellerReviewResponseRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.AdminService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

@SpringBootTest
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class ReviewPersistenceIntegrationTests {
    @Autowired
    ReviewRepository reviews;

    @Autowired
    SellerReviewResponseRepository responses;

    @Autowired
    OrderRepository orders;

    @Autowired
    UserRepository users;

    @Autowired
    ProductRepository products;

    @Autowired
    AdminService adminService;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void schemaHasNamedConstraintsForeignKeysAndIndexes() {
        List<String> reviewConstraints = constraintNames("REVIEWS");
        List<String> criteriaConstraints = constraintNames("REVIEW_CRITERIA");
        List<String> responseConstraints = constraintNames("SELLER_REVIEW_RESPONSES");
        List<String> reviewIndexes = indexNames("REVIEWS");

        assertThat(reviewConstraints).contains(
                "UK_REVIEWS_ORDER",
                "FK_REVIEWS_ORDER",
                "CK_REVIEWS_RATING");
        assertThat(criteriaConstraints).contains(
                "UK_REVIEW_CRITERIA_REVIEW_CRITERION",
                "FK_REVIEW_CRITERIA_REVIEW");
        assertThat(responseConstraints).contains(
                "UK_SELLER_REVIEW_RESPONSES_REVIEW",
                "FK_SELLER_REVIEW_RESPONSES_REVIEW");
        assertThat(reviewIndexes).contains(
                "IDX_REVIEWS_SELLER_STATUS_CREATED",
                "IDX_REVIEWS_PRODUCT",
                "IDX_REVIEWS_REVIEWER_CREATED");
    }

    @Test
    void persistsReviewCriteriaSnapshotsAndSellerResponse() {
        User seller = saveUser("review-persist-seller@pado.test", Role.USER);
        User buyer = saveUser("review-persist-buyer@pado.test", Role.USER);
        PurchaseOrder order = saveCompletedOrder(101L, buyer, seller, "Snapshot product");
        Instant deadline = Instant.now().plus(7, ChronoUnit.DAYS);

        Review saved = reviews.saveAndFlush(new Review(order, 5,
                List.of(ReviewCriterion.DESCRIPTION_ACCURACY,
                        ReviewCriterion.COMMUNICATION,
                        ReviewCriterion.COMMUNICATION),
                "  Sản phẩm đúng mô tả.  ", deadline));
        SellerReviewResponse response = responses.saveAndFlush(
                new SellerReviewResponse(saved, seller.getId(), "  Cảm ơn bạn.  "));

        entityManager.clear();

        Review reloaded = reviews.findByOrderId(order.getId()).orElseThrow();
        SellerReviewResponse reloadedResponse = responses.findByReviewId(reloaded.getId()).orElseThrow();
        assertThat(reloaded.getOrder().getId()).isEqualTo(order.getId());
        assertThat(reloaded.getProductId()).isEqualTo(101L);
        assertThat(reloaded.getReviewerId()).isEqualTo(buyer.getId());
        assertThat(reloaded.getSellerId()).isEqualTo(seller.getId());
        assertThat(reloaded.getRating()).isEqualTo(5);
        assertThat(reloaded.getCriteria()).containsExactlyInAnyOrder(
                ReviewCriterion.DESCRIPTION_ACCURACY,
                ReviewCriterion.COMMUNICATION);
        assertThat(reloaded.getContent()).isEqualTo("Sản phẩm đúng mô tả.");
        assertThat(reloaded.getModerationStatus()).isEqualTo(ReviewModerationStatus.VISIBLE);
        assertThat(reloaded.getEditableUntil()).isCloseTo(deadline, within(1, ChronoUnit.MICROS));
        assertThat(reloaded.getCreatedAt()).isNotNull();
        assertThat(reloaded.getUpdatedAt()).isNotNull();
        assertThat(reloadedResponse.getReview().getId()).isEqualTo(reloaded.getId());
        assertThat(reloadedResponse.getSellerId()).isEqualTo(seller.getId());
        assertThat(reloadedResponse.getContent()).isEqualTo("Cảm ơn bạn.");
        assertThat(reloadedResponse.getCreatedAt()).isNotNull();
        assertThat(reloadedResponse.getUpdatedAt()).isNotNull();
        assertThat(response.getId()).isEqualTo(reloadedResponse.getId());
    }

    @Test
    void uniqueConstraintRejectsSecondReviewForOrder() {
        User seller = saveUser("review-unique-seller@pado.test", Role.USER);
        User buyer = saveUser("review-unique-buyer@pado.test", Role.USER);
        PurchaseOrder order = saveCompletedOrder(201L, buyer, seller, "Unique review product");
        reviews.saveAndFlush(review(order, 5));

        assertThatThrownBy(() -> reviews.saveAndFlush(review(order, 4)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void uniqueConstraintRejectsSecondSellerResponseForReview() {
        User seller = saveUser("response-unique-seller@pado.test", Role.USER);
        User buyer = saveUser("response-unique-buyer@pado.test", Role.USER);
        PurchaseOrder order = saveCompletedOrder(202L, buyer, seller, "Unique response product");
        Review persistedReview = reviews.saveAndFlush(review(order, 5));
        responses.saveAndFlush(new SellerReviewResponse(
                persistedReview, seller.getId(), "First response"));

        assertThatThrownBy(() -> responses.saveAndFlush(new SellerReviewResponse(
                persistedReview, seller.getId(), "Second response")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseAndDomainRejectRatingsOutsideOneToFive() {
        User seller = saveUser("review-rating-seller@pado.test", Role.USER);
        User buyer = saveUser("review-rating-buyer@pado.test", Role.USER);
        PurchaseOrder order = saveCompletedOrder(301L, buyer, seller, "Rating constraint product");

        assertThatThrownBy(() -> review(order, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("between 1 and 5");
        assertThatThrownBy(() -> review(order, 6))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("between 1 and 5");

        Instant now = Instant.now();
        assertThatThrownBy(() -> jdbc.update("""
                        insert into reviews
                            (order_id, product_id, reviewer_id, seller_id, rating,
                             moderation_status, editable_until, created_at, updated_at, version)
                        values (?, ?, ?, ?, ?, 'VISIBLE', ?, ?, ?, 0)
                        """,
                order.getId(), order.getProductId(), buyer.getId(), seller.getId(), 6,
                now.plus(7, ChronoUnit.DAYS), now, now))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void domainRejectsInvalidContentAndMismatchedResponseSeller() {
        User seller = saveUser("review-domain-seller@pado.test", Role.USER);
        User otherSeller = saveUser("review-domain-other@pado.test", Role.USER);
        User buyer = saveUser("review-domain-buyer@pado.test", Role.USER);
        PurchaseOrder order = saveCompletedOrder(401L, buyer, seller, "Domain validation product");
        Review review = review(order, 5);

        assertThatThrownBy(() -> review.update(5, Set.of(), "x".repeat(2_001)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2000");
        assertThat(review.getRating()).isEqualTo(5);
        assertThat(review.getCriteria()).containsExactlyInAnyOrder(
                ReviewCriterion.DESCRIPTION_ACCURACY,
                ReviewCriterion.COMMUNICATION);
        assertThatThrownBy(() -> new SellerReviewResponse(review, otherSeller.getId(), "Wrong seller"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must match");
        assertThatThrownBy(() -> new SellerReviewResponse(review, seller.getId(), "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("required");
    }

    @Test
    void deletingSellerAndProductKeepsTransactionReviewAndResponseHistory() {
        User admin = saveUser("review-history-admin@pado.test", Role.ADMIN);
        User seller = saveUser("review-history-seller@pado.test", Role.USER);
        User buyer = saveUser("review-history-buyer@pado.test", Role.USER);
        Product product = products.save(product(seller, "Review history product"));
        PurchaseOrder order = saveCompletedOrder(product.getId(), buyer, seller, product.getTitle());
        Review review = reviews.saveAndFlush(review(order, 5));
        SellerReviewResponse response = responses.saveAndFlush(
                new SellerReviewResponse(review, seller.getId(), "Historical response"));
        Long reviewId = review.getId();
        Long responseId = response.getId();
        Long productId = product.getId();
        Long sellerId = seller.getId();

        adminService.deleteUser(sellerId, admin.getEmail());
        entityManager.flush();
        entityManager.clear();

        assertThat(users.existsById(sellerId)).isFalse();
        assertThat(products.existsById(productId)).isFalse();
        assertThat(orders.existsById(order.getId())).isTrue();
        assertThat(reviews.existsById(reviewId)).isTrue();
        assertThat(responses.existsById(responseId)).isTrue();
        Review retained = reviews.findById(reviewId).orElseThrow();
        assertThat(retained.getSellerId()).isEqualTo(sellerId);
        assertThat(retained.getProductId()).isEqualTo(productId);
    }

    private List<String> constraintNames(String table) {
        return jdbc.queryForList("""
                select constraint_name from information_schema.table_constraints
                where upper(table_name) = ?
                """, String.class, table);
    }

    private List<String> indexNames(String table) {
        return jdbc.queryForList("""
                select index_name from information_schema.indexes
                where upper(table_name) = ?
                """, String.class, table);
    }

    private User saveUser(String email, Role role) {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash("not-used-in-this-test");
        user.setRole(role);
        return users.save(user);
    }

    private PurchaseOrder saveCompletedOrder(Long productId, User buyer, User seller, String productTitle) {
        PurchaseOrder order = new PurchaseOrder();
        order.setProductId(productId);
        order.setBuyerId(buyer.getId());
        order.setSellerId(seller.getId());
        order.setBuyerEmail(buyer.getEmail());
        order.setSellerEmail(seller.getEmail());
        order.setProductTitle(productTitle);
        order.setProductImageUrl("https://example.test/review-product.jpg");
        order.setItemPrice(new BigDecimal("420000"));
        order.setShippingFee(new BigDecimal("30000"));
        order.setTotalAmount(new BigDecimal("450000"));
        order.setDeliveryType(DeliveryType.SHIP);
        order.setStatus(OrderStatus.COMPLETED);
        order.setBuyerName("Review Buyer");
        order.setBuyerPhone("0908123456");
        order.setDeliveryAddress("District 1, HCMC");
        order.setCompletedAt(Instant.now());
        return orders.save(order);
    }

    private Review review(PurchaseOrder order, int rating) {
        return new Review(order, rating,
                Set.of(ReviewCriterion.DESCRIPTION_ACCURACY, ReviewCriterion.COMMUNICATION),
                "Review persistence test", Instant.now().plus(7, ChronoUnit.DAYS));
    }

    private Product product(User seller, String title) {
        Product product = new Product();
        product.setOwner(seller);
        product.setTitle(title);
        product.setBrand("PADO");
        product.setCategory("Jacket");
        product.setSize("M");
        product.setColor("Blue");
        product.setCondition("Like new");
        product.setPrice(new BigDecimal("420000"));
        product.setOriginalPrice(new BigDecimal("1290000"));
        product.setShippingFee(new BigDecimal("30000"));
        product.setDescription("Review persistence integration test");
        product.setReason("Declutter");
        product.setSellerLocation("District 1, HCMC");
        product.setSold(true);
        product.getImages().add("https://example.test/review-history-product.jpg");
        product.getDeliveryOptions().add(DeliveryType.SHIP);
        return product;
    }
}
