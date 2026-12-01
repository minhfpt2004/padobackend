package com.oneforall.padobackend;

import com.jayway.jsonpath.JsonPath;
import com.oneforall.padobackend.audit.AuditRequestFilter;
import com.oneforall.padobackend.entity.AuditCategory;
import com.oneforall.padobackend.entity.AuditEvent;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditSource;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.Review;
import com.oneforall.padobackend.entity.ReviewCriterion;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AuditEventRepository;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ReviewAuditIntegrationTests {
    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    OrderRepository orders;

    @Autowired
    ReviewRepository reviews;

    @Autowired
    AuditEventRepository auditEvents;

    @Autowired
    JwtService jwtService;

    @Test
    void reviewAndResponseMutationsCreateCorrelatedContentFreeAuditEvents() throws Exception {
        String prefix = "review-audit-" + suffix();
        User seller = saveUser(prefix + "-seller");
        User buyer = saveUser(prefix + "-buyer");
        PurchaseOrder order = saveCompletedOrder(buyer, seller);

        MvcResult createdResult = mvc.perform(post("/api/orders/{orderId}/review", order.getId())
                        .header("Authorization", bearer(buyer))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, prefix + "-create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rating":4,"criteria":["COMMUNICATION"],
                                 "content":"Private review content must not enter audit"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        long reviewId = jsonLong(createdResult, "$.id");

        AuditEvent created = singleAudit(prefix + "-create", AuditEventType.REVIEW_CREATED);
        assertReviewAudit(created, buyer, reviewId, order, Map.of("ratingAfter", 4));
        assertContentFree(created);

        mvc.perform(put("/api/reviews/{reviewId}", reviewId)
                        .header("Authorization", bearer(buyer))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, prefix + "-update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rating":5,"criteria":["ITEM_CONDITION"],
                                 "content":"Updated private content","version":0}
                                """))
                .andExpect(status().isOk());

        AuditEvent updated = singleAudit(prefix + "-update", AuditEventType.REVIEW_UPDATED);
        assertReviewAudit(updated, buyer, reviewId, order,
                Map.of("ratingBefore", 4, "ratingAfter", 5));
        assertContentFree(updated);

        String staleRequestId = prefix + "-stale";
        mvc.perform(put("/api/reviews/{reviewId}", reviewId)
                        .header("Authorization", bearer(buyer))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, staleRequestId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rating":2,"criteria":[],"content":"Stale content","version":0}
                                """))
                .andExpect(status().isConflict());
        assertThat(auditEvents.findByRequestIdOrderByIdAsc(staleRequestId)).isEmpty();

        MvcResult responseResult = mvc.perform(put("/api/reviews/{reviewId}/response", reviewId)
                        .header("Authorization", bearer(seller))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, prefix + "-response-create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"Private seller response\"}"))
                .andExpect(status().isOk())
                .andReturn();
        long responseVersion = jsonLong(responseResult, "$.version");

        AuditEvent responseCreated = singleAudit(
                prefix + "-response-create", AuditEventType.REVIEW_RESPONSE_CREATED);
        assertReviewAudit(responseCreated, seller, reviewId, order, Map.of());
        assertContentFree(responseCreated);

        mvc.perform(put("/api/reviews/{reviewId}/response", reviewId)
                        .header("Authorization", bearer(seller))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, prefix + "-response-update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"Updated private response\",\"version\":"
                                + responseVersion + "}"))
                .andExpect(status().isOk());

        AuditEvent responseUpdated = singleAudit(
                prefix + "-response-update", AuditEventType.REVIEW_RESPONSE_UPDATED);
        assertReviewAudit(responseUpdated, seller, reviewId, order, Map.of());
        assertContentFree(responseUpdated);
    }

    @Test
    void hideReviewCreatesDedicatedAuditAlongsideReportLifecycleAudit() throws Exception {
        String prefix = "review-hide-audit-" + suffix();
        User seller = saveUser(prefix + "-seller");
        User buyer = saveUser(prefix + "-buyer");
        User reporter = saveUser(prefix + "-reporter");
        User admin = users.findByEmailIgnoreCase("admin@pado.test").orElseThrow();
        PurchaseOrder order = saveCompletedOrder(buyer, seller);
        Review review = reviews.saveAndFlush(new Review(order, 3,
                Set.of(ReviewCriterion.DESCRIPTION_ACCURACY), "Hidden private content",
                Instant.now().plus(7, ChronoUnit.DAYS)));

        MvcResult reportResult = mvc.perform(post("/api/reports")
                        .header("Authorization", bearer(reporter))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"targetType":"REVIEW","targetId":%d,"reason":"HARASSMENT",
                                 "details":"Review violates policy."}
                                """.formatted(review.getId())))
                .andExpect(status().isCreated())
                .andReturn();
        long reportId = jsonLong(reportResult, "$.id");

        mvc.perform(patch("/api/admin/reports/{id}/claim", reportId)
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());

        String requestId = prefix + "-hide";
        mvc.perform(patch("/api/admin/reports/{id}/resolve", reportId)
                        .header("Authorization", bearer(admin))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, requestId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resolutionNote":"Sensitive moderation note must stay private.",
                                 "action":"HIDE_REVIEW"}
                                """))
                .andExpect(status().isOk());

        List<AuditEvent> events = auditEvents.findByRequestIdOrderByIdAsc(requestId);
        assertThat(events).extracting(AuditEvent::getEventType).containsExactly(
                AuditEventType.REVIEW_MODERATION_HIDDEN,
                AuditEventType.REPORT_RESOLVED);

        AuditEvent hidden = events.getFirst();
        assertReviewAudit(hidden, admin, review.getId(), order,
                Map.of("ratingBefore", 3, "reportId", reportId));
        assertThat(hidden.getSource()).isEqualTo(AuditSource.ADMIN);
        assertContentFree(hidden);
    }

    private void assertReviewAudit(AuditEvent event, User actor, long reviewId,
                                   PurchaseOrder order, Map<String, ?> eventMetadata) {
        assertThat(event.getCategory()).isEqualTo(AuditCategory.REVIEW);
        assertThat(event.getActorUserId()).isEqualTo(actor.getId());
        assertThat(event.getActorEmail()).isEqualToIgnoringCase(actor.getEmail());
        assertThat(event.getTargetType()).isEqualTo(AuditTargetType.REVIEW);
        assertThat(event.getTargetId()).isEqualTo(String.valueOf(reviewId));
        assertThat(event.getRequestId()).isNotBlank();
        assertNumericMetadata(event, "orderId", order.getId());
        assertNumericMetadata(event, "productId", order.getProductId());
        assertNumericMetadata(event, "reviewerId", order.getBuyerId());
        assertNumericMetadata(event, "sellerId", order.getSellerId());
        assertThat(event.getMetadata())
                .containsEntry("httpMethod", event.getMetadata().get("httpMethod"))
                .containsEntry("requestPath", event.getMetadata().get("requestPath"));
        eventMetadata.forEach((key, value) -> {
            if (value instanceof Number number) {
                assertNumericMetadata(event, key, number.longValue());
            } else {
                assertThat(event.getMetadata()).containsEntry(key, value);
            }
        });
    }

    private void assertNumericMetadata(AuditEvent event, String key, long expected) {
        assertThat(event.getMetadata().get(key)).isInstanceOf(Number.class);
        assertThat(((Number) event.getMetadata().get(key)).longValue()).isEqualTo(expected);
    }

    private void assertContentFree(AuditEvent event) {
        assertThat(event.getMetadata()).doesNotContainKeys(
                "content", "response", "email", "token", "moderationNote", "resolutionNote");
        assertThat(event.getMetadata().values().toString())
                .doesNotContain("Private review", "private content", "private response",
                        "Sensitive moderation note");
    }

    private AuditEvent singleAudit(String requestId, AuditEventType type) {
        List<AuditEvent> matching = auditEvents.findByRequestIdOrderByIdAsc(requestId).stream()
                .filter(event -> event.getEventType() == type)
                .toList();
        assertThat(matching).hasSize(1);
        return matching.getFirst();
    }

    private User saveUser(String prefix) {
        User user = new User();
        user.setEmail(prefix + "@pado.test");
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
        order.setProductTitle("Audited review product " + suffix());
        order.setProductImageUrl("https://example.test/review-audit.jpg");
        order.setItemPrice(new BigDecimal("420000"));
        order.setShippingFee(BigDecimal.ZERO);
        order.setTotalAmount(new BigDecimal("420000"));
        order.setDeliveryType(DeliveryType.MEETUP);
        order.setStatus(OrderStatus.COMPLETED);
        order.setBuyerName("Review Audit Buyer");
        order.setBuyerPhone("0908123456");
        order.setMeetupLocation("District 1, HCMC");
        order.setCompletedAt(Instant.now());
        return orders.saveAndFlush(order);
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
