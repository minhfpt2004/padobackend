package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.oneforall.padobackend.AuthTestHelper.registerAndVerify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class OrderListingConcurrencyIntegrationTests {
    private static final Pattern TOKEN = Pattern.compile("\\\"accessToken\\\":\\\"([^\\\"]+)\\\"");
    private static final Pattern ID = Pattern.compile("\\\"id\\\":(\\d+)");

    @Autowired
    MockMvc mvc;

    @Autowired
    ProductRepository products;

    @Autowired
    OrderRepository orders;

    @Autowired
    AuditEventRepository auditEvents;

    @Test
    void concurrentConfirmationsSelectExactlyOneBuyerAndReserveProductOnce() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String sellerEmail = "race-seller-" + suffix + "@pado.test";
        String buyerAEmail = "race-buyer-a-" + suffix + "@pado.test";
        String buyerBEmail = "race-buyer-b-" + suffix + "@pado.test";
        String password = "StrongPassword123!";
        registerAndVerify(mvc, sellerEmail, password);
        registerAndVerify(mvc, buyerAEmail, password);
        registerAndVerify(mvc, buyerBEmail, password);
        String sellerToken = login(sellerEmail, password);
        String buyerAToken = login(buyerAEmail, password);
        String buyerBToken = login(buyerBEmail, password);

        long productId = createProduct(sellerToken, "Concurrent listing " + suffix);
        long orderAId = createOrder(buyerAToken, productId);
        long orderBId = createOrder(buyerBToken, productId);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = executor.submit(() ->
                    confirmConcurrently(orderAId, sellerToken, ready, start));
            Future<Integer> second = executor.submit(() ->
                    confirmConcurrently(orderBId, sellerToken, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            assertThat(List.of(
                    first.get(10, TimeUnit.SECONDS),
                    second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            executor.shutdownNow();
        }

        var orderA = orders.findById(orderAId).orElseThrow();
        var orderB = orders.findById(orderBId).orElseThrow();
        assertThat(List.of(orderA.getStatus(), orderB.getStatus()))
                .containsExactlyInAnyOrder(OrderStatus.CONFIRMED, OrderStatus.CANCELLED);
        var product = products.findById(productId).orElseThrow();
        assertThat(product.getListingStatus()).isEqualTo(ListingStatus.RESERVED);
        assertThat(product.isSold()).isTrue();

        long reservationAudits = auditEvents.findAll().stream()
                .filter(event -> event.getEventType() == AuditEventType.PRODUCT_RESERVED)
                .filter(event -> String.valueOf(productId).equals(event.getTargetId()))
                .count();
        assertThat(reservationAudits).isEqualTo(1);

        long confirmedOrderId = orderA.getStatus() == OrderStatus.CONFIRMED ? orderAId : orderBId;
        String confirmedBuyerToken = orderA.getStatus() == OrderStatus.CONFIRMED
                ? buyerAToken : buyerBToken;
        mvc.perform(patch("/api/orders/{id}/status", confirmedOrderId)
                        .header("Authorization", bearer(confirmedBuyerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusBody("COMPLETED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        assertThat(products.findById(productId).orElseThrow().getListingStatus())
                .isEqualTo(ListingStatus.SOLD);
    }

    private int confirmConcurrently(long orderId, String sellerToken,
                                    CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Concurrent confirmation start timed out");
        }
        return mvc.perform(patch("/api/orders/{id}/status", orderId)
                        .header("Authorization", bearer(sellerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusBody("CONFIRMED")))
                .andReturn().getResponse().getStatus();
    }

    private long createProduct(String sellerToken, String title) throws Exception {
        MvcResult result = mvc.perform(post("/api/products")
                        .header("Authorization", bearer(sellerToken))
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
                 "shippingFee":15000,"description":"Concurrent lifecycle product","reason":"Wardrobe cleanup",
                 "sellerLocation":"District 1, HCMC","images":["https://example.test/race.jpg"],
                 "deliveryOptions":["SHIP"]}
                """.formatted(title);
    }

    private String orderBody(long productId) {
        return """
                {"productId":%d,"deliveryType":"SHIP","buyerName":"Race Buyer",
                 "buyerPhone":"0908123456","deliveryAddress":"12 Le Loi, District 1"}
                """.formatted(productId);
    }

    private String statusBody(String status) {
        return "{\"status\":\"" + status + "\"}";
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
