package com.oneforall.padobackend.seed;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(40)
@ConditionalOnProperty(name = "app.membership-seed.enabled", havingValue = "true")
public class MembershipTransactionSeedInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(MembershipTransactionSeedInitializer.class);

    private final MembershipTransactionSeedService seed;
    private final String password;

    public MembershipTransactionSeedInitializer(MembershipTransactionSeedService seed,
                                                @Value("${app.membership-seed.password:}") String password) {
        this.seed = seed;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        var result = seed.seed(password);
        log.info("Membership seed {}: createdUsers={}, verifiedExistingUsers={}, createdPayments={}, "
                        + "createdTransactions={}, verifiedExistingPayments={}, simulatedRevenueVnd={}",
                MembershipSeedFixture.BATCH_ID, result.createdUsers(), result.existingUsers(),
                result.createdPayments(), result.createdPayments(), result.existingPayments(), result.revenueVnd());
    }
}
