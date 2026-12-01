package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.TransactionDeadline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

@Service
public class TransactionTimeoutService {
    private static final Logger log = LoggerFactory.getLogger(TransactionTimeoutService.class);
    private static final int READ_BATCH_SIZE = 100;
    static final List<TransactionStatus> ACTIVE = List.of(TransactionStatus.PENDING, TransactionStatus.PROCESSING);

    private final FinancialTransactionRepository transactions;
    private final OrderService orders;
    private final MembershipPaymentService payments;
    private final Clock clock;

    public TransactionTimeoutService(FinancialTransactionRepository transactions, OrderService orders,
                                     MembershipPaymentService payments, Clock clock) {
        this.transactions = transactions;
        this.orders = orders;
        this.payments = payments;
        this.clock = clock;
    }

    public Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    public BatchResult runBatch(Instant cutoff, int batchSize) {
        Objects.requireNonNull(cutoff, "Timeout cutoff is required");
        if (batchSize < 1) throw new IllegalArgumentException("Transaction timeout batch size must be positive");

        var page = PageRequest.of(0, batchSize);
        // Equality on status and ordering by deadline/ID match the existing PostgreSQL index.
        var candidates = ACTIVE.stream().flatMap(status -> transactions.findDue(status, cutoff, page).stream())
                .sorted(Comparator.comparing(TransactionDeadline::expiresAt).thenComparing(TransactionDeadline::id))
                .limit(batchSize).toList();
        int expired = 0;
        int failed = 0;
        for (TransactionDeadline candidate : candidates) {
            try {
                if (expire(candidate, cutoff)) expired++;
            } catch (RuntimeException exception) {
                failed++;
                log.warn("Transaction timeout failed for ledger id {}", candidate.id(), exception);
            }
        }
        return new BatchResult(candidates.size(), expired, failed);
    }

    boolean expire(TransactionDeadline candidate, Instant cutoff) {
        if (candidate.expiresAt() == null || candidate.expiresAt().isAfter(cutoff)) return false;
        // The same aggregate lock order is used by confirm, cancellation and moderation.
        return switch (candidate.referenceType()) {
            case ORDER -> orders.expire(candidate.referenceId(), cutoff);
            case MEMBERSHIP_PAYMENT -> payments.expire(candidate.referenceId(), cutoff);
        };
    }

    static boolean isDue(FinancialTransaction entry, Instant cutoff) {
        return ACTIVE.contains(entry.getStatus())
                && entry.getExpiresAt() != null && !entry.getExpiresAt().isAfter(cutoff);
    }

    void expireAllDue(Specification<FinancialTransaction> scope, Instant cutoff) {
        Long afterId = null;
        while (true) {
            final Long lastId = afterId;
            var filter = scope.and(overdue(cutoff));
            if (lastId != null) filter = filter.and((root, query, cb) -> cb.greaterThan(root.get("id"), lastId));
            var candidates = transactions.findBy(filter, query -> query
                    .sortBy(Sort.by("id"))
                    .slice(PageRequest.of(0, READ_BATCH_SIZE))).getContent();
            if (candidates.isEmpty()) return;
            candidates.forEach(entry -> expire(TransactionDeadline.from(entry), cutoff));
            if (candidates.size() < READ_BATCH_SIZE) return;
            afterId = candidates.getLast().getId();
        }
    }

    static Specification<FinancialTransaction> overdue(Instant cutoff) {
        return (root, query, cb) -> cb.and(root.get("status").in(ACTIVE),
                cb.lessThanOrEqualTo(root.get("expiresAt"), cutoff));
    }

    public record BatchResult(int candidates, int expired, int failed) {}
}
