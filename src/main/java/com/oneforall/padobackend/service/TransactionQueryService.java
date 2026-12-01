package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.TransactionEventResponse;
import com.oneforall.padobackend.dto.TransactionListQuery;
import com.oneforall.padobackend.dto.TransactionPageResponse;
import com.oneforall.padobackend.dto.TransactionResponse;
import com.oneforall.padobackend.dto.TransactionSummaryResponse;
import com.oneforall.padobackend.dto.TransactionSummaryResponse.RevenuePoint;
import com.oneforall.padobackend.dto.TransactionSummaryResponse.TrendGranularity;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.MembershipPayment;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.entity.TransactionType;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ForbiddenException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.TransactionEventRepository;
import com.oneforall.padobackend.repository.TransactionDeadline;
import com.oneforall.padobackend.repository.UserRepository;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
public class TransactionQueryService {
    private final FinancialTransactionRepository transactions;
    private final TransactionEventRepository events;
    private final MembershipPaymentRepository payments;
    private final UserRepository users;
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTimeoutService timeouts;

    public TransactionQueryService(FinancialTransactionRepository transactions, TransactionEventRepository events,
                                   MembershipPaymentRepository payments, UserRepository users,
                                   NamedParameterJdbcTemplate jdbc, TransactionTimeoutService timeouts) {
        this.transactions = transactions;
        this.events = events;
        this.payments = payments;
        this.users = users;
        this.jdbc = jdbc;
        this.timeouts = timeouts;
    }

    public TransactionPageResponse<TransactionResponse> purchases(String email, TransactionListQuery parameters) {
        return list(parameters, purchaser(requireUser(email).getId()), false);
    }

    public TransactionPageResponse<TransactionResponse> sales(String email, TransactionListQuery parameters) {
        return list(parameters, seller(requireUser(email).getId()), false);
    }

    public TransactionResponse participantDetail(String email, long id) {
        return TransactionResponse.from(participantEntry(email, id), null);
    }

    public TransactionPageResponse<TransactionEventResponse> participantEvents(String email, long id, int page, int size) {
        return timeline(participantEntry(email, id).getId(), page, size, false);
    }

    public TransactionPageResponse<TransactionResponse> adminList(String email, TransactionListQuery parameters) {
        requireAdmin(email);
        return list(parameters, Specification.unrestricted(), true);
    }

    public TransactionResponse adminDetail(String email, long id) {
        requireAdmin(email);
        FinancialTransaction entry = refreshExpired(() -> requireEntry(id));
        String transferCode = entry.getReferenceType() == TransactionReferenceType.MEMBERSHIP_PAYMENT
                ? payments.findPaymentCode(entry.getReferenceId()).orElse(null) : null;
        return TransactionResponse.from(entry, TransactionResponse.Reconciliation.from(entry, transferCode));
    }

    public TransactionPageResponse<TransactionEventResponse> adminEvents(String email, long id, int page, int size) {
        requireAdmin(email);
        return timeline(refreshExpired(() -> requireEntry(id)).getId(), page, size, true);
    }

    public TransactionDeadline adminCommandTarget(String email, long id) {
        requireAdmin(email);
        return TransactionDeadline.from(requireEntry(id));
    }

    @Transactional(readOnly = true)
    public TransactionSummaryResponse adminSummary(String email, Instant from, Instant to) {
        requireAdmin(email);
        validateRange(from, to);
        TrendGranularity granularity = from != null && to != null
                && Duration.between(from, to).compareTo(Duration.ofDays(32)) <= 0
                ? TrendGranularity.DAY : TrendGranularity.MONTH;
        String truncation = granularity == TrendGranularity.DAY ? "day" : "month";
        var sql = new StringBuilder("""
                select currency, type,
                       to_char(date_trunc('%s', completed_at at time zone 'Asia/Ho_Chi_Minh'), 'YYYY-MM-DD') as bucket,
                       sum(amount) as amount, count(*) as quantity
                from financial_transactions
                where status = 'SUCCEEDED' and completed_at is not null
                """.formatted(truncation));
        var parameters = new MapSqlParameterSource();
        if (from != null) {
            sql.append(" and completed_at >= :from");
            parameters.addValue("from", from.atOffset(ZoneOffset.UTC));
        }
        if (to != null) {
            sql.append(" and completed_at < :to");
            parameters.addValue("to", to.atOffset(ZoneOffset.UTC));
        }
        sql.append(" group by currency, type, bucket");

        // Compute the totals and chart points from the same snapshot of completed transactions.
        var grouped = new TreeMap<String, Map<TransactionType, Total>>();
        var revenueTrend = new TreeMap<String, TreeMap<String, BigDecimal>>();
        jdbc.query(sql.toString(), parameters, row -> {
            String currency = row.getString("currency");
            TransactionType type = TransactionType.valueOf(row.getString("type"));
            BigDecimal amount = row.getBigDecimal("amount");
            grouped.computeIfAbsent(currency, key -> new EnumMap<>(TransactionType.class))
                    .merge(type, new Total(amount, row.getLong("quantity")), Total::plus);
            if (type != TransactionType.ORDER_PAYMENT) {
                revenueTrend.computeIfAbsent(currency, key -> new TreeMap<>())
                        .merge(row.getString("bucket"), amount, BigDecimal::add);
            }
        });
        return new TransactionSummaryResponse(from, to, granularity, grouped.entrySet().stream()
                .map(entry -> currencySummary(entry.getKey(), entry.getValue(), revenueTrend.get(entry.getKey()))).toList());
    }

