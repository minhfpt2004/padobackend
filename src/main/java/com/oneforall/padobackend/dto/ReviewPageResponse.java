package com.oneforall.padobackend.dto;

import org.springframework.data.domain.Page;

import java.math.BigDecimal;
import java.util.List;

public record ReviewPageResponse(
        Long sellerId,
        BigDecimal ratingAverage,
        long reviewCount,
        List<ReviewResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
    public static ReviewPageResponse from(Long sellerId, BigDecimal ratingAverage,
                                          long reviewCount, Page<ReviewResponse> reviews) {
        return new ReviewPageResponse(
                sellerId,
                ratingAverage,
                reviewCount,
                reviews.getContent(),
                reviews.getNumber(),
                reviews.getSize(),
                reviews.getTotalElements(),
                reviews.getTotalPages(),
                reviews.isFirst(),
                reviews.isLast());
    }
}
