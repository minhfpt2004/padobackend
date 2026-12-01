package com.oneforall.padobackend.seed;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class MembershipSeedTargetTests {
    @Test
    void runnerIsDisabledByDefault() {
        new ApplicationContextRunner().withUserConfiguration(MembershipTransactionSeedInitializer.class)
                .run(context -> assertThat(context).doesNotHaveBean(MembershipTransactionSeedInitializer.class));
    }

    @Test
    void seedGuardRejectsProductionEvenWithTheDemoProfile() {
        var jdbc = mock(JdbcTemplate.class);
        var environment = new MockEnvironment();
        environment.setActiveProfiles("demo", "prod");
        var seed = new MembershipAccountSeedService(environment, jdbc, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> seed.prepareAccounts("DemoFixture!123"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("requires a local or demo profile");
        verifyNoInteractions(jdbc);
    }

    @Test
    void databaseTargetMustBeLoopbackOrInMemory() {
        assertThat(MembershipAccountSeedService.isLocalDatabase("jdbc:h2:mem:seed")).isTrue();
        assertThat(MembershipAccountSeedService.isLocalDatabase("jdbc:postgresql://localhost:5434/pado")).isTrue();
        assertThat(MembershipAccountSeedService.isLocalDatabase("jdbc:postgresql://[::1]/pado")).isTrue();
        assertThat(MembershipAccountSeedService.isLocalDatabase("jdbc:postgresql://remote.example/pado")).isFalse();
        assertThat(MembershipAccountSeedService.isLocalDatabase("jdbc:postgresql://localhost,remote.example/pado")).isFalse();
        assertThat(MembershipAccountSeedService.isLocalDatabase("jdbc:h2:tcp://localhost/mem:seed")).isFalse();
    }
}
