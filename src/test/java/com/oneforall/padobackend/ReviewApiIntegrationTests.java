package com.oneforall.padobackend;

import com.jayway.jsonpath.JsonPath;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.Review;
import com.oneforall.padobackend.entity.ReviewCriterion;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ReviewRepository;
import com.oneforall.padobackend.repository.SellerReviewResponseRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ReviewApiIntegrationTests {
    private static final String CREATE_BODY = """
            {
              "rating": 5,
              "criteria": ["DESCRIPTION_ACCURACY", "COMMUNICATION"],
              "content": "Sản phẩm đúng mô tả."
            }
            """;

    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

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

    @Test
    void everyPhaseTwoReviewEndpointRequiresAuthentication() throws Exception {
        mvc.perform(post("/api/orders/{orderId}/review", 1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/orders/{orderId}/review", 1))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/api/reviews/{reviewId}", 1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody(0)))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/api/reviews/{reviewId}/response", 1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(responseBody("Cảm ơn bạn", null)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void buyerCreatesReviewWithSnapshotsCriteriaAndSevenDayDeadline() throws Exception {
        User seller = saveUser("review-api-create-seller");
        User buyer = saveUser("review-api-create-buyer");
        PurchaseOrder order = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());

        MvcResult result = mvc.perform(post("/api/orders/{orderId}/review", order.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderId").value(order.getId()))
                .andExpect(jsonPath("$.productId").value(order.getProductId()))
                .andExpect(jsonPath("$.reviewerId").value(buyer.getId()))
                .andExpect(jsonPath("$.sellerId").value(seller.getId()))
                .andExpect(jsonPath("$.reviewerDisplayName").value(emailHandle(buyer)))
                .andExpect(jsonPath("$.rating").value(5))
                .andExpect(jsonPath("$.criteria.length()").value(2))
                .andExpect(jsonPath("$.content").value("Sản phẩm đúng mô tả."))
                .andExpect(jsonPath("$.moderationStatus").value("VISIBLE"))
                .andExpect(jsonPath("$.editableByCurrentUser").value(true))
                .andExpect(jsonPath("$.respondableByCurrentUser").value(false))
                .andExpect(jsonPath("$.sellerResponse").doesNotExist())
                .andExpect(jsonPath("$.version").value(0))
                .andReturn();

        Long reviewId = jsonLong(result, "$.id");
        Review saved = reviews.findById(reviewId).orElseThrow();
        assertThat(jdbc.queryForList(
                "select criterion from review_criteria where review_id = ?", String.class, reviewId))
                .containsExactlyInAnyOrder("DESCRIPTION_ACCURACY", "COMMUNICATION");
        assertThat(Duration.between(saved.getCreatedAt(), saved.getEditableUntil()))
                .isEqualTo(Duration.ofDays(7));
        assertThat(saved.getProductId()).isEqualTo(order.getProductId());
        assertThat(saved.getReviewerId()).isEqualTo(buyer.getId());
        assertThat(saved.getSellerId()).isEqualTo(seller.getId());
        mvc.perform(get("/api/transaction-notifications").header("Authorization", bearer(seller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.notifications.content[0].kind").value("REVIEW_RECEIVED"))
                .andExpect(jsonPath("$.notifications.content[0].activity.targetId").value(order.getId()));
        mvc.perform(get("/api/transaction-notifications").header("Authorization", bearer(buyer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notifications.content").isEmpty());
    }

    @Test
    void createEnforcesParticipantBuyerCompletedStatusAndCompletedTimestamp() throws Exception {
        User seller = saveUser("review-api-policy-seller");
        User buyer = saveUser("review-api-policy-buyer");
        User outsider = saveUser("review-api-policy-outsider");
        PurchaseOrder completed = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());

        mvc.perform(post("/api/orders/{orderId}/review", completed.getId())
                        .header("Authorization", bearer(seller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Only the buyer can review this order"));
        mvc.perform(post("/api/orders/{orderId}/review", completed.getId())
                        .header("Authorization", bearer(outsider))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isNotFound());

        for (OrderStatus status : List.of(
                OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.CANCELLED)) {
            PurchaseOrder ineligible = saveOrder(buyer, seller, status, null);
            mvc.perform(post("/api/orders/{orderId}/review", ineligible.getId())
                            .header("Authorization", bearer(buyer))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(CREATE_BODY))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value("Only completed orders can be reviewed"));
        }

        PurchaseOrder missingTimestamp = saveOrder(buyer, seller, OrderStatus.COMPLETED, null);
        mvc.perform(post("/api/orders/{orderId}/review", missingTimestamp.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isConflict());
    }

    @Test
    void duplicateAndConcurrentCreateReturnConflictAndKeepOneReview() throws Exception {
        User seller = saveUser("review-api-race-seller");
        User buyer = saveUser("review-api-race-buyer");
        PurchaseOrder sequentialOrder = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());

        mvc.perform(post("/api/orders/{orderId}/review", sequentialOrder.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/orders/{orderId}/review", sequentialOrder.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("This order has already been reviewed"));

        PurchaseOrder concurrentOrder = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());
        List<Integer> statuses = runConcurrentCreates(concurrentOrder.getId(), bearer(buyer));
        assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        Integer count = jdbc.queryForObject(
                "select count(*) from reviews where order_id = ?", Integer.class, concurrentOrder.getId());
        assertThat(count).isEqualTo(1);
    }

    @Test
    void participantsCanReadReviewWhileOutsiderAndMissingReviewReceiveNotFound() throws Exception {
        User seller = saveUser("review-api-read-seller");
        User buyer = saveUser("review-api-read-buyer");
        User outsider = saveUser("review-api-read-outsider");
        PurchaseOrder order = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());
        Review review = saveReview(order, 5, Instant.now().plus(7, ChronoUnit.DAYS));

        mvc.perform(get("/api/orders/{orderId}/review", order.getId())
                        .header("Authorization", bearer(buyer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(review.getId()))
                .andExpect(jsonPath("$.editableByCurrentUser").value(true))
                .andExpect(jsonPath("$.respondableByCurrentUser").value(false));
        mvc.perform(get("/api/orders/{orderId}/review", order.getId())
                        .header("Authorization", bearer(seller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.editableByCurrentUser").value(false))
                .andExpect(jsonPath("$.respondableByCurrentUser").value(true));
        mvc.perform(get("/api/orders/{orderId}/review", order.getId())
                        .header("Authorization", bearer(outsider)))
                .andExpect(status().isNotFound());

        PurchaseOrder noReview = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());
        mvc.perform(get("/api/orders/{orderId}/review", noReview.getId())
                        .header("Authorization", bearer(buyer)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Review not found"));
    }

    @Test
    void buyerUpdatesWithinWindowAndStaleOrExpiredUpdatesConflict() throws Exception {
        User seller = saveUser("review-api-update-seller");
        User buyer = saveUser("review-api-update-buyer");
        User outsider = saveUser("review-api-update-outsider");
        PurchaseOrder order = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());
        Review review = saveReview(order, 5, Instant.now().plus(7, ChronoUnit.DAYS));

        mvc.perform(put("/api/reviews/{reviewId}", review.getId())
                        .header("Authorization", bearer(seller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody(0)))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/reviews/{reviewId}", review.getId())
                        .header("Authorization", bearer(outsider))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody(0)))
                .andExpect(status().isNotFound());

        mvc.perform(put("/api/reviews/{reviewId}", review.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody(0)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rating").value(4))
                .andExpect(jsonPath("$.content").value("Cập nhật nhận xét."))
                .andExpect(jsonPath("$.version").value(1));

        mvc.perform(put("/api/reviews/{reviewId}", review.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody(0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Review version is stale"));

        PurchaseOrder expiredOrder = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());
        Review expired = saveReview(expiredOrder, 5, Instant.now().minus(1, ChronoUnit.SECONDS));
        mvc.perform(put("/api/reviews/{reviewId}", expired.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody(0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("The review edit window has expired"));
    }

    @Test
    void sellerCreatesAndUpdatesSingleResponseWithVersionChecks() throws Exception {
        User seller = saveUser("review-api-response-seller");
        User buyer = saveUser("review-api-response-buyer");
        User outsider = saveUser("review-api-response-outsider");
        PurchaseOrder order = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());
        Review review = saveReview(order, 5, Instant.now().plus(7, ChronoUnit.DAYS));

        mvc.perform(put("/api/reviews/{reviewId}/response", review.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(responseBody("Buyer cannot respond", null)))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/reviews/{reviewId}/response", review.getId())
                        .header("Authorization", bearer(outsider))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(responseBody("Outsider cannot respond", null)))
                .andExpect(status().isNotFound());

        mvc.perform(put("/api/reviews/{reviewId}/response", review.getId())
                        .header("Authorization", bearer(seller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(responseBody("  Cảm ơn bạn.  ", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerId").value(seller.getId()))
                .andExpect(jsonPath("$.content").value("Cảm ơn bạn."))
                .andExpect(jsonPath("$.version").value(0));

        mvc.perform(put("/api/reviews/{reviewId}/response", review.getId())
                        .header("Authorization", bearer(seller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(responseBody("Missing version", null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Seller response version is required"));
        mvc.perform(put("/api/reviews/{reviewId}/response", review.getId())
                        .header("Authorization", bearer(seller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(responseBody("Updated response", 0L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("Updated response"))
                .andExpect(jsonPath("$.version").value(1));
        mvc.perform(put("/api/reviews/{reviewId}/response", review.getId())
                        .header("Authorization", bearer(seller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(responseBody("Stale response", 0L)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Seller response version is stale"));

        mvc.perform(get("/api/orders/{orderId}/review", order.getId())
                        .header("Authorization", bearer(buyer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerResponse.content").value("Updated response"))
                .andExpect(jsonPath("$.sellerResponse.version").value(1));
        assertThat(responses.findByReviewId(review.getId())).isPresent();
        mvc.perform(get("/api/transaction-notifications").header("Authorization", bearer(buyer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.notifications.content[0].kind").value("REVIEW_REPLIED"))
                .andExpect(jsonPath("$.notifications.content[0].activity.targetId").value(order.getId()))
                .andExpect(jsonPath("$.notifications.content[0].activity.content").doesNotExist());
        mvc.perform(get("/api/transaction-notifications").header("Authorization", bearer(outsider)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notifications.content").isEmpty());
    }

    @Test
    void requestValidationRejectsInvalidRatingContentCriteriaAndVersion() throws Exception {
        User seller = saveUser("review-api-validation-seller");
        User buyer = saveUser("review-api-validation-buyer");
        PurchaseOrder order = saveOrder(buyer, seller, OrderStatus.COMPLETED, Instant.now());

        mvc.perform(post("/api/orders/{orderId}/review", order.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":0,\"criteria\":[],\"content\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.rating").exists());
        mvc.perform(post("/api/orders/{orderId}/review", order.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":5,\"criteria\":[\"UNKNOWN\"],\"content\":null}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/orders/{orderId}/review", order.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":5,\"criteria\":[],\"content\":\""
                                + "x".repeat(2_001) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.content").exists());

        Review review = saveReview(order, 5, Instant.now().plus(7, ChronoUnit.DAYS));
        mvc.perform(put("/api/reviews/{reviewId}", review.getId())
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":4,\"criteria\":[],\"content\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.version").exists());
        mvc.perform(put("/api/reviews/{reviewId}/response", review.getId())
                        .header("Authorization", bearer(seller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(responseBody("   ", null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.content").exists());
    }

    private List<Integer> runConcurrentCreates(Long orderId, String authorization) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Integer> task = () -> {
            ready.countDown();
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Concurrent review requests did not become ready");
            }
            MockHttpServletRequestBuilder request = post("/api/orders/{orderId}/review", orderId)
                    .header("Authorization", authorization)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(CREATE_BODY);
            return mvc.perform(request).andReturn().getResponse().getStatus();
        };
        try {
            Future<Integer> first = executor.submit(task);
            Future<Integer> second = executor.submit(task);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private User saveUser(String prefix) {
        User user = new User();
        user.setEmail(prefix + "-" + suffix() + "@pado.test");
        user.setPasswordHash("not-used-by-jwt-test");
        user.setRole(Role.USER);
        return users.saveAndFlush(user);
    }

    private PurchaseOrder saveOrder(User buyer, User seller, OrderStatus status, Instant completedAt) {
        PurchaseOrder order = new PurchaseOrder();
        order.setProductId(UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE);
        order.setBuyerId(buyer.getId());
        order.setSellerId(seller.getId());
        order.setBuyerEmail(buyer.getEmail());
        order.setSellerEmail(seller.getEmail());
        order.setProductTitle("Review API product " + suffix());
        order.setProductImageUrl("https://example.test/review-api-product.jpg");
        order.setItemPrice(new BigDecimal("420000"));
        order.setShippingFee(new BigDecimal("30000"));
        order.setTotalAmount(new BigDecimal("450000"));
        order.setDeliveryType(DeliveryType.SHIP);
        order.setStatus(status);
        order.setBuyerName("Review Buyer");
        order.setBuyerPhone("0908123456");
        order.setDeliveryAddress("District 1, HCMC");
        order.setCompletedAt(completedAt);
        return orders.saveAndFlush(order);
    }

    private Review saveReview(PurchaseOrder order, int rating, Instant editableUntil) {
        return reviews.saveAndFlush(new Review(order, rating,
                Set.of(ReviewCriterion.DESCRIPTION_ACCURACY, ReviewCriterion.COMMUNICATION),
                "Initial review", editableUntil));
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }

    private String updateBody(long version) {
        return """
                {
                  "rating": 4,
                  "criteria": ["DESCRIPTION_ACCURACY"],
                  "content": "  Cập nhật nhận xét.  ",
                  "version": %d
                }
                """.formatted(version);
    }

    private String responseBody(String content, Long version) {
        String escaped = content.replace("\\", "\\\\").replace("\"", "\\\"");
        return "{\"content\":\"" + escaped + "\",\"version\":"
                + (version == null ? "null" : version) + "}";
    }

    private Long jsonLong(MvcResult result, String path) throws Exception {
        Number value = JsonPath.read(result.getResponse().getContentAsString(), path);
        return value.longValue();
    }

    private String emailHandle(User user) {
        return user.getEmail().substring(0, user.getEmail().indexOf('@'));
    }

    private String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