    private TransactionPageResponse<TransactionResponse> list(TransactionListQuery parameters,
                                                              Specification<FinancialTransaction> scope,
                                                              boolean admin) {
        validateRange(parameters.from(), parameters.to());
        Instant cutoff = timeouts.now();
        Specification<FinancialTransaction> specification = scope.and(filters(parameters, cutoff));
        if (admin && parameters.query() != null && !parameters.query().isBlank()) {
            specification = specification.and(search(parameters.query().trim().toUpperCase(Locale.ROOT)));
        }
        return TransactionPageResponse.from(loadPage(specification, parameters, cutoff)
                .map(entry -> TransactionResponse.from(entry,
                        admin ? TransactionResponse.Reconciliation.from(entry, null) : null)));
    }

    private Page<FinancialTransaction> loadPage(Specification<FinancialTransaction> specification,
                                                 TransactionListQuery parameters, Instant cutoff) {
        for (int attempt = 0; attempt < 2; attempt++) {
            Page<FinancialTransaction> page = transactions.findAll(specification, parameters.pageable());
            var due = page.stream().filter(entry -> TransactionTimeoutService.isDue(entry, cutoff))
                    .map(TransactionDeadline::from).toList();
            if (due.isEmpty()) return page;
            due.forEach(candidate -> timeouts.expire(candidate, cutoff));
            var refreshed = transactions.findAllById(due.stream().map(TransactionDeadline::id).toList()).stream()
                    .collect(Collectors.toMap(FinancialTransaction::getId, Function.identity()));
            if (due.stream().allMatch(candidate ->
                    matchesAfterExpiry(refreshed.get(candidate.id()), parameters.status(), cutoff))) {
                return page.map(entry -> refreshed.getOrDefault(entry.getId(), entry));
            }
            // A concurrent confirmation can change a candidate's deadline while the read waits on its lock.
        }
        throw new ConflictException("Transaction page changed while processing timeout, retry the request");
    }

    private static boolean matchesAfterExpiry(FinancialTransaction entry, TransactionStatus status, Instant cutoff) {
        return entry != null && !TransactionTimeoutService.isDue(entry, cutoff)
                && (status == null || entry.getStatus() == status);
    }

    private FinancialTransaction participantEntry(String email, long id) {
        Long viewer = requireUser(email).getId();
        return refreshExpired(() -> visibleEntry(viewer, id));
    }

    private FinancialTransaction refreshExpired(Supplier<FinancialTransaction> read) {
        Instant cutoff = timeouts.now();
        FinancialTransaction entry = read.get(); // Authorization happens before a timeout can write anything.
        if (!TransactionTimeoutService.isDue(entry, cutoff)) return entry;
        timeouts.expire(TransactionDeadline.from(entry), cutoff);
        FinancialTransaction updated = read.get();
        if (TransactionTimeoutService.isDue(updated, cutoff)) {
            throw new ConflictException("Transaction still requires timeout, retry the request");
        }
        return updated;
    }

    private static Specification<FinancialTransaction> purchaser(Long viewer) {
        return (root, query, cb) -> cb.or(cb.equal(root.get("buyerId"), viewer), cb.equal(root.get("payerId"), viewer));
    }

    private static Specification<FinancialTransaction> seller(Long viewer) {
        return (root, query, cb) -> cb.and(cb.equal(root.get("type"), TransactionType.ORDER_PAYMENT),
                cb.equal(root.get("sellerId"), viewer));
    }

    private FinancialTransaction visibleEntry(Long viewer, long id) {
        Specification<FinancialTransaction> byId = (root, query, cb) -> cb.equal(root.get("id"), id);
        return transactions.findOne(byId.and(purchaser(viewer).or(seller(viewer))))
                .orElseThrow(TransactionQueryService::notFound);
    }

    private FinancialTransaction requireEntry(long id) {
        return transactions.findById(id).orElseThrow(TransactionQueryService::notFound);
    }

