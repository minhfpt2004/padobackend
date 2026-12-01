package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.entity.BillingCycle;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Pattern;

/** Fictional profiles for the November 2026 membership report. */
public final class MembershipSeedFixture {
    public static final String BATCH_ID = "membership-2026-11-v1";
    public static final String EMAIL_DOMAIN = "gmail.com";
    static final String PREVIOUS_EMAIL_DOMAIN = "hopthu.example";
    static final String LEGACY_EMAIL_DOMAIN = BATCH_ID + ".seed.pado.test";
    public static final ZoneId REPORT_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    public static final YearMonth REPORT_MONTH = YearMonth.of(2026, 11);
    public static final Instant REPORT_FROM = REPORT_MONTH.atDay(1).atStartOfDay(REPORT_ZONE).toInstant();
    public static final Instant REPORT_TO = REPORT_MONTH.plusMonths(1).atDay(1)
            .atStartOfDay(REPORT_ZONE).toInstant();
    public static final int EXPECTED_REVENUE_VND = 2_220_000;

    private static final long RANDOM_SEED = 2026_11_01L;
    private static final Pattern SEED_EMAIL = Pattern.compile("[a-z][a-z0-9]*(\\.[a-z0-9]+)*@" + Pattern.quote(EMAIL_DOMAIN));
    private static final String HCMC = "TP. Hồ Chí Minh";
    private static final String HANOI = "Hà Nội";
    private static final String DA_NANG = "Đà Nẵng";
    private static final String CAN_THO = "Cần Thơ";
    private static final String HAI_PHONG = "Hải Phòng";

    private MembershipSeedFixture() {}

    public enum Plan {
        BOOST(50, 9_000, 1, BillingCycle.PER_USE),
        PLUS(20, 39_000, 5, BillingCycle.MONTHLY),
        PRO(10, 99_000, 15, BillingCycle.MONTHLY);

        private final int expectedCount;
        private final int amountVnd;
        private final int boostQuota;
        private final BillingCycle billingCycle;

        Plan(int expectedCount, int amountVnd, int boostQuota, BillingCycle billingCycle) {
            this.expectedCount = expectedCount;
            this.amountVnd = amountVnd;
            this.boostQuota = boostQuota;
            this.billingCycle = billingCycle;
        }

        public int expectedCount() {
            return expectedCount;
        }

        public int amountVnd() {
            return amountVnd;
        }

        public int boostQuota() {
            return boostQuota;
        }

        public BillingCycle billingCycle() {
            return billingCycle;
        }
    }

    public record Scenario(String displayName, String email, String locationLabel, Plan plan,
                           Instant registeredAt, Instant paymentCreatedAt, Instant paidAt) {
        String previousEmail() {
            return email.substring(0, email.indexOf('@') + 1) + PREVIOUS_EMAIL_DOMAIN;
        }

        String legacyEmail() {
            return Normalizer.normalize(displayName, Normalizer.Form.NFD)
                    .replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                    .replace('đ', 'd').replace(' ', '.') + "@" + LEGACY_EMAIL_DOMAIN;
        }
    }

