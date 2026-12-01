package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.ReviewModerationStatus;

import java.time.Instant;

public interface OrderReviewStateSummary {
    Long getOrderId();

    Long getReviewId();

    Instant getEditableUntil();

    ReviewModerationStatus getModerationStatus();

    boolean getSellerResponded();
}
