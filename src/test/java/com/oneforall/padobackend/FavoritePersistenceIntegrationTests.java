package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.Favorite;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.FavoriteRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.AdminService;
import com.oneforall.padobackend.service.ProductService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class FavoritePersistenceIntegrationTests {
    @Autowired
    FavoriteRepository favorites;

    @Autowired
    UserRepository users;

    @Autowired
    ProductRepository products;

    @Autowired
    ProductService productService;

    @Autowired
    AdminService adminService;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void schemaHasNamedUniqueConstraintForeignKeysAndIndexes() {
        List<String> constraints = jdbc.queryForList("""
                select constraint_name from information_schema.table_constraints
                where upper(table_name) = 'FAVORITES'
                """, String.class);
        List<String> indexes = jdbc.queryForList("""
                select index_name from information_schema.indexes
                where upper(table_name) = 'FAVORITES'
                """, String.class);

        assertThat(constraints).contains(
                "UK_FAVORITES_USER_PRODUCT",
                "FK_FAVORITES_USER",
                "FK_FAVORITES_PRODUCT");
        assertThat(indexes).contains(
                "IDX_FAVORITES_USER_CREATED",
                "IDX_FAVORITES_PRODUCT");
    }

    @Test
    void uniqueConstraintRejectsDuplicateUserProductPair() {
        User seller = saveUser("favorite-schema-seller@pado.test", Role.USER);
        User buyer = saveUser("favorite-schema-buyer@pado.test", Role.USER);
        Product product = products.save(product(seller, "Favorite unique product"));

        favorites.saveAndFlush(new Favorite(buyer, product));

        assertThatThrownBy(() -> favorites.saveAndFlush(new Favorite(buyer, product)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingProductRemovesEveryFavoriteBeforeProductDelete() {
        User seller = saveUser("favorite-product-owner@pado.test", Role.USER);
        User firstBuyer = saveUser("favorite-product-buyer-1@pado.test", Role.USER);
        User secondBuyer = saveUser("favorite-product-buyer-2@pado.test", Role.USER);
        Product product = products.save(product(seller, "Product cleanup favorite"));
        favorites.save(new Favorite(firstBuyer, product));
        favorites.save(new Favorite(secondBuyer, product));
        favorites.flush();

        productService.delete(product.getId(), seller.getEmail());

        assertThat(products.existsById(product.getId())).isFalse();
        assertThat(favorites.countByProductId(product.getId())).isZero();
    }

    @Test
    void deletingUserRemovesFavoritesTheyCreatedAndFavoritesOnTheirProducts() {
        User admin = saveUser("favorite-cleanup-admin@pado.test", Role.ADMIN);
        User target = saveUser("favorite-cleanup-target@pado.test", Role.USER);
        User other = saveUser("favorite-cleanup-other@pado.test", Role.USER);
        Product targetProduct = products.save(product(target, "Owned by deleted user"));
        Product otherProduct = products.save(product(other, "Favorited by deleted user"));
        Favorite receivedFavorite = favorites.save(new Favorite(other, targetProduct));
        Favorite createdFavorite = favorites.save(new Favorite(target, otherProduct));
        favorites.flush();

        adminService.deleteUser(target.getId(), admin.getEmail());

        assertThat(users.existsById(target.getId())).isFalse();
        assertThat(products.existsById(targetProduct.getId())).isFalse();
        assertThat(products.existsById(otherProduct.getId())).isTrue();
        assertThat(favorites.existsById(receivedFavorite.getId())).isFalse();
        assertThat(favorites.existsById(createdFavorite.getId())).isFalse();
    }

    private User saveUser(String email, Role role) {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash("not-used-in-this-test");
        user.setRole(role);
        return users.save(user);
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
        product.setDescription("Favorite persistence integration test");
        product.setReason("Declutter");
        product.setSellerLocation("District 1, HCMC");
        product.setSold(false);
        product.getImages().add("https://example.test/favorite-product.jpg");
        product.getDeliveryOptions().add(DeliveryType.MEETUP);
        return product;
    }
}
