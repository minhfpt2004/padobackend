package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.entity.BillingCycle;
import com.oneforall.padobackend.seed.MembershipSeedFixture.Plan;
import com.oneforall.padobackend.seed.MembershipSeedFixture.Scenario;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.summingInt;
import static org.assertj.core.api.Assertions.assertThat;

class MembershipSeedFixtureTests {
    @Test
    void keepsTheRequiredCountsAndRevenuePerPlan() {
        List<Scenario> scenarios = MembershipSeedFixture.scenarios();
        assertThat(scenarios).hasSize(80);
        assertThat(scenarios.stream().collect(groupingBy(Scenario::plan, counting())))
                .containsExactlyInAnyOrderEntriesOf(Map.of(Plan.BOOST, 50L, Plan.PLUS, 20L, Plan.PRO, 10L));
        assertThat(scenarios.stream().collect(groupingBy(Scenario::plan, summingInt(row -> row.plan().amountVnd()))))
                .containsExactlyInAnyOrderEntriesOf(Map.of(Plan.BOOST, 450_000, Plan.PLUS, 780_000, Plan.PRO, 990_000));
        assertThat(scenarios.stream().mapToInt(row -> row.plan().amountVnd()).sum()).isEqualTo(2_220_000);
        assertThat(Plan.BOOST.billingCycle()).isEqualTo(BillingCycle.PER_USE);
        assertThat(Plan.PLUS.billingCycle()).isEqualTo(BillingCycle.MONTHLY);
        assertThat(Plan.PRO.billingCycle()).isEqualTo(BillingCycle.MONTHLY);
        assertThat(List.of(Plan.BOOST.boostQuota(), Plan.PLUS.boostQuota(), Plan.PRO.boostQuota()))
                .containsExactly(1, 5, 15);
    }

    @Test
    void usesTheCustomerCodesNamesUsernamesAndEmailsFromTheApprovedList() {
        List<Scenario> scenarios = MembershipSeedFixture.scenarios();

        assertThat(scenarios).extracting(Scenario::displayName)
                .allSatisfy(name -> assertThat(name).matches("[\\p{L}]+( [\\p{L}]+){2,}"));
        assertThat(scenarios).extracting(Scenario::customerCode).doesNotHaveDuplicates();
        assertThat(scenarios).extracting(Scenario::username).doesNotHaveDuplicates();
        assertThat(scenarios).extracting(Scenario::email).doesNotHaveDuplicates()
                .allSatisfy(email -> assertThat(email).endsWith("@gmail.com"));
        assertThat(scenarios.getFirst().customerCode()).isEqualTo("KH001");
        assertThat(scenarios.getFirst().displayName()).isEqualTo("Phạm Ngọc Anh");
        assertThat(scenarios.getFirst().username()).isEqualTo("ngocanhne");
        assertThat(scenarios.getFirst().email()).isEqualTo("bechanh.27@gmail.com");
        assertThat(scenarios.getFirst().currentEmail()).isEqualTo("mailinh.ng@gmail.com");
        assertThat(scenarios.getFirst().previousEmail()).isEqualTo("mailinh.ng@hopthu.example");
        assertThat(scenarios.getFirst().legacyEmail())
                .isEqualTo("nguyen.mai.linh@membership-2026-11-v1.seed.pado.test");
        assertThat(scenarios.get(62).username()).isEqualTo("cong long_05");
        assertThat(scenarios.getLast().customerCode()).isEqualTo("KH080");
        assertThat(scenarios.getLast().username()).isEqualTo("@nhattan.v");
        assertThat(scenarios.getLast().email()).isEqualTo("nhattan.v@gmail.com");
        assertThat(scenarios.stream().collect(groupingBy(Scenario::locationLabel, counting())))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "TP. Hồ Chí Minh", 33L, "Hà Nội", 19L, "Đà Nẵng", 11L, "Cần Thơ", 9L, "Hải Phòng", 8L));
    }

    @Test
    void producesStableTimelinesWithinTheReportingWindow() {
        List<Scenario> scenarios = MembershipSeedFixture.scenarios();
        assertThat(MembershipSeedFixture.scenarios()).isEqualTo(scenarios);

        Instant from = Instant.parse("2026-10-31T17:00:00Z");
        Instant to = Instant.parse("2026-11-30T17:00:00Z");
        assertThat(MembershipSeedFixture.REPORT_FROM).isEqualTo(from);
        assertThat(MembershipSeedFixture.REPORT_TO).isEqualTo(to);

        assertThat(scenarios.stream().map(row -> row.paidAt().atZone(MembershipSeedFixture.REPORT_ZONE)
                .toLocalDate()).distinct().count()).isGreaterThanOrEqualTo(20);
        assertThat(scenarios).allSatisfy(row -> {
            assertThat(Duration.between(row.registeredAt(), row.paymentCreatedAt()))
                    .isBetween(Duration.ofDays(1), Duration.ofDays(21));
            assertThat(Duration.between(row.paymentCreatedAt(), row.paidAt()))
                    .isBetween(Duration.ofMinutes(2), Duration.ofMinutes(25));
            assertThat(row.paymentCreatedAt()).isAfterOrEqualTo(from);
            assertThat(row.paidAt()).isBefore(to);
            if (row.plan().billingCycle() == BillingCycle.MONTHLY) {
                assertThat(row.paidAt().plus(Duration.ofDays(30))).isAfter(to);
            }
        });
    }
}
