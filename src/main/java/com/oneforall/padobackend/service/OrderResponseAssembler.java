package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.OrderResponse;
import com.oneforall.padobackend.dto.OrderTransactionSummary;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.ReviewModerationStatus;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.OrderReviewStateSummary;
import com.oneforall.padobackend.repository.ReviewRepository;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class OrderResponseAssembler {
    private final ReviewRepository reviews;
    private final Clock clock;
    private final FinancialTransactionRepository transactions;

    public OrderResponseAssembler(ReviewRepository reviews, Clock clock, FinancialTransactionRepository transactions) {
        this.reviews = reviews;
        this.clock = clock;
        this.transactions = transactions;
    }

    public OrderResponse toResponse(PurchaseOrder order, Long viewerId) {
        return toResponses(List.of(order), viewerId).getFirst();
    }

    public List<OrderResponse> toResponses(Collection<PurchaseOrder> orders, Long viewerId) {
        if (orders.isEmpty()) return List.of();

        Map<Long, OrderTransactionSummary> ledger = new LinkedHashMap<>();
        transactions.findByReferenceTypeAndReferenceIdIn(TransactionReferenceType.ORDER,
                        orders.stream().map(PurchaseOrder::getId).distinct().toList())
                .forEach(entry -> ledger.put(entry.getReferenceId(), OrderTransactionSummary.from(entry)));

        List<Long> completedOrderIds = orders.stream()
                .filter(order -> order.getStatus() == OrderStatus.COMPLETED)
                .map(PurchaseOrder::getId)
                .distinct()
                .toList();
        Map<Long, OrderReviewStateSummary> states = new LinkedHashMap<>();
        if (!completedOrderIds.isEmpty()) {
            reviews.summarizeOrderStates(completedOrderIds)
                    .forEach(state -> states.put(state.getOrderId(), state));
        }
        Instant now = clock.instant();
        return orders.stream().map(order -> toResponse(order, viewerId, states.get(order.getId()),
                        ledger.get(order.getId()), now))
                .toList();
    }

    private OrderResponse toResponse(PurchaseOrder order, Long viewerId,
                                     OrderReviewStateSummary state, OrderTransactionSummary transaction, Instant now) {
        if (state == null) {
            return OrderResponse.from(order, null, null, false, false, transaction);
        }
        boolean editable = state.getModerationStatus() == ReviewModerationStatus.VISIBLE
                && order.getBuyerId().equals(viewerId)
                && now.isBefore(state.getEditableUntil());
        return OrderResponse.from(
                order,
                state.getReviewId(),
                state.getEditableUntil(),
                editable,
                state.getSellerResponded(),
                transaction);
    }
}
