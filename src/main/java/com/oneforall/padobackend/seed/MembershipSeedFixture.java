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
    private static final Pattern SEED_EMAIL = Pattern.compile("[a-z][a-z0-9._-]*@" + Pattern.quote(EMAIL_DOMAIN));
    private static final Pattern CUSTOMER_CODE = Pattern.compile("KH\\d{3}");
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

    public record Scenario(String customerCode, String displayName, String username, String email,
                           String sourceDisplayName, String sourceEmailHandle,
                           String locationLabel, Plan plan,
                           Instant registeredAt, Instant paymentCreatedAt, Instant paidAt) {
        String currentEmail() {
            return sourceEmailHandle + "@" + EMAIL_DOMAIN;
        }

        String previousEmail() {
            return sourceEmailHandle + "@" + PREVIOUS_EMAIL_DOMAIN;
        }

        String legacyEmail() {
            return Normalizer.normalize(sourceDisplayName, Normalizer.Form.NFD)
                    .replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                    .replace('đ', 'd').replace(' ', '.') + "@" + LEGACY_EMAIL_DOMAIN;
        }
    }

    public static List<Scenario> scenarios() {
        var random = new Random(RANDOM_SEED);
        var scenarios = new ArrayList<Scenario>();

        add(scenarios, random, Plan.BOOST, HCMC, """
                Phạm Ngọc Anh|bechanh.27@gmail.com|Nguyễn Mai Linh|mailinh.ng|ngocanhne|KH001
                Đỗ Phương Hân|phuonghan_2002@gmail.com|Trần Đức Khôi|khoi.tran92|phuonghan_2002|KH002
                Bùi Anh Giang|giangday.08@gmail.com|Lê Thảo Nguyên|thaonguyen.l|anhgiang.bui|KH003
                Phạm Ngọc Trâm|tramngoc.pham@gmail.com|Phạm Quốc Toàn|phamtoan95|tramngoc_98|KH004
                Trương Kim Châu|kimchau.truong@gmail.com|Võ Ngọc Bích|bichvo88|trongchau090919|KH005
                Đinh Công Long|longtime.05@gmail.com|Huỳnh Tấn Minh|minhtan.h|cong.long97|KH006
                Trần Gia Anh|giaanh_2004@gmail.com|Đặng Khánh Vy|khanhvy.d|giaanh_2004|KH007
                Lê Hoàng Hải|lelelele.vn@gmail.com|Bùi Gia Bảo|giabao.b|hoanghai.le|KH008
                Bùi Anh Nam|namnoon.01@gmail.com|Đỗ Thanh Trúc|thanhtruc.do|anhnam_2001|KH009
                Tạ Yến Anh|yenanh.ta@gmail.com|Hồ Nhật Nam|nhatnam.h|yenanh.ta|KH010
                Trương Kim Hải|kimhai.sg@gmail.com|Ngô Yến Nhi|yennhi.ngo|kimhai_1999|KH011
                Trương Kim Long|kimlong.tr@gmail.com|Phan Minh Quân|minhquan.phan|kimlong.tr|KH012
                Bùi Anh Mai|anhmai.kiengiang@gmail.com|Dương Mỹ Duyên|myduyen|anhmai_03|KH013
                Đinh Công Hiếu|hieudinh.gamminn@gmail.com|Trương Hoài An|antruong89|hieudinh.02|KH014
                Nguyễn Minh Yến|minhyennnen@gmail.com|Vũ Tuấn Kiệt|tuankiet.v|minhyen_neyen|KH015
                Võ Thanh Tú|thanhtu.vo@gmail.com|Lý Anh Thư|anhthu.ly|thanhtu.vo|KH016
                Mai Đức Huy|duchuy.8989@gmail.com|Nguyễn Hà Phương|haphuong.n|duchuy_98|KH017
                Đỗ Phương Giang|phuonggiang_21@gmail.com|Trần Sơn Tùng|tungtran92|phuonggiang_21|KH018
                Đặng Khánh Yến|khanhyen.d@gmail.com|Lâm Quốc Huy|huy.lam|khanhyen.d|KH019
                Ngô Bảo Dũng|baodung_2002@gmail.com|Mai Phương Thảo|thaomai|baodung_2002|KH020
                """);
        add(scenarios, random, Plan.BOOST, HANOI, """
                Lê Hoàng Linh|hoanglinh.le@gmail.com|Nguyễn Thu Giang|thugiang.ng|linh.little|KH021
                Phạm Ngọc Khang|ngockhang_04@gmail.com|Trần Quang Hưng|hungquang88|khang.cool|KH022
                Dương Tuấn Quân|quanquan.09@gmail.com|Vũ Minh Châu|minhchau.v|tuanquan.duong|KH023
                Đỗ Phương Thảo|phuongthao_99@gmail.com|Phạm Hải Đăng|haidang.p|phuongthao_99|KH024
                Trần Gia Vy|vyvui.04@gmail.com|Hoàng Phương Anh|phuonganh.hoang|giavy.tran|KH025
                Cao Thùy Nhi|thuynhi_2003@gmail.com|Đinh Duy Khánh|khanhdinh97|thuynhi_2003|KH026
                Phạm Ngọc Phương|ngocphuong.p@gmail.com|Nguyễn Bảo Ngọc|baongoc.ng|ngocphuong.p|KH027
                Lý Mỹ Châu|mychau_2001@gmail.com|Lê Đức Mạnh|ducmanh.le|aiuyem0909|KH028
                Trương Kim Hoàng|kimhoang_97@gmail.com|Dương Thùy Dương|duongthuy92|kimhoang_97|KH029
                Tạ Yến My|yenmy.ta@gmail.com|Phùng Thành Đạt|datphung|yenmy.ta|KH030
                Dương Tuấn Phúc|tuanphuc_02@gmail.com|Đào Minh Tâm|minhtam.dao|tuanphuc_02|KH031
                Đặng Khánh Tú|khanhtu.dang@gmail.com|Cao Ngọc Lan|lan.cao|khanhtu.dang|KH032
                """);
        add(scenarios, random, Plan.BOOST, DA_NANG, """
                Lê Hoàng Bình|hoangbinh_98@gmail.com|Nguyễn Hoài Thương|hoaithuong.ng|binh.an|KH033
                Bùi Anh Yến|anh.yen_2000@gmail.com|Phan Đức Duy|duyphan94|yen.bee|KH034
                Hồ Nhật Châu|chauchau.day@gmail.com|Huỳnh Bảo Trân|baotran.h|nhatchau.ho|KH035
                Bùi Anh Khôi|anhkhoi_2004@gmail.com|Lê Hải Triều|haitrieu.le|anhkhoi_2004|KH036
                Phạm Ngọc Linh|ngoclinh_99@gmail.com|Võ Thanh Hằng|hangvo83|ngoclinh_99|KH037
                Đỗ Phương Mai|phuongmai.do@gmail.com|Trần Nguyên Khang|khang.tran|phuongmai.do|KH038
                Dương Tuấn Hà|tuanha_2001@gmail.com|Đặng Thảo My|thaomy.d|tuanha_2001|KH039
                """);
        add(scenarios, random, Plan.BOOST, CAN_THO, """
                Dương Tuấn Khang|chamcham.09@gmail.com|Nguyễn Hồng Nhung|nhungnguyen89|tuankhang_97|KH040
                Đặng Khánh Trâm|tutiny.03@gmail.com|Lê Hoàng Phúc|hoangphuc.le|khanhtram.d|KH041
                Đỗ Phương Tú|quancoffee.18@gmail.com|Trần Ngọc Hân|ngochan.tran|phuongtu_03|KH042
                Lê Hoàng Quân|niniboo.02@gmail.com|Võ Thanh Tùng|thanhtung.v|hoangquan.le|KH043
                Võ Thanh Nhi|hahappy.08@gmail.com|Phạm Ngọc Diệp|dieppham|thanhnhi_2002|KH044
                Bùi Anh Hà|anhha.bui@gmail.com|Đoàn Tuấn Anh|tuananh.doan|anhha.bui|KH045
                """);
        add(scenarios, random, Plan.BOOST, HAI_PHONG, """
                Cao Thùy Linh|thuylinh_98@gmail.com|Vũ Ngọc Anh|ngocanh.vu|thuylinh_98|KH046
                Đỗ Phương Phương|phuongdo.angia@gmail.com|Phạm Minh Hiếu|hieupm94|phuongdo_2000|KH047
                Trương Kim Hân|kimhan.truong@gmail.com|Đỗ Thu Trang|trangdo|kimhan.truong|KH048
                Ngô Bảo Thịnh|baothinh_01@gmail.com|Nguyễn Viết Long|vietlong.ng|baothinh_01|KH049
                Trần Gia Hân|giahan.tran@gmail.com|Bùi Hải Yến|haiyen.b|giahan.tran|KH050
                """);

        add(scenarios, random, Plan.PLUS, HCMC, """
                Trần Gia Thảo|giathao_2003@gmail.com|Trần Gia Hân|giahan.tran|giathao_2003|KH051
                Ngô Bảo Linh|baolinh.ngo@gmail.com|Nguyễn Khánh Duy|duy.ng98|baobao.linh|KH052
                Đỗ Phương Châu|phuongchau_99@gmail.com|Lê Minh Thư|minhthu.le|phuongchau_99|KH053
                Đặng Khánh Phương|khanhphuong_02@gmail.com|Phạm Anh Khoa|khoapham91|khanhphuong_02|KH054
                Đinh Công My|congmy.dinh@gmail.com|Võ Quỳnh Anh|quynhanh.vo|congmy.dinh|KH055
                Ngô Bảo Hải|baohai_2000@gmail.com|Bùi Thanh Sơn|thanhson.b|baohai_2000|KH056
                Phan Quang Linh|quanglinh.phan@gmail.com|Huỳnh Tú Uyên|uyenht|quanglinh.phan|KH057
                Cao Thùy Giang|thuygiang_98@gmail.com|Đặng Quang Vinh|quangvinh.d|thuygiang_98|KH058
                """);
        add(scenarios, random, Plan.PLUS, HANOI, """
                Đỗ Phương Giang|phuonggiang_25@gmail.com|Nguyễn Đức Anh|ducanh.ng|phuonggiang_25|KH059
                Bùi Anh Vy|anhvy.bui@gmail.com|Hoàng Mai Chi|maichi.h|anhvy.bui|KH060
                Trương Kim Nhi|kimnhi_2004@gmail.com|Vũ Hà My|hamy.v|kimnhi_2004|KH061
                Đỗ Phương Vy|phuongvy.do@gmail.com|Đỗ Minh Đức|ducminh.do|phuongvy.do|KH062
                Đinh Công Long|cong.long_05@gmail.com|Trịnh Thùy Linh|linhtrinh96|cong long_05|KH063
                """);
        add(scenarios, random, Plan.PLUS, DA_NANG, """
                Đinh Công Linh|conglinh_2001@gmail.com|Lê Thị Như Quỳnh|nhuquynh.le|conglinh_2001|KH064
                Dương Tuấn Hân|tuanhan.duong@gmail.com|Phan Minh Hoàng|hoangpm90|tuanhan.duong|KH065
                Huỳnh Quốc Nam|quocnam_99@gmail.com|Trần Thiên Kim|thienkim.tran|quocnam_99|KH066
                """);
        add(scenarios, random, Plan.PLUS, CAN_THO, """
                Phan Quang Châu|quangchau.phan@gmail.com|Võ Hoàng Yến|hoangyen.vo|quangchau.phan|KH067
                Trần Gia Khôi|giakhoi_2003@gmail.com|Nguyễn Thành Nhân|nhan.ngt|khoigia123|KH068
                """);
        add(scenarios, random, Plan.PLUS, HAI_PHONG, """
                Phạm Ngọc Giang|giangbee.98@gmail.com|Đinh Bảo Anh|baoanh.dinh|ngocgiang_98|KH069
                Võ Thanh Thảo|thanhthao.vo@gmail.com|Vũ Quang Thắng|thangvu93|thanhthao.vo|KH070
                """);

        add(scenarios, random, Plan.PRO, HCMC, """
                Mai Đức Quân|ducquan_2002@gmail.com|Nguyễn Ngọc Hà|ha.ngoc88|ducquan_2002|KH071
                Lê Hoàng Linh|linh.lovely26@gmail.com|Lê Thanh Bình|binhlt|hoanglinh_26|KH072
                Lý Mỹ Quân|quanmochi.01@gmail.com|Phạm Ánh Nguyệt|anhnguyet.p|myquan.ly|KH073
                Cao Thùy Nam|namchill.00@gmail.com|Trần Hoàng Lâm|hoanglam.tran|thuynam6666|KH074
                Đỗ Phương Nhi|nhinini.04@gmail.com|Huỳnh Khánh Hòa|khanhhoa.h|phuongnhi343|KH075
                """);
        add(scenarios, random, Plan.PRO, HANOI, """
                Nguyễn Minh Trâm|tramlatte.08@gmail.com|Hoàng Bích Ngọc|bichngoc.h|minhtram.nguyen|KH076
                Phạm Ngọc Trâm|ngoctram_2001@gmail.com|Nguyễn Trung Kiên|kiennguyen91|ngoctram_2001|KH077
                """);
        add(scenarios, random, Plan.PRO, DA_NANG, """
                Trương Kim Yến|kimyen.truong@gmail.com|Phan Thùy Vi|thuyvi.phan|kimyen.truong|KH078
                """);
        add(scenarios, random, Plan.PRO, CAN_THO, """
                Đỗ Phương Yến|littleyen.99@gmail.com|Võ Nhật Tân|nhattan.v|thoxinhiu2222|KH079
                """);
        add(scenarios, random, Plan.PRO, HAI_PHONG, """
                Võ Nhật Tân|nhattan.v@gmail.com|Bùi Quỳnh Mai|quynhmai.b|@nhattan.v|KH080
                """);

        validate(scenarios);
        return List.copyOf(scenarios);
    }

    private static void add(List<Scenario> scenarios, Random random, Plan plan, String location, String identities) {
        for (String identity : identities.lines().toList()) {
            String[] parts = identity.split("\\|", -1);
            if (parts.length != 6) throw new IllegalStateException("Invalid seed identity: " + identity);
            var checkoutDate = REPORT_MONTH.atDay(random.nextInt(4, REPORT_MONTH.lengthOfMonth() + 1));
            var registeredDate = checkoutDate.minusDays(random.nextInt(2, 21));
            Instant registeredAt = activityTime(registeredDate, random);
            Instant paymentCreatedAt = activityTime(checkoutDate, random);
            Instant paidAt = paymentCreatedAt.plus(Duration.ofMinutes(random.nextInt(2, 26)));
            scenarios.add(new Scenario(parts[5], parts[0], parts[4], parts[1], parts[2], parts[3],
                    location, plan, registeredAt, paymentCreatedAt, paidAt));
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
        var sourceEmails = new HashSet<String>();
        var usernames = new HashSet<String>();
        var customerCodes = new HashSet<String>();
        int revenue = 0;
        for (Scenario scenario : scenarios) {
            if (!emails.add(scenario.email()) || !sourceEmails.add(scenario.currentEmail())
                    || !usernames.add(scenario.username()) || !customerCodes.add(scenario.customerCode())
                    || scenario.displayName().isBlank() || scenario.displayName().length() > 100
                    || scenario.username().isBlank() || scenario.username().length() > 100
                    || !CUSTOMER_CODE.matcher(scenario.customerCode()).matches()
                    || !SEED_EMAIL.matcher(scenario.email()).matches()
                    || !SEED_EMAIL.matcher(scenario.currentEmail()).matches()) {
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
