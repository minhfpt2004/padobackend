package com.oneforall.padobackend;

import com.jayway.jsonpath.JsonPath;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.Review;
import com.oneforall.padobackend.entity.ReviewCriterion;
import com.oneforall.padobackend.entity.ReviewModerationStatus;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ReviewRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ReviewReportIntegrationTests {
    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    OrderRepository orders;

    @Autowired
    ReviewRepository reviews;

    @Autowired
    JwtService jwtService;

    @Test
    void userReportsVisibleReviewAndAdminHideRemovesItFromListAndAggregate() throws Exception {
        User seller = saveUser("review-report-seller");
        User buyer = saveUser("review-report-buyer");
        User reporter = saveUser("review-report-reporter");
        Review review = saveReview(saveCompletedOrder(buyer, seller), 5);
        User admin = users.findByEmailIgnoreCase("admin@pado.test").orElseThrow();

        mvc.perform(get("/api/users/{sellerId}/reviews", seller.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewCount").value(1))
                .andExpect(jsonPath("$.ratingAverage").value(5.0));

        MvcResult created = mvc.perform(post("/api/reports")
                        .header("Authorization", bearer(reporter))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reportBody("REVIEW", review.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.targetType").value("REVIEW"))
                .andExpect(jsonPath("$.targetId").value(review.getId()))
                .andExpect(jsonPath("$.targetLabel")
                        .value("Review for order PD-%05d".formatted(review.getOrder().getId())))
                .andExpect(jsonPath("$.reportedUserId").value(buyer.getId()))
                .andReturn();
        long reportId = jsonLong(created, "$.id");

        mvc.perform(post("/api/reports")
                        .header("Authorization", bearer(reporter))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reportBody("REVIEW", review.getId())))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/admin/reports")
                        .header("Authorization", bearer(admin))
                        .param("targetType", "REVIEW"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(reportId));

        claim(reportId, admin);
        mvc.perform(patch("/api/admin/reports/{id}/resolve", reportId)
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolutionNote":"Review contains harassment.",
                                 "action":"HIDE_REVIEW"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.resolutionAction").value("HIDE_REVIEW"));

        assertThat(reviews.findById(review.getId()).orElseThrow().getModerationStatus())
                .isEqualTo(ReviewModerationStatus.HIDDEN);
        mvc.perform(get("/api/users/{sellerId}/reviews", seller.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.reviewCount").value(0))
                .andExpect(jsonPath("$.ratingAverage").doesNotExist());
    }

    @Test
    void reviewerCannotSelfReportAndHiddenReviewLooksMissing() throws Exception {
        User seller = saveUser("review-report-policy-seller");
        User buyer = saveUser("review-report-policy-buyer");
        User outsider = saveUser("review-report-policy-outsider");
        Review review = saveReview(saveCompletedOrder(buyer, seller), 4);

        mvc.perform(post("/api/reports")
                        .header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reportBody("REVIEW", review.getId())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("You cannot report your own review"));

        review.hide();
        reviews.saveAndFlush(review);
        mvc.perform(post("/api/reports")
                        .header("Authorization", bearer(outsider))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reportBody("REVIEW", review.getId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Review not found"));
    }

    @Test
    void moderationActionsRejectMismatchedTargetTypes() throws Exception {
        User seller = saveUser("review-report-action-seller");
        User buyer = saveUser("review-report-action-buyer");
        User reporter = saveUser("review-report-action-reporter");
        User admin = users.findByEmailIgnoreCase("admin@pado.test").orElseThrow();
        Review review = saveReview(saveCompletedOrder(buyer, seller), 3);

        MvcResult reviewReport = mvc.perform(post("/api/reports")
                        .header("Authorization", bearer(reporter))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reportBody("REVIEW", review.getId())))
                .andExpect(status().isCreated())
                .andReturn();
        long reviewReportId = jsonLong(reviewReport, "$.id");
        claim(reviewReportId, admin);
        mvc.perform(patch("/api/admin/reports/{id}/resolve", reviewReportId)
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolutionNote":"Wrong action for target.",
                                 "action":"HIDE_PRODUCT"}
                                """))
                .andExpect(status().isConflict());
        assertThat(reviews.findById(review.getId()).orElseThrow().getModerationStatus())
                .isEqualTo(ReviewModerationStatus.VISIBLE);

        MvcResult userReport = mvc.perform(post("/api/reports")
                        .header("Authorization", bearer(reporter))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reportBody("USER", buyer.getId())))
                .andExpect(status().isCreated())
                .andReturn();
        long userReportId = jsonLong(userReport, "$.id");
        claim(userReportId, admin);
        mvc.perform(patch("/api/admin/reports/{id}/resolve", userReportId)
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolutionNote":"Wrong action for target.",
                                 "action":"HIDE_REVIEW"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message")
                        .value("HIDE_REVIEW is only valid for review reports"));
    }

    private void claim(long reportId, User admin) throws Exception {
        mvc.perform(patch("/api/admin/reports/{id}/claim", reportId)
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());
    }

    private User saveUser(String prefix) {
        User user = new User();
        user.setEmail(prefix + "-" + suffix() + "@pado.test");
        user.setPasswordHash("not-used-by-jwt-test");
        user.setRole(Role.USER);
        return users.saveAndFlush(user);
    }

    private PurchaseOrder saveCompletedOrder(User buyer, User seller) {
        PurchaseOrder order = new PurchaseOrder();
        order.setProductId(UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE);
        order.setBuyerId(buyer.getId());
        order.setSellerId(seller.getId());
        order.setBuyerEmail(buyer.getEmail());
        order.setSellerEmail(seller.getEmail());
        order.setProductTitle("Reported review product " + suffix());
        order.setProductImageUrl("https://example.test/review-report.jpg");
        order.setItemPrice(new BigDecimal("420000"));
        order.setShippingFee(BigDecimal.ZERO);
        order.setTotalAmount(new BigDecimal("420000"));
        order.setDeliveryType(DeliveryType.MEETUP);
        order.setStatus(OrderStatus.COMPLETED);
        order.setBuyerName("Review Reporter");
        order.setBuyerPhone("0908123456");
        order.setMeetupLocation("District 1, HCMC");
        order.setCompletedAt(Instant.now());
        return orders.saveAndFlush(order);
    }

    private Review saveReview(PurchaseOrder order, int rating) {
        return reviews.saveAndFlush(new Review(order, rating,
                Set.of(ReviewCriterion.COMMUNICATION), "Review report content",
                Instant.now().plus(7, ChronoUnit.DAYS)));
    }

    private String reportBody(String targetType, long targetId) {
        return """
                {"targetType":"%s","targetId":%d,"reason":"HARASSMENT",
                 "details":"Public content violates community rules."}
                """.formatted(targetType, targetId);
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }

    private long jsonLong(MvcResult result, String path) throws Exception {
        Number value = JsonPath.read(result.getResponse().getContentAsString(), path);
        return value.longValue();
    }

    private String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
