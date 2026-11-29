package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.Favorite;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.FavoriteRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.UUID;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ProductFavoriteStateIntegrationTests {
    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    ProductRepository products;

    @Autowired
    FavoriteRepository favorites;

    @Autowired
    JwtService jwtService;

    @Test
    void everyProductResponseUsesTheCurrentFavoriteCountAndViewerState() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        User owner = saveUser("favorite-state-owner-" + suffix + "@pado.test");
        User viewerA = saveUser("favorite-state-a-" + suffix + "@pado.test");
        User viewerB = saveUser("favorite-state-b-" + suffix + "@pado.test");
        Product product = saveProduct(owner, "Favorite state product " + suffix);
        favorites.save(new Favorite(viewerA, product));
        favorites.saveAndFlush(new Favorite(viewerB, product));

        mvc.perform(get("/api/products/{id}", product.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favoriteCount").value(2))
                .andExpect(jsonPath("$.favoritedByCurrentUser").value(false));
        mvc.perform(get("/api/products/{id}", product.getId())
                        .header("Authorization", bearer(viewerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favoriteCount").value(2))
                .andExpect(jsonPath("$.favoritedByCurrentUser").value(true));
        mvc.perform(get("/api/products/{id}", product.getId())
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favoriteCount").value(2))
                .andExpect(jsonPath("$.favoritedByCurrentUser").value(false));

        mvc.perform(get("/api/products")
                        .header("Authorization", bearer(viewerB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + product.getId() + ")].favoriteCount")
                        .value(hasItem(2)))
                .andExpect(jsonPath("$[?(@.id == " + product.getId()
                        + ")].favoritedByCurrentUser").value(hasItem(true)));
        mvc.perform(get("/api/products/nearby")
                        .param("latitude", "10.775")
                        .param("longitude", "106.700")
                        .param("radiusKm", "5")
                        .header("Authorization", bearer(viewerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + product.getId() + ")].favoriteCount")
                        .value(hasItem(2)))
                .andExpect(jsonPath("$[?(@.id == " + product.getId()
                        + ")].favoritedByCurrentUser").value(hasItem(true)));
        mvc.perform(get("/api/products/mine")
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + product.getId() + ")].favoriteCount")
                        .value(hasItem(2)))
                .andExpect(jsonPath("$[?(@.id == " + product.getId()
                        + ")].favoritedByCurrentUser").value(hasItem(false)));
        mvc.perform(get("/api/favorites")
                        .header("Authorization", bearer(viewerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.product.id == " + product.getId()
                        + ")].product.favoriteCount").value(hasItem(2)))
                .andExpect(jsonPath("$.content[?(@.product.id == " + product.getId()
                        + ")].product.favoritedByCurrentUser").value(hasItem(true)));

        mvc.perform(patch("/api/products/{id}/pause", product.getId())
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingStatus").value("PAUSED"))
                .andExpect(jsonPath("$.favoriteCount").value(2))
                .andExpect(jsonPath("$.favoritedByCurrentUser").value(false));
    }

    private User saveUser(String email) {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash("not-used-by-jwt-test");
        user.setRole(Role.USER);
        return users.saveAndFlush(user);
    }

    private Product saveProduct(User owner, String title) {
        Product product = new Product();
        product.setOwner(owner);
        product.setTitle(title);
        product.setBrand("PADO");
        product.setCategory("Jacket");
        product.setSize("M");
        product.setColor("Blue");
        product.setCondition("Like new");
        product.setPrice(new BigDecimal("420000"));
        product.setOriginalPrice(new BigDecimal("1290000"));
        product.setShippingFee(new BigDecimal("30000"));
        product.setDescription("Product favorite viewer state integration test");
        product.setReason("Declutter");
        product.setSellerLocation("District 1, HCMC");
        product.setLatitude(10.775);
        product.setLongitude(106.700);
        product.setSold(false);
        product.getImages().add("https://example.test/favorite-state-product.jpg");
        product.getDeliveryOptions().add(DeliveryType.MEETUP);
        return products.saveAndFlush(product);
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }
}
