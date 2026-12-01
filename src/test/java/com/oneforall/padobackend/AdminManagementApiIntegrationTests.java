package com.oneforall.padobackend;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.oneforall.padobackend.AuthTestHelper.registerAndVerify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AdminManagementApiIntegrationTests {
    private static final Pattern TOKEN = Pattern.compile("\\\"accessToken\\\":\\\"([^\\\"]+)\\\"");
    private static final Pattern ID = Pattern.compile("\\\"id\\\":(\\d+)");

    @Autowired
    MockMvc mvc;

    @Test
    void adminCanCreateAndManageUsersWhileOrdinaryUsersCannot() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String ordinaryEmail = "ordinary-admin-test-" + suffix + "@pado.test";
        String managedEmail = "managed-" + suffix + "@pado.test";
        String password = "StrongPassword123!";
        registerAndVerify(mvc, ordinaryEmail, password);
        String ordinaryToken = login(ordinaryEmail, password);
        String adminToken = login("admin@pado.test", "AdminTestPassword123!");
        mvc.perform(get("/api/auth/me").header("Authorization", bearer(ordinaryToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").doesNotExist());

        MvcResult created = mvc.perform(post("/api/admin/users")
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","role":"USER","displayName":"  Trần Gia Hân  ",
                                 "moderationStatus":"ACTIVE","moderationReason":null,
                                 "locationLabel":"TP.HCM","membershipPlanCode":"FREE"}
                                """.formatted(managedEmail, password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(managedEmail))
                .andExpect(jsonPath("$.displayName").value("Trần Gia Hân"))
                .andReturn();
        long userId = extractLong(ID, created.getResponse().getContentAsString());

        mvc.perform(patch("/api/admin/users/{id}", userId)
                        .header("Authorization", bearer(ordinaryToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moderationStatus\":\"SUSPENDED\",\"moderationReason\":\"test\"}"))
                .andExpect(status().isForbidden());

        mvc.perform(patch("/api/admin/users/{id}", userId)
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"moderationStatus":"WARNED","moderationReason":"Vi phạm thử nghiệm",
                                 "membershipPlanCode":"PLUS"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.moderationStatus").value("WARNED"))
                .andExpect(jsonPath("$.membershipPlanCode").value("PLUS"))
                .andExpect(jsonPath("$.displayName").value("Trần Gia Hân"));

        mvc.perform(patch("/api/admin/users/{id}", userId)
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Trần Hân\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Trần Hân"));
    }

    @Test
    void adminCanListAllProductsAndUpdateLifecycleAndModeration() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String ownerEmail = "product-admin-test-" + suffix + "@pado.test";
        String password = "StrongPassword123!";
        registerAndVerify(mvc, ownerEmail, password);
        String ownerToken = login(ownerEmail, password);
        String adminToken = login("admin@pado.test", "AdminTestPassword123!");

        MvcResult created = mvc.perform(post("/api/products")
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody("Admin managed " + suffix)))
                .andExpect(status().isCreated())
                .andReturn();
        long productId = extractLong(ID, created.getResponse().getContentAsString());

        mvc.perform(get("/api/admin/products").header("Authorization", bearer(ownerToken)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/products").header("Authorization", bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == %s)]".formatted(productId)).exists());

        mvc.perform(patch("/api/admin/products/{id}", productId)
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"listingStatus":"PAUSED","moderationStatus":"REJECTED",
                                 "moderationReason":"Nội dung không phù hợp"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingStatus").value("PAUSED"))
                .andExpect(jsonPath("$.moderationStatus").value("REJECTED"));

        mvc.perform(get("/api/products/{id}", productId)).andExpect(status().isNotFound());

        mvc.perform(patch("/api/admin/products/{id}", productId)
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"listingStatus":"PUBLISHED","moderationStatus":"APPROVED",
                                 "moderationReason":null}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingStatus").value("PUBLISHED"))
                .andExpect(jsonPath("$.moderationStatus").value("APPROVED"));

        mvc.perform(patch("/api/admin/products/{id}", productId)
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"listingStatus\":\"PUBLISHED\",\"moderationStatus\":\"APPROVED\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/transaction-notifications").header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(2))
                .andExpect(jsonPath("$.notifications.content[0].kind").value("PRODUCT_APPROVED"))
                .andExpect(jsonPath("$.notifications.content[0].activity.targetId").value(productId))
                .andExpect(jsonPath("$.notifications.content[1].kind").value("PRODUCT_REJECTED"));
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        Matcher matcher = TOKEN.matcher(result.getResponse().getContentAsString());
        if (!matcher.find()) throw new AssertionError("Token not found");
        return matcher.group(1);
    }

    private String productBody(String title) {
        return """
                {"title":"%s","brand":"PADO","category":"Áo","size":"M","color":"Xanh",
                 "condition":"Như mới","price":200000,"shippingFee":0,"description":"Test admin",
                 "sellerLocation":"TP.HCM","images":["https://example.test/admin.jpg"],
                 "deliveryOptions":["MEETUP"]}
                """.formatted(title);
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    private long extractLong(Pattern pattern, String body) {
        Matcher matcher = pattern.matcher(body);
        if (!matcher.find()) throw new AssertionError("ID not found in " + body);
        return Long.parseLong(matcher.group(1));
    }
}
