package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.Review;
import com.oneforall.padobackend.entity.ReviewCriterion;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.SellerReviewResponse;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.ReviewRepository;
import com.oneforall.padobackend.repository.SellerReviewResponseRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.security.JwtService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class ReviewReadModelIntegrationTests {
    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    ProductRepository products;

    @Autowired
    OrderRepository orders;

    @Autowired
    ReviewRepository reviews;

    @Autowired
    SellerReviewResponseRepository responses;

    @Autowired
    JwtService jwtService;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @Test
    void publicSellerListIsVisiblePaginatedStableAndIncludesAggregateAndResponse() throws Exception {
        Scenario scenario = scenario();

        mvc.perform(get("/api/users/{sellerId}/reviews", scenario.seller().getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerId").value(scenario.seller().getId()))
                .andExpect(jsonPath("$.ratingAverage").value(4.5))
                .andExpect(jsonPath("$.reviewCount").value(2))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[?(@.id == " + scenario.first().getId()
                        + ")].sellerResponse.content").value(hasItem("Cảm ơn bạn.")))
                .andExpect(jsonPath("$.content[?(@.id == " + scenario.hidden().getId() + ")]").isEmpty())
                .andExpect(jsonPath("$.content[*].editableByCurrentUser").value(hasItem(false)))
                .andExpect(jsonPath("$.content[*].respondableByCurrentUser").value(hasItem(false)))
                .andExpect(jsonPath("$.content[0].buyerEmail").doesNotExist());

        mvc.perform(get("/api/users/{sellerId}/reviews", scenario.seller().getId())
                        .header("Authorization", bearer(scenario.seller())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].respondableByCurrentUser")
                        .value(org.hamcrest.Matchers.everyItem(
                                org.hamcrest.Matchers.is(true))));

        mvc.perform(get("/api/users/{sellerId}/reviews", scenario.seller().getId())
                        .param("page", "0").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(false));
        mvc.perform(get("/api/users/{sellerId}/reviews", scenario.seller().getId())
                        .param("page", "1").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.first").value(false))
                .andExpect(jsonPath("$.last").value(true));

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        mvc.perform(get("/api/users/{sellerId}/reviews", scenario.seller().getId())
                        .param("page", "0").param("size", "1"))
                .andExpect(status().isOk());
        assertThat(statistics.getPrepareStatementCount())
                .as("seller exists + page/count + batched response/criteria + aggregate")
                .isLessThanOrEqualTo(6);
    }

    @Test
    void publicSellerListValidatesSellerAndPaginationAndReturnsEmptyAggregate() throws Exception {
        User sellerWithoutReviews = saveUser("review-read-empty-seller");

        mvc.perform(get("/api/users/{sellerId}/reviews", sellerWithoutReviews.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ratingAverage").doesNotExist())
                .andExpect(jsonPath("$.reviewCount").value(0))
                .andExpect(jsonPath("$.content").isEmpty());
        mvc.perform(get("/api/users/{sellerId}/reviews", sellerWithoutReviews.getId())
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/users/{sellerId}/reviews", sellerWithoutReviews.getId())
                        .param("size", "51"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/users/{sellerId}/reviews", Long.MAX_VALUE))
                .andExpect(status().isNotFound());
    }

    @Test
    void userAndProductResponsesUseVisibleSellerAggregateAndReflectRatingUpdates() throws Exception {
        Scenario scenario = scenario();
        Product product = saveProduct(scenario.seller());

        mvc.perform(get("/api/products/{id}", product.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerRatingAverage").value(4.5))
                .andExpect(jsonPath("$.sellerReviewCount").value(2));
        mvc.perform(get("/api/auth/me")
                        .header("Authorization", bearer(scenario.seller())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ratingAverage").value(4.5))
                .andExpect(jsonPath("$.reviewCount").value(2));

        scenario.second().update(1, Set.of(ReviewCriterion.ITEM_CONDITION), "Đã cập nhật");
        reviews.saveAndFlush(scenario.second());

        mvc.perform(get("/api/products/{id}", product.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerRatingAverage").value(3.0))
                .andExpect(jsonPath("$.sellerReviewCount").value(2));
    }

    @Test
    void orderViewerStateIsBatchAssembledForBuyerAndSellerWithinQueryBudget() throws Exception {
        Scenario scenario = scenario();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();

        mvc.perform(get("/api/orders/purchases")
                        .with(user(scenario.firstBuyer().getEmail()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + scenario.firstOrder().getId()
                        + ")].reviewId").value(hasItem(scenario.first().getId().intValue())))
                .andExpect(jsonPath("$[?(@.id == " + scenario.firstOrder().getId()
                        + ")].reviewed").value(hasItem(true)))
                .andExpect(jsonPath("$[?(@.id == " + scenario.firstOrder().getId()
                        + ")].reviewEditableByCurrentUser").value(hasItem(true)))
                .andExpect(jsonPath("$[?(@.id == " + scenario.firstOrder().getId()
                        + ")].sellerResponded").value(hasItem(true)));
        assertThat(statistics.getPrepareStatementCount())
                .as("buyer lookup + order list + batched review state and transaction summaries")
                .isLessThanOrEqualTo(4);

        statistics.clear();
        mvc.perform(get("/api/orders/sales")
                        .with(user(scenario.seller().getEmail()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + scenario.firstOrder().getId()
                        + ")].reviewEditableByCurrentUser").value(hasItem(false)))
                .andExpect(jsonPath("$[?(@.id == " + scenario.hiddenOrder().getId()
                        + ")].reviewed").value(hasItem(true)))
                .andExpect(jsonPath("$[?(@.id == " + scenario.hiddenOrder().getId()
                        + ")].reviewEditableByCurrentUser").value(hasItem(false)));
        assertThat(statistics.getPrepareStatementCount())
                .as("seller lookup + order list + batched review state and transaction summaries")
                .isLessThanOrEqualTo(4);
    }

    private Scenario scenario() {
        User seller = saveUser("review-read-seller");
        User firstBuyer = saveUser("review-read-buyer-a");
        User secondBuyer = saveUser("review-read-buyer-b");
        User hiddenBuyer = saveUser("review-read-buyer-hidden");
        PurchaseOrder firstOrder = saveOrder(firstBuyer, seller, "Public review A");
        PurchaseOrder secondOrder = saveOrder(secondBuyer, seller, "Public review B");
        PurchaseOrder hiddenOrder = saveOrder(hiddenBuyer, seller, "Hidden review");
        Instant deadline = Instant.now().plus(7, ChronoUnit.DAYS);
        Review first = saveReview(firstOrder, 5, deadline, "Đánh giá năm sao");
        Review second = saveReview(secondOrder, 4, deadline, "Đánh giá bốn sao");
        Review hidden = saveReview(hiddenOrder, 1, deadline, "Nội dung đã ẩn");
        responses.saveAndFlush(new SellerReviewResponse(first, seller.getId(), "Cảm ơn bạn."));
        jdbc.update("update reviews set moderation_status = 'HIDDEN' where id = ?", hidden.getId());
        return new Scenario(seller, firstBuyer, firstOrder, hiddenOrder, first, second, hidden);
    }

    private User saveUser(String prefix) {
        User user = new User();
        user.setEmail(prefix + "-" + suffix() + "@pado.test");
        user.setPasswordHash("not-used-by-jwt-test");
        user.setRole(Role.USER);
        return users.saveAndFlush(user);
    }

    private PurchaseOrder saveOrder(User buyer, User seller, String productTitle) {
        PurchaseOrder order = new PurchaseOrder();
        order.setProductId(UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE);
        order.setBuyerId(buyer.getId());
        order.setSellerId(seller.getId());
        order.setBuyerEmail(buyer.getEmail());
        order.setSellerEmail(seller.getEmail());
        order.setProductTitle(productTitle);
        order.setProductImageUrl("https://example.test/review-read-product.jpg");
        order.setItemPrice(new BigDecimal("420000"));
        order.setShippingFee(new BigDecimal("30000"));
        order.setTotalAmount(new BigDecimal("450000"));
        order.setDeliveryType(DeliveryType.SHIP);
        order.setStatus(OrderStatus.COMPLETED);
        order.setBuyerName("Review Buyer");
        order.setBuyerPhone("0908123456");
        order.setDeliveryAddress("District 1, HCMC");
        order.setCompletedAt(Instant.now());
        return orders.saveAndFlush(order);
    }

    private Review saveReview(PurchaseOrder order, int rating, Instant deadline, String content) {
        return reviews.saveAndFlush(new Review(
                order,
                rating,
                Set.of(ReviewCriterion.DESCRIPTION_ACCURACY, ReviewCriterion.COMMUNICATION),
                content,
                deadline));
    }

    private Product saveProduct(User owner) {
        Product product = new Product();
        product.setOwner(owner);
        product.setTitle("Review aggregate product " + suffix());
        product.setBrand("PADO");
        product.setCategory("Jacket");
        product.setSize("M");
        product.setColor("Blue");
        product.setCondition("Like new");
        product.setPrice(new BigDecimal("420000"));
        product.setOriginalPrice(new BigDecimal("1290000"));
        product.setShippingFee(new BigDecimal("30000"));
        product.setDescription("Product review aggregate integration test");
        product.setReason("Declutter");
        product.setSellerLocation("District 1, HCMC");
        product.setSold(false);
        product.getImages().add("https://example.test/review-aggregate-product.jpg");
        product.getDeliveryOptions().add(DeliveryType.MEETUP);
        return products.saveAndFlush(product);
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }

    private String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record Scenario(
            User seller,
            User firstBuyer,
            PurchaseOrder firstOrder,
            PurchaseOrder hiddenOrder,
            Review first,
            Review second,
            Review hidden
    ) {}
}