    public static List<Scenario> scenarios() {
        var random = new Random(RANDOM_SEED);
        var scenarios = new ArrayList<Scenario>();

        add(scenarios, random, Plan.BOOST, HCMC, """
                Nguyễn Mai Linh|mailinh.ng
                Trần Đức Khôi|khoi.tran92
                Lê Thảo Nguyên|thaonguyen.l
                Phạm Quốc Toàn|phamtoan95
                Võ Ngọc Bích|bichvo88
                Huỳnh Tấn Minh|minhtan.h
                Đặng Khánh Vy|khanhvy.d
                Bùi Gia Bảo|giabao.b
                Đỗ Thanh Trúc|thanhtruc.do
                Hồ Nhật Nam|nhatnam.h
                Ngô Yến Nhi|yennhi.ngo
                Phan Minh Quân|minhquan.phan
                Dương Mỹ Duyên|myduyen
                Trương Hoài An|antruong89
                Vũ Tuấn Kiệt|tuankiet.v
                Lý Anh Thư|anhthu.ly
                Nguyễn Hà Phương|haphuong.n
                Trần Sơn Tùng|tungtran92
                Lâm Quốc Huy|huy.lam
                Mai Phương Thảo|thaomai
                """);
        add(scenarios, random, Plan.BOOST, HANOI, """
                Nguyễn Thu Giang|thugiang.ng
                Trần Quang Hưng|hungquang88
                Vũ Minh Châu|minhchau.v
                Phạm Hải Đăng|haidang.p
                Hoàng Phương Anh|phuonganh.hoang
                Đinh Duy Khánh|khanhdinh97
                Nguyễn Bảo Ngọc|baongoc.ng
                Lê Đức Mạnh|ducmanh.le
                Dương Thùy Dương|duongthuy92
                Phùng Thành Đạt|datphung
                Đào Minh Tâm|minhtam.dao
                Cao Ngọc Lan|lan.cao
                """);
        add(scenarios, random, Plan.BOOST, DA_NANG, """
                Nguyễn Hoài Thương|hoaithuong.ng
                Phan Đức Duy|duyphan94
                Huỳnh Bảo Trân|baotran.h
                Lê Hải Triều|haitrieu.le
                Võ Thanh Hằng|hangvo83
                Trần Nguyên Khang|khang.tran
                Đặng Thảo My|thaomy.d
                """);
        add(scenarios, random, Plan.BOOST, CAN_THO, """
                Nguyễn Hồng Nhung|nhungnguyen89
                Lê Hoàng Phúc|hoangphuc.le
                Trần Ngọc Hân|ngochan.tran
                Võ Thanh Tùng|thanhtung.v
                Phạm Ngọc Diệp|dieppham
                Đoàn Tuấn Anh|tuananh.doan
                """);
        add(scenarios, random, Plan.BOOST, HAI_PHONG, """
                Vũ Ngọc Anh|ngocanh.vu
                Phạm Minh Hiếu|hieupm94
                Đỗ Thu Trang|trangdo
                Nguyễn Viết Long|vietlong.ng
                Bùi Hải Yến|haiyen.b
                """);

        add(scenarios, random, Plan.PLUS, HCMC, """
                Trần Gia Hân|giahan.tran
                Nguyễn Khánh Duy|duy.ng98
                Lê Minh Thư|minhthu.le
                Phạm Anh Khoa|khoapham91
                Võ Quỳnh Anh|quynhanh.vo
                Bùi Thanh Sơn|thanhson.b
                Huỳnh Tú Uyên|uyenht
                Đặng Quang Vinh|quangvinh.d
                """);
        add(scenarios, random, Plan.PLUS, HANOI, """
                Nguyễn Đức Anh|ducanh.ng
                Hoàng Mai Chi|maichi.h
                Vũ Hà My|hamy.v
                Đỗ Minh Đức|ducminh.do
                Trịnh Thùy Linh|linhtrinh96
                """);
        add(scenarios, random, Plan.PLUS, DA_NANG, """
                Lê Thị Như Quỳnh|nhuquynh.le
                Phan Minh Hoàng|hoangpm90
                Trần Thiên Kim|thienkim.tran
                """);
        add(scenarios, random, Plan.PLUS, CAN_THO, """
                Võ Hoàng Yến|hoangyen.vo
                Nguyễn Thành Nhân|nhan.ngt
                """);
        add(scenarios, random, Plan.PLUS, HAI_PHONG, """
                Đinh Bảo Anh|baoanh.dinh
                Vũ Quang Thắng|thangvu93
                """);

        add(scenarios, random, Plan.PRO, HCMC, """
                Nguyễn Ngọc Hà|ha.ngoc88
                Lê Thanh Bình|binhlt
                Phạm Ánh Nguyệt|anhnguyet.p
                Trần Hoàng Lâm|hoanglam.tran
                Huỳnh Khánh Hòa|khanhhoa.h
                """);
        add(scenarios, random, Plan.PRO, HANOI, """
                Hoàng Bích Ngọc|bichngoc.h
                Nguyễn Trung Kiên|kiennguyen91
                """);
        add(scenarios, random, Plan.PRO, DA_NANG, """
                Phan Thùy Vi|thuyvi.phan
                """);
        add(scenarios, random, Plan.PRO, CAN_THO, """
                Võ Nhật Tân|nhattan.v
                """);
        add(scenarios, random, Plan.PRO, HAI_PHONG, """
                Bùi Quỳnh Mai|quynhmai.b
                """);

        validate(scenarios);
        return List.copyOf(scenarios);
    }