    private TransactionPageResponse<TransactionEventResponse> timeline(long id, int page, int size, boolean admin) {
        return TransactionPageResponse.from(events.findByTransactionIdOrderByCreatedAtAscIdAsc(id, PageRequest.of(page, size))
                .map(event -> TransactionEventResponse.from(event, admin)));
    }

    private static Specification<FinancialTransaction> filters(TransactionListQuery parameters, Instant cutoff) {
        Specification<FinancialTransaction> specification = (root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            if (parameters.type() != null) predicates.add(cb.equal(root.get("type"), parameters.type()));
            addRange(predicates, cb, root.get("createdAt"), parameters.from(), parameters.to());
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        if (parameters.status() == null) return specification;
        Specification<FinancialTransaction> storedStatus = (root, query, cb) ->
                cb.equal(root.get("status"), parameters.status());
        if (parameters.status() == TransactionStatus.FAILED) {
            // Include overdue rows in totalElements before processing only the entries on this page.
            return specification.and(storedStatus.or(TransactionTimeoutService.overdue(cutoff)));
        }
        if (TransactionTimeoutService.ACTIVE.contains(parameters.status())) {
            return specification.and(storedStatus).and((root, query, cb) -> cb.or(
                    cb.isNull(root.get("expiresAt")), cb.greaterThan(root.get("expiresAt"), cutoff)));
        }
        return specification.and(storedStatus);
    }

    private static Specification<FinancialTransaction> search(String term) {
        String literal = term.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        Long orderId = term.startsWith("PD-") ? positiveId(term.substring(3)) : null;
        Long numeric = positiveId(term);
        return (root, query, cb) -> {
            var matches = new ArrayList<Predicate>();
            matches.add(cb.like(cb.upper(root.get("transactionCode")), "%" + literal + "%", '!'));
            if (orderId != null) {
                matches.add(cb.and(cb.equal(root.get("referenceType"), TransactionReferenceType.ORDER),
                        cb.equal(root.get("referenceId"), orderId)));
            }
            if (numeric != null) {
                matches.add(cb.equal(root.get("id"), numeric));
                matches.add(cb.equal(root.get("referenceId"), numeric));
            }
            var transfer = query.subquery(Long.class);
            var payment = transfer.from(MembershipPayment.class);
            transfer.select(payment.get("id")).where(cb.equal(payment.get("id"), root.get("referenceId")),
                    cb.equal(cb.upper(payment.get("paymentCode")), term));
            matches.add(cb.and(cb.equal(root.get("referenceType"), TransactionReferenceType.MEMBERSHIP_PAYMENT),
                    cb.exists(transfer)));
            return cb.or(matches.toArray(Predicate[]::new));
        };
    }

    private static Long positiveId(String value) {
        if (!value.matches("[0-9]{1,19}")) return null;
        try {
            long id = Long.parseLong(value);
            return id > 0 ? id : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static void addRange(List<Predicate> predicates, CriteriaBuilder cb, Path<Instant> time,
                                 Instant from, Instant to) {
        if (from != null) predicates.add(cb.greaterThanOrEqualTo(time, from));
        if (to != null) predicates.add(cb.lessThan(time, to));
    }

    private static void validateRange(Instant from, Instant to) {
        if (from != null && to != null && !from.isBefore(to)) {
            throw new BadRequestException("from must be earlier than to");
        }
    }

    private User requireUser(String email) {
        return users.findByEmailIgnoreCase(email).orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private void requireAdmin(String email) {
        if (requireUser(email).getRole() != Role.ADMIN) {
            throw new ForbiddenException("Admin is required");
        }
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Transaction not found");
    }

    private static TransactionSummaryResponse.CurrencySummary currencySummary(String currency,
                                                                                Map<TransactionType, Total> totals,
                                                                                Map<String, BigDecimal> trend) {
        Total orders = totals.getOrDefault(TransactionType.ORDER_PAYMENT, Total.EMPTY);
        Total membership = totals.getOrDefault(TransactionType.MEMBERSHIP_PAYMENT, Total.EMPTY);
        Total boost = totals.getOrDefault(TransactionType.BOOST_PURCHASE, Total.EMPTY);
        List<RevenuePoint> points = trend == null ? List.of() : trend.entrySet().stream()
                .map(point -> new RevenuePoint(point.getKey(), point.getValue())).toList();
        return new TransactionSummaryResponse.CurrencySummary(currency, orders.amount(),
                membership.amount().add(boost.amount()), membership.amount(), boost.amount(),
                orders.count(), membership.count(), boost.count(), points);
    }

    private record Total(BigDecimal amount, long count) {
        private static final Total EMPTY = new Total(BigDecimal.ZERO.setScale(2), 0);

        private Total plus(Total other) {
            return new Total(amount.add(other.amount), count + other.count);
        }
    }
}
