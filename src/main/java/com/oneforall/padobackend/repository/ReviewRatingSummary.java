package com.oneforall.padobackend.repository;

public interface ReviewRatingSummary {
    Long getSellerId();

    Double getRatingAverage();

    long getReviewCount();
}