    private static void add(List<Scenario> scenarios, Random random, Plan plan, String location, String identities) {
        for (String identity : identities.lines().toList()) {
            String[] parts = identity.split("\\|", 2);
            var checkoutDate = REPORT_MONTH.atDay(random.nextInt(4, REPORT_MONTH.lengthOfMonth() + 1));
            var registeredDate = checkoutDate.minusDays(random.nextInt(2, 21));
            Instant registeredAt = activityTime(registeredDate, random);
            Instant paymentCreatedAt = activityTime(checkoutDate, random);
            Instant paidAt = paymentCreatedAt.plus(Duration.ofMinutes(random.nextInt(2, 26)));
            scenarios.add(new Scenario(parts[0], parts[1] + "@" + EMAIL_DOMAIN, location, plan,
                    registeredAt, paymentCreatedAt, paidAt));
        }
    }

    private static Instant activityTime(LocalDate date, Random random) {
        // Weight the evening hours to vary activity without a uniform spread across the day.
        int hour = random.nextBoolean() ? random.nextInt(18, 23) : random.nextInt(8, 18);
        return date.atTime(LocalTime.of(hour, random.nextInt(60), random.nextInt(60)))
                .atZone(REPORT_ZONE).toInstant();
    }

    private static void validate(List<Scenario> scenarios) {
        var counts = new EnumMap<Plan, Integer>(Plan.class);
        var emails = new HashSet<String>();
        var names = new HashSet<String>();
        int revenue = 0;
        for (Scenario scenario : scenarios) {
            if (!emails.add(scenario.email()) || !names.add(scenario.displayName())
                    || scenario.displayName().isBlank() || scenario.displayName().length() > 100
                    || !SEED_EMAIL.matcher(scenario.email()).matches()) {
                throw new IllegalStateException("Invalid or duplicate seed profile: " + scenario.displayName());
            }
            Duration leadTime = Duration.between(scenario.registeredAt(), scenario.paymentCreatedAt());
            Duration confirmationDelay = Duration.between(scenario.paymentCreatedAt(), scenario.paidAt());
            if (leadTime.compareTo(Duration.ofDays(1)) < 0 || leadTime.compareTo(Duration.ofDays(21)) > 0
                    || confirmationDelay.compareTo(Duration.ofMinutes(2)) < 0
                    || confirmationDelay.compareTo(Duration.ofMinutes(25)) > 0
                    || scenario.paymentCreatedAt().isBefore(REPORT_FROM) || !scenario.paidAt().isBefore(REPORT_TO)
                    || (scenario.plan().billingCycle() == BillingCycle.MONTHLY
                        && !scenario.paidAt().plus(Duration.ofDays(30)).isAfter(REPORT_TO))) {
                throw new IllegalStateException("Invalid seed timestamps for " + scenario.email());
            }
            counts.merge(scenario.plan(), 1, Integer::sum);
            revenue += scenario.plan().amountVnd();
        }
        for (Plan plan : Plan.values()) {
            if (counts.getOrDefault(plan, 0) != plan.expectedCount()) {
                throw new IllegalStateException("Wrong seed quantity for " + plan);
            }
        }
        if (revenue != EXPECTED_REVENUE_VND) {
            throw new IllegalStateException("Wrong seed revenue: " + revenue);
        }
    }
}
