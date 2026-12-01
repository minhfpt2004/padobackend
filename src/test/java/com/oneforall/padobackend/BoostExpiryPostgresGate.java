package com.oneforall.padobackend;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Explicit PostgreSQL release gate. Its name intentionally does not match Surefire's default
 * *Tests pattern; run it with: ./mvnw -Dtest=BoostExpiryPostgresGate test.
 */
@ActiveProfiles("postgres-gate")
class BoostExpiryPostgresGate extends BoostExpiryIntegrationTests {
    @Autowired
    DataSource dataSource;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void gateCannotAccidentallyRunAgainstH2() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("PostgreSQL");
        }
    }

    @Test
    @Transactional
    void expiryCandidateQueryUsesDedicatedIndexAtScale() {
        Long ownerId = saveUser("expiry-plan@pado.test", 0).getId();
        jdbc.update("""
                insert into products (
                    owner_id, title, brand, category, size, color, condition, price,
                    shipping_fee, description, seller_location, sold, listing_status,
                    moderation_hidden, moderation_status, boosted_until, created_at,
                    updated_at, status_changed_at, version
                )
                select ?, 'Plan product ' || series, 'PADO', 'Ao', 'M', 'Den', 'Tot',
                    100000, 0, 'PostgreSQL expiry plan gate', 'TP.HCM', false,
                    'PUBLISHED', false, 'APPROVED',
                    current_timestamp - ((series % 7200) * interval '1 second'),
                    current_timestamp - (series * interval '1 second'),
                    current_timestamp, current_timestamp, 0
                from generate_series(1, 10000) as series
                """, ownerId);
        jdbc.execute("analyze products");
        jdbc.execute("set local enable_seqscan = off");

        List<String> plan = jdbc.queryForList("""
                explain select id from products
                where boosted_until is not null
                  and boosted_until <= current_timestamp
                order by boosted_until asc, id asc
                limit 100
                """, String.class);

        assertThat(String.join("\n", plan)).contains("idx_products_boost_expiry");
    }
}
