package com.oneforall.padobackend.config;

import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.TransactionNotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

@Component
@ConditionalOnProperty(name = "app.transaction.notifications.enabled", havingValue = "true", matchIfMissing = true)
public class MembershipReminderScheduler {
    private static final Logger log = LoggerFactory.getLogger(MembershipReminderScheduler.class);
    private final UserRepository users;
    private final TransactionNotificationService inbox;
    private final ApplicationAvailability availability;
    private final Clock clock;
    private final Duration lead;
    private final PageRequest batch;

    public MembershipReminderScheduler(UserRepository users, TransactionNotificationService inbox,
                                        ApplicationAvailability availability, Clock clock,
                                        @Value("${app.transaction.notifications.membership-reminder-days:3}") int leadDays,
                                        @Value("${app.transaction.notifications.batch-size:100}") int batchSize) {
        if (leadDays < 1) throw new IllegalArgumentException("Membership reminder must lead by at least a day");
        this.users = users;
        this.inbox = inbox;
        this.availability = availability;
        this.clock = clock;
        lead = Duration.ofDays(leadDays);
        batch = PageRequest.of(0, batchSize);
    }

    @Scheduled(fixedDelayString = "${app.transaction.notifications.membership-reminder-delay-ms:300000}")
    public void deliverReminders() {
        if (availability.getReadinessState() != ReadinessState.ACCEPTING_TRAFFIC) return;
        var now = clock.instant();
        var until = now.plus(lead);
        for (long userId : users.findMembershipReminderCandidates(now, until, batch)) {
            try {
                inbox.remindMembership(userId, now, until);
            } catch (RuntimeException failure) {
                log.warn("Could not deliver membership reminder for user {}", userId, failure);
            }
        }
    }
}
