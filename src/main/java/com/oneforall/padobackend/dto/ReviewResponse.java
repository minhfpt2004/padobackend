package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.Review;
import com.oneforall.padobackend.entity.ReviewCriterion;
import com.oneforall.padobackend.entity.ReviewModerationStatus;
import com.oneforall.padobackend.entity.SellerReviewResponse;

import java.time.Instant;
import java.util.Set;

public record ReviewResponse(
        Long id,
        Long orderId,
        Long productId,
        String productTitle,
        String productImageUrl,
        Long reviewerId,
        String reviewerDisplayName,
        Long sellerId,
        int rating,
        Set<ReviewCriterion> criteria,
        String content,
        ReviewModerationStatus moderationStatus,
        Instant editableUntil,
        boolean editableByCurrentUser,
        boolean respondableByCurrentUser,
        SellerReviewResponseDto sellerResponse,
        Instant createdAt,
        Instant updatedAt,
        long version
) {
    public static ReviewResponse from(Review review, SellerReviewResponse response,
                                      Long viewerId, Instant now) {
        PurchaseOrder order = review.getOrder();
        boolean visible = review.getModerationStatus() == ReviewModerationStatus.VISIBLE;
        return new ReviewResponse(
                review.getId(),
                order.getId(),
                review.getProductId(),
                order.getProductTitle(),
                order.getProductImageUrl(),
                review.getReviewerId(),
                displayName(order.getBuyerEmail()),
                review.getSellerId(),
                review.getRating(),
                Set.copyOf(review.getCriteria()),
                review.getContent(),
                review.getModerationStatus(),
                review.getEditableUntil(),
                visible && review.getReviewerId().equals(viewerId)
                        && now.isBefore(review.getEditableUntil()),
                visible && review.getSellerId().equals(viewerId),
                SellerReviewResponseDto.from(response),
                review.getCreatedAt(),
                review.getUpdatedAt(),
                review.getVersion());
    }

    private static String displayName(String email) {
        if (email == null || email.isBlank()) return "user";
        int separator = email.indexOf('@');
        return separator > 0 ? email.substring(0, separator) : email;
    }
}
