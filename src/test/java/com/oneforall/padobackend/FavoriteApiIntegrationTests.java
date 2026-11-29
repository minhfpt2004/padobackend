package com.oneforall.padobackend;

import com.oneforall.padobackend.audit.AuditRequestFilter;
import com.oneforall.padobackend.entity.AuditEvent;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditSource;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.Favorite;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.FavoriteRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class FavoriteApiIntegrationTests {
    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    ProductRepository products;

    @Autowired
    FavoriteRepository favorites;

    @Autowired
    AuditEventRepository auditEvents;

    @Autowired
    JwtService jwtService;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void everyFavoriteEndpointRequiresAuthentication() throws Exception {
        mvc.perform(put("/api/favorites/{productId}", 1))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/favorites/{productId}", 1))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/favorites"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void addAndRemoveAreIdempotentAndEnforceFavoritePolicy() throws Exception {
        String suffix = suffix();
        User seller = saveUser("favorite-api-seller-" + suffix + "@pado.test");
        User buyer = saveUser("favorite-api-buyer-" + suffix + "@pado.test");
        Product product = saveProduct(seller, "Favorite API product", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        String buyerToken = token(buyer);

        mvc.perform(put("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(buyerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.productId").value(product.getId()))
                .andExpect(jsonPath("$.favoriteCount").value(1))
                .andExpect(jsonPath("$.favoritedByCurrentUser").value(true));
        mvc.perform(put("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(buyerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favoriteCount").value(1));
        assertThat(favorites.countByProductId(product.getId())).isEqualTo(1);

        mvc.perform(put("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(token(seller))))
                .andExpect(status().isConflict());

        assertCannotAddHiddenProduct(buyerToken, seller, ListingStatus.DRAFT,
                ProductModerationStatus.APPROVED, false);
        assertCannotAddHiddenProduct(buyerToken, seller, ListingStatus.PUBLISHED,
                ProductModerationStatus.REJECTED, false);
        assertCannotAddHiddenProduct(buyerToken, seller, ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, true);

        mvc.perform(delete("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(buyerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favoriteCount").value(0))
                .andExpect(jsonPath("$.favoritedByCurrentUser").value(false));
        mvc.perform(delete("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(buyerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favoriteCount").value(0));
        mvc.perform(delete("/api/favorites/{productId}", Long.MAX_VALUE)
                        .header("Authorization", bearer(buyerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favoriteCount").value(0));
    }

    @Test
    void listIsVisiblePaginatedStableAndKeepsHiddenRelationships() throws Exception {
        String suffix = suffix();
        User seller = saveUser("favorite-list-seller-" + suffix + "@pado.test");
        User buyer = saveUser("favorite-list-buyer-" + suffix + "@pado.test");
        String token = token(buyer);
        Product published = saveProduct(seller, "Published favorite", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        Product reserved = saveProduct(seller, "Reserved favorite", ListingStatus.RESERVED,
                ProductModerationStatus.APPROVED, false);
        Product sold = saveProduct(seller, "Sold favorite", ListingStatus.SOLD,
                ProductModerationStatus.APPROVED, false);
        Product hidden = saveProduct(seller, "Later hidden favorite", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);

        for (Product product : List.of(published, reserved, sold, hidden)) {
            mvc.perform(put("/api/favorites/{productId}", product.getId())
                            .header("Authorization", bearer(token)))
                    .andExpect(status().isOk());
        }
        Instant sameTimestamp = Instant.parse("2026-11-29T00:00:00Z");
        jdbc.update("update favorites set created_at = ? where user_id = ?",
                Timestamp.from(sameTimestamp), buyer.getId());
        hidden.setListingStatus(ListingStatus.PAUSED);
        products.saveAndFlush(hidden);

        mvc.perform(get("/api/favorites")
                        .param("page", "0")
                        .param("size", "2")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].product.id").value(sold.getId()))
                .andExpect(jsonPath("$.content[0].favoritedAt").exists())
                .andExpect(jsonPath("$.content[1].product.id").value(reserved.getId()))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(false));
        mvc.perform(get("/api/favorites")
                        .param("page", "1")
                        .param("size", "2")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].product.id").value(published.getId()))
                .andExpect(jsonPath("$.last").value(true));

        assertThat(favorites.existsByUserIdAndProductId(buyer.getId(), hidden.getId())).isTrue();
        mvc.perform(delete("/api/favorites/{productId}", hidden.getId())
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favoriteCount").value(0))
                .andExpect(jsonPath("$.favoritedByCurrentUser").value(false));
        assertThat(favorites.existsByUserIdAndProductId(buyer.getId(), hidden.getId())).isFalse();
        mvc.perform(get("/api/favorites").param("page", "-1")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/favorites").param("size", "0")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/favorites").param("size", "101")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void concurrentAddAndRemoveRequestsConvergeWithoutServerErrors() throws Exception {
        String suffix = suffix();
        User seller = saveUser("favorite-race-seller-" + suffix + "@pado.test");
        User buyer = saveUser("favorite-race-buyer-" + suffix + "@pado.test");
        Product product = saveProduct(seller, "Concurrent favorite", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        String token = token(buyer);

        assertThat(runConcurrentMutations(true, product.getId(), token))
                .containsExactlyInAnyOrder(HttpStatus.OK.value(), HttpStatus.OK.value());
        assertThat(favorites.countByProductId(product.getId())).isEqualTo(1);
        assertThat(favoriteAudits(buyer, product.getId(), AuditEventType.FAVORITE_ADDED)).hasSize(1);

        assertThat(runConcurrentMutations(false, product.getId(), token))
                .containsExactlyInAnyOrder(HttpStatus.OK.value(), HttpStatus.OK.value());
        assertThat(favorites.countByProductId(product.getId())).isZero();
        assertThat(favoriteAudits(buyer, product.getId(), AuditEventType.FAVORITE_REMOVED)).hasSize(1);
    }

    @Test
    void auditRecordsOnlyRealChangesWithFavoriteIdentityMetadataAndRequestId() throws Exception {
        String suffix = suffix();
        User seller = saveUser("favorite-audit-seller-" + suffix + "@pado.test");
        User buyer = saveUser("favorite-audit-buyer-" + suffix + "@pado.test");
        Product product = saveProduct(seller, "Audited favorite", ListingStatus.PUBLISHED,
                ProductModerationStatus.APPROVED, false);
        String token = token(buyer);
        String addRequestId = "favorite-add-" + suffix;

        mvc.perform(put("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(token))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, addRequestId))
                .andExpect(status().isOk());

        Favorite favorite = favorites.findByUserIdAndProductId(buyer.getId(), product.getId())
                .orElseThrow();
        AuditEvent added = singleAudit(addRequestId, AuditEventType.FAVORITE_ADDED);
        assertFavoriteAudit(added, favorite.getId(), product, buyer, 1L, "PUT");

        String duplicateAddRequestId = "favorite-add-duplicate-" + suffix;
        mvc.perform(put("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(token))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, duplicateAddRequestId))
                .andExpect(status().isOk());
        assertThat(auditEvents.findByRequestIdOrderByIdAsc(duplicateAddRequestId)).isEmpty();

        String removeRequestId = "favorite-remove-" + suffix;
        mvc.perform(delete("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(token))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, removeRequestId))
                .andExpect(status().isOk());
        AuditEvent removed = singleAudit(removeRequestId, AuditEventType.FAVORITE_REMOVED);
        assertFavoriteAudit(removed, favorite.getId(), product, buyer, 0L, "DELETE");

        String duplicateRemoveRequestId = "favorite-remove-duplicate-" + suffix;
        mvc.perform(delete("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(token))
                        .header(AuditRequestFilter.REQUEST_ID_HEADER, duplicateRemoveRequestId))
                .andExpect(status().isOk());
        assertThat(auditEvents.findByRequestIdOrderByIdAsc(duplicateRemoveRequestId)).isEmpty();
    }

    private List<AuditEvent> favoriteAudits(User actor, Long productId, AuditEventType type) {
        return auditEvents.findByActorEmailIgnoreCaseOrderByCreatedAtAsc(actor.getEmail()).stream()
                .filter(event -> event.getEventType() == type)
                .filter(event -> ((Number) event.getMetadata().get("productId")).longValue()
                        == productId)
                .toList();
    }

    private AuditEvent singleAudit(String requestId, AuditEventType type) {
        List<AuditEvent> matching = auditEvents.findByRequestIdOrderByIdAsc(requestId).stream()
                .filter(event -> event.getEventType() == type)
                .toList();
        assertThat(matching).hasSize(1);
        return matching.getFirst();
    }

    private void assertFavoriteAudit(AuditEvent event, Long favoriteId, Product product,
                                     User actor, long favoriteCountAfter, String httpMethod) {
        assertThat(event.getSource()).isEqualTo(AuditSource.USER);
        assertThat(event.getActorUserId()).isEqualTo(actor.getId());
        assertThat(event.getActorEmail()).isEqualToIgnoringCase(actor.getEmail());
        assertThat(event.getSubjectUserId()).isEqualTo(product.getOwner().getId());
        assertThat(event.getTargetType()).isEqualTo(AuditTargetType.FAVORITE);
        assertThat(event.getTargetId()).isEqualTo(String.valueOf(favoriteId));
        assertThat(((Number) event.getMetadata().get("productId")).longValue())
                .isEqualTo(product.getId());
        assertThat(((Number) event.getMetadata().get("ownerUserId")).longValue())
                .isEqualTo(product.getOwner().getId());
        assertThat(((Number) event.getMetadata().get("favoriteCountAfter")).longValue())
                .isEqualTo(favoriteCountAfter);
        assertThat(event.getMetadata())
                .containsEntry("httpMethod", httpMethod)
                .containsEntry("requestPath", "/api/favorites/" + product.getId())
                .doesNotContainKeys("title", "description", "token", "authorization");
    }

    private void assertCannotAddHiddenProduct(String token, User seller, ListingStatus listingStatus,
                                              ProductModerationStatus moderationStatus,
                                              boolean moderationHidden) throws Exception {
        Product product = saveProduct(seller, "Unavailable favorite " + suffix(), listingStatus,
                moderationStatus, moderationHidden);
        mvc.perform(put("/api/favorites/{productId}", product.getId())
                        .header("Authorization", bearer(token)))
                .andExpect(status().isNotFound());
    }

    private List<Integer> runConcurrentMutations(boolean add, Long productId, String token) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Integer> task = () -> {
            ready.countDown();
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Concurrent favorite requests did not become ready");
            }
            MockHttpServletRequestBuilder request = add
                    ? put("/api/favorites/{productId}", productId)
                    : delete("/api/favorites/{productId}", productId);
            return mvc.perform(request.header("Authorization", bearer(token)))
                    .andReturn().getResponse().getStatus();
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

    private User saveUser(String email) {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash("not-used-by-jwt-test");
        user.setRole(Role.USER);
        return users.saveAndFlush(user);
    }

    private Product saveProduct(User seller, String title, ListingStatus listingStatus,
                                ProductModerationStatus moderationStatus, boolean moderationHidden) {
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
        product.setDescription("Favorite API integration test");
        product.setReason("Declutter");
        product.setSellerLocation("District 1, HCMC");
        product.setListingStatus(listingStatus);
        product.setModerationStatus(moderationStatus);
        product.setModerationHidden(moderationHidden);
        product.setSold(listingStatus == ListingStatus.RESERVED || listingStatus == ListingStatus.SOLD);
        product.getImages().add("https://example.test/favorite-api-product.jpg");
        product.getDeliveryOptions().add(DeliveryType.MEETUP);
        return products.saveAndFlush(product);
    }

    private String token(User user) {
        return jwtService.generateToken(user);
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    private String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
