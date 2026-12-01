package com.oneforall.padobackend;

import com.oneforall.padobackend.audit.AuditRequestFilter;
import com.oneforall.padobackend.entity.AuditEvent;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditSource;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.repository.AuditEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.oneforall.padobackend.AuthTestHelper.registerAndVerify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ProductListingLifecycleApiIntegrationTests {
    private static final Pattern TOKEN = Pattern.compile("\\\"accessToken\\\":\\\"([^\\\"]+)\\\"");
    private static final Pattern ID = Pattern.compile("\\\"id\\\":(\\d+)");

    @Autowired
    MockMvc mvc;

    @Autowired
    AuditEventRepository auditEvents;

    @Test
    void ownerCanManageLifecycleWhileInvalidAccessAndActiveOrdersAreRejected() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String ownerEmail = "lifecycle-owner-" + suffix + "@pado.test";
        String otherEmail = "lifecycle-other-" + suffix + "@pado.test";
        String buyerEmail = "lifecycle-buyer-" + suffix + "@pado.test";
        String password = "StrongPassword123!";
        registerAndVerify(mvc, ownerEmail, password);
        registerAndVerify(mvc, otherEmail, password);
        registerAndVerify(mvc, buyerEmail, password);
        String ownerToken = login(ownerEmail, password);
        String otherToken = login(otherEmail, password);
        String buyerToken = login(buyerEmail, password);

        mvc.perform(post("/api/products/drafts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody("Unauthorized draft")))
                .andExpect(status().isUnauthorized());

        MvcResult draftResult = mvc.perform(post("/api/products/drafts")
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody("Lifecycle draft " + suffix)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.listingStatus").value("DRAFT"))
                .andExpect(jsonPath("$.moderationStatus").value("APPROVED"))
                .andExpect(jsonPath("$.sold").value(false))
                .andExpect(jsonPath("$.statusChangedAt").exists())
                .andReturn();
        long draftId = extractLong(ID, draftResult.getResponse().getContentAsString());

        mvc.perform(get("/api/products/{id}", draftId))
                .andExpect(status().isNotFound());
        assertProductAbsentFromFeed(draftId);
        mvc.perform(get("/api/products/mine")
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + draftId + ")].listingStatus")
                        .value(hasItem("DRAFT")));
        mvc.perform(post("/api/orders")
                        .header("Authorization", bearer(buyerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody(draftId)))
                .andExpect(status().isConflict());

        mvc.perform(patch("/api/products/{id}/publish", draftId)
                        .header("Authorization", bearer(otherToken)))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/products/{id}/publish", draftId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingStatus").value("PUBLISHED"));
        mvc.perform(get("/api/products/{id}", draftId))
                .andExpect(status().isOk());
        assertProductPresentInFeed(draftId);
        mvc.perform(patch("/api/products/{id}/publish", draftId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isConflict());

        mvc.perform(patch("/api/products/{id}/pause", draftId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingStatus").value("PAUSED"));
        mvc.perform(get("/api/products/{id}", draftId))
                .andExpect(status().isNotFound());
        assertProductAbsentFromFeed(draftId);
        mvc.perform(patch("/api/products/{id}/republish", draftId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingStatus").value("PUBLISHED"));
        assertProductPresentInFeed(draftId);
        mvc.perform(patch("/api/products/{id}/archive", draftId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingStatus").value("ARCHIVED"));
        assertProductAbsentFromFeed(draftId);
        mvc.perform(patch("/api/products/{id}/republish", draftId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/products/{id}", draftId)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody("Archived update")))
                .andExpect(status().isConflict());

        MvcResult activeProduct = mvc.perform(post("/api/products")
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody("Active order product " + suffix)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.listingStatus").value("PUBLISHED"))
                .andReturn();
        long activeProductId = extractLong(ID, activeProduct.getResponse().getContentAsString());
        MvcResult activeOrder = mvc.perform(post("/api/orders")
                        .header("Authorization", bearer(buyerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody(activeProductId)))
                .andExpect(status().isCreated())
                .andReturn();
        long activeOrderId = extractLong(ID, activeOrder.getResponse().getContentAsString());
        assertProductPresentInFeed(activeProductId);
        mvc.perform(patch("/api/products/{id}/pause", activeProductId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isConflict());
        mvc.perform(patch("/api/products/{id}/archive", activeProductId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isConflict());

        mvc.perform(patch("/api/orders/{id}/status", activeOrderId)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusBody("CONFIRMED")))
                .andExpect(status().isOk());
        assertProductAbsentFromFeed(activeProductId);
        mvc.perform(get("/api/products/{id}", activeProductId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingStatus").value("RESERVED"));

        mvc.perform(patch("/api/orders/{id}/status", activeOrderId)
                        .header("Authorization", bearer(buyerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusBody("COMPLETED")))
                .andExpect(status().isOk());
        assertProductAbsentFromFeed(activeProductId);
        mvc.perform(get("/api/products/{id}", activeProductId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingStatus").value("SOLD"));

        Set<AuditEventType> ownerEvents = auditEvents
                .findByActorEmailIgnoreCaseOrderByCreatedAtAsc(ownerEmail).stream()
                .map(event -> event.getEventType())
                .collect(java.util.stream.Collectors.toSet());
        org.assertj.core.api.Assertions.assertThat(ownerEvents).contains(
                AuditEventType.PRODUCT_DRAFT_CREATED,
                AuditEventType.PRODUCT_PUBLISHED,
                AuditEventType.PRODUCT_PAUSED,
                AuditEventType.PRODUCT_REPUBLISHED,
                AuditEventType.PRODUCT_ARCHIVED);
    }

    @Test
    void lifecycleAuditsContainStatusMetadataAndCorrelateProductWithOrderEvents() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String ownerEmail = "audit-lifecycle-owner-" + suffix + "@pado.test";
        String buyerEmail = "audit-lifecycle-buyer-" + suffix + "@pado.test";
        String password = "StrongPassword123!";
        long ownerId = extractLong(ID, registerAndVerify(mvc, ownerEmail, password));
        long buyerId = extractLong(ID, registerAndVerify(mvc, buyerEmail, password));
        String ownerToken = login(ownerEmail, password);
        String buyerToken = login(buyerEmail, password);

        String draftRequestId = "p003-draft-" + suffix;
        MvcResult draft = mvc.perform(post("/api/products/drafts")
                        .header("Authorization", bearer(ownerToken))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, draftRequestId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody("Audited draft " + suffix)))
                .andExpect(status().isCreated())
                .andReturn();
        long draftId = extractLong(ID, draft.getResponse().getContentAsString());
        AuditEvent draftAudit = singleAudit(draftRequestId, AuditEventType.PRODUCT_DRAFT_CREATED);
        assertProductAuditIdentity(draftAudit, draftId, ownerId, ownerEmail);
        assertThat(draftAudit.getMetadata())
                .containsEntry("listingStatus", "DRAFT")
                .containsEntry("moderationStatus", "APPROVED");

        assertOwnerTransition(ownerToken, draftId, suffix, "publish",
                AuditEventType.PRODUCT_PUBLISHED, "DRAFT", "PUBLISHED", "PUBLISH",
                ownerId, ownerEmail);
        assertOwnerTransition(ownerToken, draftId, suffix, "pause",
                AuditEventType.PRODUCT_PAUSED, "PUBLISHED", "PAUSED", "PAUSE",
                ownerId, ownerEmail);
        assertOwnerTransition(ownerToken, draftId, suffix, "republish",
                AuditEventType.PRODUCT_REPUBLISHED, "PAUSED", "PUBLISHED", "REPUBLISH",
                ownerId, ownerEmail);
        assertOwnerTransition(ownerToken, draftId, suffix, "archive",
                AuditEventType.PRODUCT_ARCHIVED, "PUBLISHED", "ARCHIVED", "ARCHIVE",
                ownerId, ownerEmail);

        long saleProductId = createPublishedProduct(ownerToken, "Audited sale " + suffix);
        long saleOrderId = createOrder(buyerToken, saleProductId);
        String reserveRequestId = "p003-reserve-" + suffix;
        updateOrderStatus(ownerToken, saleOrderId, "CONFIRMED", reserveRequestId);
        assertCorrelatedOrderTransition(reserveRequestId, AuditEventType.PRODUCT_RESERVED,
                AuditEventType.ORDER_CONFIRMED, saleProductId, saleOrderId,
                "PUBLISHED", "RESERVED", "RESERVE", ownerId, ownerEmail);

        String soldRequestId = "p003-sold-" + suffix;
        updateOrderStatus(buyerToken, saleOrderId, "COMPLETED", soldRequestId);
        assertCorrelatedOrderTransition(soldRequestId, AuditEventType.PRODUCT_SOLD,
                AuditEventType.ORDER_COMPLETED, saleProductId, saleOrderId,
                "RESERVED", "SOLD", "COMPLETE_SALE", buyerId, buyerEmail);

        long releasedProductId = createPublishedProduct(ownerToken, "Audited release " + suffix);
        long releasedOrderId = createOrder(buyerToken, releasedProductId);
        updateOrderStatus(ownerToken, releasedOrderId, "CONFIRMED", null);
        String releaseRequestId = "p003-release-" + suffix;
        updateOrderStatus(buyerToken, releasedOrderId, "CANCELLED", releaseRequestId);
        assertCorrelatedOrderTransition(releaseRequestId,
                AuditEventType.PRODUCT_RESERVATION_RELEASED,
                AuditEventType.ORDER_CANCELLED, releasedProductId, releasedOrderId,
                "RESERVED", "PUBLISHED", "RELEASE_RESERVATION", buyerId, buyerEmail);
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(authBody(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        return extract(TOKEN, result.getResponse().getContentAsString());
    }

    private String authBody(String email, String password) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private String productBody(String title) {
        return """
                {"title":"%s","brand":"Pado","category":"Jacket","size":"M",
                 "color":"Blue","condition":"Like new","price":320000,"originalPrice":900000,
                 "shippingFee":15000,"description":"Lifecycle integration product","reason":"Wardrobe cleanup",
                 "sellerLocation":"District 1, HCMC","latitude":10.77,"longitude":106.70,"sold":true,
                 "images":["https://example.test/lifecycle-product.jpg"],"deliveryOptions":["SHIP"]}
                """.formatted(title);
    }

    private String orderBody(long productId) {
        return """
                {"productId":%d,"deliveryType":"SHIP","buyerName":"Lifecycle Buyer",
                 "buyerPhone":"0908123456","deliveryAddress":"12 Le Loi, District 1"}
                """.formatted(productId);
    }

    private long createPublishedProduct(String ownerToken, String title) throws Exception {
        MvcResult result = mvc.perform(post("/api/products")
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody(title)))
                .andExpect(status().isCreated())
                .andReturn();
        return extractLong(ID, result.getResponse().getContentAsString());
    }

    private long createOrder(String buyerToken, long productId) throws Exception {
        MvcResult result = mvc.perform(post("/api/orders")
                        .header("Authorization", bearer(buyerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody(productId)))
                .andExpect(status().isCreated())
                .andReturn();
        return extractLong(ID, result.getResponse().getContentAsString());
    }

    private void updateOrderStatus(String token, long orderId, String target,
                                   String requestId) throws Exception {
        var request = patch("/api/orders/{id}/status", orderId)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(statusBody(target));
        if (requestId != null) request.header(AuditRequestFilter.REQUEST_ID_HEADER, requestId);
        mvc.perform(request).andExpect(status().isOk());
    }

    private void assertOwnerTransition(String ownerToken, long productId, String suffix,
                                       String command, AuditEventType eventType,
                                       String previousStatus, String newStatus, String transition,
                                       long ownerId, String ownerEmail) throws Exception {
        String requestId = "p003-" + command + "-" + suffix;
        mvc.perform(patch("/api/products/{id}/{command}", productId, command)
                        .header("Authorization", bearer(ownerToken))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, requestId))
                .andExpect(status().isOk());
        AuditEvent event = singleAudit(requestId, eventType);
        assertProductAuditIdentity(event, productId, ownerId, ownerEmail);
        assertThat(event.getMetadata())
                .containsEntry("previousStatus", previousStatus)
                .containsEntry("newStatus", newStatus)
                .containsEntry("transition", transition)
                .containsEntry("moderationStatus", "APPROVED");
    }

    private void assertCorrelatedOrderTransition(String requestId,
                                                 AuditEventType productEventType,
                                                 AuditEventType orderEventType,
                                                 long productId, long orderId,
                                                 String previousStatus, String newStatus,
                                                 String transition, long actorId,
                                                 String actorEmail) {
        List<AuditEvent> events = auditEvents.findByRequestIdOrderByIdAsc(requestId);
        AuditEventType ledgerEventType = switch (orderEventType) {
            case ORDER_CONFIRMED -> AuditEventType.FINANCIAL_TRANSACTION_PROCESSING;
            case ORDER_COMPLETED -> AuditEventType.FINANCIAL_TRANSACTION_SUCCEEDED;
            case ORDER_CANCELLED -> AuditEventType.FINANCIAL_TRANSACTION_CANCELLED;
            default -> throw new IllegalArgumentException("Unexpected order event");
        };
        assertThat(events).extracting(AuditEvent::getEventType)
                .containsExactlyInAnyOrder(productEventType, orderEventType, ledgerEventType);
        AuditEvent ledgerEvent = events.stream()
                .filter(event -> event.getEventType() == ledgerEventType).findFirst().orElseThrow();
        assertThat(ledgerEvent.getTargetType()).isEqualTo(AuditTargetType.FINANCIAL_TRANSACTION);
        assertThat(ledgerEvent.getActorUserId()).isEqualTo(actorId);
        assertThat(ledgerEvent.getMetadata()).containsEntry("transactionCode", "TX-ORD-" + orderId);

        AuditEvent productEvent = events.stream()
                .filter(event -> event.getEventType() == productEventType)
                .findFirst().orElseThrow();
        assertThat(productEvent.getSource()).isEqualTo(AuditSource.USER);
        assertThat(productEvent.getActorUserId()).isEqualTo(actorId);
        assertThat(productEvent.getActorEmail()).isEqualTo(actorEmail);
        assertThat(productEvent.getSubjectUserId()).isNotNull();
        assertThat(productEvent.getTargetType()).isEqualTo(AuditTargetType.PRODUCT);
        assertThat(productEvent.getTargetId()).isEqualTo(String.valueOf(productId));
        assertThat(productEvent.getMetadata())
                .containsEntry("previousStatus", previousStatus)
                .containsEntry("newStatus", newStatus)
                .containsEntry("transition", transition)
                .containsEntry("moderationStatus", "APPROVED");
        assertThat(((Number) productEvent.getMetadata().get("orderId")).longValue())
                .isEqualTo(orderId);

        AuditEvent orderEvent = events.stream()
                .filter(event -> event.getEventType() == orderEventType)
                .findFirst().orElseThrow();
        assertThat(orderEvent.getTargetType()).isEqualTo(AuditTargetType.ORDER);
        assertThat(orderEvent.getTargetId()).isEqualTo(String.valueOf(orderId));
        assertThat(((Number) orderEvent.getMetadata().get("productId")).longValue())
                .isEqualTo(productId);
    }

    private void assertProductAuditIdentity(AuditEvent event, long productId,
                                            long ownerId, String ownerEmail) {
        assertThat(event.getSource()).isEqualTo(AuditSource.USER);
        assertThat(event.getActorUserId()).isEqualTo(ownerId);
        assertThat(event.getSubjectUserId()).isEqualTo(ownerId);
        assertThat(event.getActorEmail()).isEqualTo(ownerEmail);
        assertThat(event.getTargetType()).isEqualTo(AuditTargetType.PRODUCT);
        assertThat(event.getTargetId()).isEqualTo(String.valueOf(productId));
    }

    private AuditEvent singleAudit(String requestId, AuditEventType eventType) {
        List<AuditEvent> matching = auditEvents.findByRequestIdOrderByIdAsc(requestId).stream()
                .filter(event -> event.getEventType() == eventType)
                .toList();
        assertThat(matching).hasSize(1);
        return matching.getFirst();
    }

    private String statusBody(String status) {
        return "{\"status\":\"" + status + "\"}";
    }

    private void assertProductPresentInFeed(long productId) throws Exception {
        mvc.perform(get("/api/products"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + productId + ")]").isNotEmpty());
    }

    private void assertProductAbsentFromFeed(long productId) throws Exception {
        mvc.perform(get("/api/products"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + productId + ")]").isEmpty());
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    private String extract(Pattern pattern, String body) {
        Matcher matcher = pattern.matcher(body);
        if (!matcher.find()) throw new AssertionError("Expected value not found in response: " + body);
        return matcher.group(1);
    }

    private long extractLong(Pattern pattern, String body) {
        return Long.parseLong(extract(pattern, body));
    }
}
