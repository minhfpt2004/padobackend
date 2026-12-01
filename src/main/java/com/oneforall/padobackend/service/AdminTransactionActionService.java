package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.TransactionResponse;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.TransactionReasonCode;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.exception.BadRequestException;
import org.springframework.stereotype.Service;

@Service
public class AdminTransactionActionService {
    private final TransactionQueryService queries;
    private final OrderService orders;
    private final MembershipPaymentService payments;

    public AdminTransactionActionService(TransactionQueryService queries, OrderService orders,
                                         MembershipPaymentService payments) {
        this.queries = queries;
        this.orders = orders;
        this.payments = payments;
    }

    // Each domain command owns its transaction, including committing an expiration before it returns a conflict.
    public TransactionResponse apply(String admin, long id, Action action, String reason,
                                     TransactionReasonCode rejectionCode) {
        var entry = queries.adminCommandTarget(admin, id);
        if (entry.referenceType() == TransactionReferenceType.ORDER) {
            OrderStatus target = switch (action) {
                case CONFIRM -> OrderStatus.CONFIRMED;
                case COMPLETE -> OrderStatus.COMPLETED;
                case CANCEL -> OrderStatus.CANCELLED;
                case REJECT -> throw new BadRequestException("Order transactions must be cancelled, not rejected");
            };
            orders.updateStatus(entry.referenceId(), target, admin, reason);
        } else {
            switch (action) {
                case CONFIRM -> payments.confirmByAdmin(entry.referenceId(), admin, reason);
                case CANCEL -> payments.cancelByAdmin(entry.referenceId(), admin, reason);
                case REJECT -> payments.rejectByAdmin(entry.referenceId(), admin,
                        rejectionCode == null ? TransactionReasonCode.ADMIN_REJECTED : rejectionCode, reason);
                case COMPLETE -> throw new BadRequestException("Only an order transaction can be completed");
            }
        }
        return queries.adminDetail(admin, id);
    }

    public enum Action { CONFIRM, COMPLETE, CANCEL, REJECT }
}
