package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.MembershipPaymentResponse;
import com.oneforall.padobackend.dto.OrderResponse;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.PaymentStatus;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.ForbiddenException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.TransactionDeadline;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

/** Runs expiration between read transactions so the existing endpoints can reload committed mirrors. */
@Service
public class LegacyTransactionReadService {
    private final OrderService orders;
    private final MembershipPaymentService payments;
    private final FinancialTransactionRepository transactions;
    private final UserRepository users;
    private final TransactionTimeoutService timeouts;

    public LegacyTransactionReadService(OrderService orders, MembershipPaymentService payments,
                                        FinancialTransactionRepository transactions, UserRepository users,
                                        TransactionTimeoutService timeouts) {
        this.orders = orders;
        this.payments = payments;
        this.transactions = transactions;
        this.users = users;
        this.timeouts = timeouts;
    }

    public List<OrderResponse> purchases(String email) {
        return readOrders(() -> orders.findPurchases(email));
    }

    public List<OrderResponse> sales(String email) {
        return readOrders(() -> orders.findSales(email));
    }

    public List<OrderResponse> pendingSales(String email) {
        return readOrders(() -> orders.findPendingSales(email));
    }

    public OrderResponse order(String email, long id) {
        return refreshOrder(email, orders.findById(id, email));
    }

    public OrderResponse refreshOrder(String email, OrderResponse initial) {
        return expireOrder(initial, timeouts.now()) ? orders.findById(initial.id(), email) : initial;
    }

    public List<MembershipPaymentResponse> paymentHistory(String email) {
        Long payerId = requireUser(email).getId();
        timeouts.expireAllDue(paymentReferences().and((root, query, cb) -> cb.equal(root.get("payerId"), payerId)),
                timeouts.now());
        return payments.history(email);
    }

    public MembershipPaymentResponse payment(String email, long id) {
        return refreshPayment(email, payments.findOne(email, id));
    }

    public MembershipPaymentResponse refreshPayment(String email, MembershipPaymentResponse initial) {
        if (initial.status() != PaymentStatus.PENDING) return initial;
        Instant cutoff = timeouts.now();
        var entry = transactions.findByReferenceTypeAndReferenceId(TransactionReferenceType.MEMBERSHIP_PAYMENT,
                initial.id());
        if (entry.isEmpty()) return initial;
        if (TransactionTimeoutService.isDue(entry.get(), cutoff)) {
            timeouts.expire(TransactionDeadline.from(entry.get()), cutoff);
            return payments.findOne(email, initial.id());
        }
        return entry.get().getStatus() == TransactionStatus.PENDING ? initial : payments.findOne(email, initial.id());
    }

    public List<MembershipPaymentResponse> adminPayments(String email) {
        if (requireUser(email).getRole() != Role.ADMIN) throw new ForbiddenException("Admin is required");
        timeouts.expireAllDue(paymentReferences(), timeouts.now());
        return payments.allPayments();
    }

    private List<OrderResponse> readOrders(Supplier<List<OrderResponse>> read) {
        List<OrderResponse> initial = read.get();
        Instant cutoff = timeouts.now();
        boolean reload = false;
        for (OrderResponse entry : initial) reload |= expireOrder(entry, cutoff);
        return reload ? read.get() : initial;
    }

    private boolean expireOrder(OrderResponse order, Instant cutoff) {
        var snapshot = order.transaction();
        if (snapshot == null || snapshot.expiresAt() == null || snapshot.expiresAt().isAfter(cutoff)) return false;
        timeouts.expire(new TransactionDeadline(snapshot.id(), TransactionReferenceType.ORDER, order.id(),
                snapshot.expiresAt()), cutoff);
        return true;
    }

    private static Specification<FinancialTransaction> paymentReferences() {
        return (root, query, cb) -> cb.equal(root.get("referenceType"), TransactionReferenceType.MEMBERSHIP_PAYMENT);
    }

    private User requireUser(String email) {
        return users.findByEmailIgnoreCase(email).orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}
