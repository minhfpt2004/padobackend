package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;

import java.math.BigDecimal;
import java.time.Instant;

public record OrderResponse(
        Long id,
        String orderCode,
        Long productId,
        String productTitle,
        String productImageUrl,
        Long buyerId,
        String buyerEmail,
        Long sellerId,
        String sellerEmail,
        BigDecimal itemPrice,
        BigDecimal shippingFee,
        BigDecimal totalAmount,
        DeliveryType deliveryType,
        OrderStatus status,
        String buyerName,
        String buyerPhone,
        String deliveryAddress,
        String meetupLocation,
        String note,
        Double buyerLatitude,
        Double buyerLongitude,
        Double distanceKm,
        Instant createdAt,
        Instant updatedAt,
        Instant completedAt,
        Instant cancelledAt,
        Long reviewId,
        boolean reviewed,
        Instant reviewEditableUntil,
        boolean reviewEditableByCurrentUser,
        boolean sellerResponded,
        OrderTransactionSummary transaction
) {
    public static OrderResponse from(PurchaseOrder order, Long reviewId,
                                     Instant reviewEditableUntil,
                                     boolean reviewEditableByCurrentUser,
                                     boolean sellerResponded,
                                     OrderTransactionSummary transaction) {
        return new OrderResponse(
                order.getId(),
                "PD-%05d".formatted(order.getId()),
                order.getProductId(),
                order.getProductTitle(),
                order.getProductImageUrl(),
                order.getBuyerId(),
                order.getBuyerEmail(),
                order.getSellerId(),
                order.getSellerEmail(),
                order.getItemPrice(),
                order.getShippingFee(),
                order.getTotalAmount(),
                order.getDeliveryType(),
                order.getStatus(),
                order.getBuyerName(),
                order.getBuyerPhone(),
                order.getDeliveryAddress(),
                order.getMeetupLocation(),
                order.getNote(),
                order.getBuyerLatitude(),
                order.getBuyerLongitude(),
                order.getDistanceKm(),
                order.getCreatedAt(),
                order.getUpdatedAt(),
                order.getCompletedAt(),
                order.getCancelledAt(),
                reviewId,
                reviewId != null,
                reviewEditableUntil,
                reviewEditableByCurrentUser,
                sellerResponded,
                transaction);
    }
}
