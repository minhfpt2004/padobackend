package com.oneforall.padobackend.config;

import com.oneforall.padobackend.entity.AppSchemaMigration;
import com.oneforall.padobackend.entity.BillingCycle;
import com.oneforall.padobackend.entity.MembershipPlan;
import com.oneforall.padobackend.entity.MembershipPlanStatus;
import com.oneforall.padobackend.entity.PaymentStatus;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.MembershipPlanRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Component
@Order(0)
public class MembershipPlanInitializer implements ApplicationRunner {
    public static final String PRICING_VERSION = "MEMBERSHIP_CATALOG_PRICING_V1";

    private final MembershipPlanRepository plans;
    private final UserRepository users;
    private final MembershipPaymentRepository payments;
    private final AppSchemaMigrationRepository migrations;
    private final JdbcTemplate jdbc;

    public MembershipPlanInitializer(MembershipPlanRepository plans, UserRepository users,
                                     MembershipPaymentRepository payments, AppSchemaMigrationRepository migrations,
                                     JdbcTemplate jdbc) {
        this.plans = plans;
        this.users = users;
        this.payments = payments;
        this.migrations = migrations;
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        lockCatalogUpgrade();
        boolean refreshPricing = !migrations.existsById(PRICING_VERSION);
        if (refreshPricing) {
            plans.findById("BOOST").ifPresent(plan ->
                    payments.snapshotPendingBoostQuota("BOOST", PaymentStatus.PENDING, plan.getBoostQuota()));
        }

        ensure("FREE", "FREE", "Dành cho người mới bắt đầu dọn tủ", "0",
                "Miễn phí vĩnh viễn", "Đăng bán, chat, giao dịch và profile cá nhân",
                BillingCycle.LIFETIME, 0, null, false, List.of(
                        "Đăng bán đồ pass không giới hạn",
                        "Chat trực tiếp giữa người mua và người bán",
                        "Giao dịch trực tiếp hoặc giao hàng"), refreshPricing);
        ensure("PLUS", "PLUS", "Dành cho người thường xuyên pass đồ", "39000",
                "", "Ưu tiên hiển thị, 5 Boost/tháng và thống kê lượt xem",
                BillingCycle.MONTHLY, 5, "Phổ biến nhất", true, List.of(
                        "Tất cả quyền lợi của gói FREE",
                        "Ưu tiên hiển thị bài đăng",
                        "Tặng 5 lượt Boost khi kích hoạt",
                        "Thống kê lượt xem và lượt lưu"), refreshPricing);
        ensure("PRO", "PRO", "Dành cho shop secondhand và người bán chuyên nghiệp", "99000",
                "", "Ưu tiên cao nhất, 15 Boost và công cụ analytics",
                BillingCycle.MONTHLY, 15, "Dành cho Shop", false, List.of(
                        "Tất cả quyền lợi của gói PLUS",
                        "Ưu tiên hiển thị cao nhất",
                        "Tặng 15 lượt Boost khi kích hoạt",
                        "Huy hiệu PRO Seller và analytics"), refreshPricing);
        ensure("BOOST", "BOOST", "Đẩy bài đăng lên top ngay lập tức", "9000",
                "", "Cộng 1 lượt Boost vào tài khoản",
                BillingCycle.PER_USE, 1, null, false, List.of(
                        "Cộng 1 lượt Boost vào tài khoản",
                        "Mỗi lượt dùng để đẩy một bài trong 24 giờ"), refreshPricing);
        if (refreshPricing) {
            migrations.save(new AppSchemaMigration(PRICING_VERSION, Instant.now(),
                    "Apply membership prices and convert the Boost catalog entry to a single credit"));
        }

        MembershipPlan free = plans.findById("FREE").orElseThrow();
        users.findAll().stream().filter(user -> user.getMembershipPlan() == null).forEach(user -> {
            user.setMembershipPlan(free);
            users.save(user);
        });
    }

    private void ensure(String code, String name, String tagline, String price, String discount,
                        String summary, BillingCycle cycle, int boostQuota, String badge,
                        boolean highlight, List<String> features, boolean refreshPricing) {
        MembershipPlan existing = plans.findById(code).orElse(null);
        if (existing != null) {
            if (refreshPricing) {
                existing.setPrice(new BigDecimal(price));
                if (!"FREE".equals(code)) {
                    existing.setFirstMonthDiscount(discount);
                }
                if ("BOOST".equals(code)) {
                    existing.setTagline(tagline);
                    existing.setBenefitsSummary(summary);
                    existing.setBoostQuota(boostQuota);
                    existing.getFeatures().clear();
                    existing.getFeatures().addAll(features);
                }
            }
            return;
        }
        MembershipPlan plan = new MembershipPlan();
        plan.setCode(code);
        plan.setName(name);
        plan.setTagline(tagline);
        plan.setPrice(new BigDecimal(price));
        plan.setFirstMonthDiscount(discount);
        plan.setBenefitsSummary(summary);
        plan.setBillingCycle(cycle);
        plan.setBoostQuota(boostQuota);
        plan.setBadge(badge);
        plan.setHighlight(highlight);
        plan.setStatus(MembershipPlanStatus.ACTIVE);
        plan.getFeatures().addAll(features);
        plans.save(plan);
    }

    private void lockCatalogUpgrade() {
        String database = jdbc.execute((ConnectionCallback<String>) connection ->
                connection.getMetaData().getDatabaseProductName());
        if ("PostgreSQL".equalsIgnoreCase(database)) {
            jdbc.queryForObject("select pg_advisory_xact_lock(hashtext(?))",
                    (resultSet, rowNumber) -> Boolean.TRUE, PRICING_VERSION);
        }
    }
}
