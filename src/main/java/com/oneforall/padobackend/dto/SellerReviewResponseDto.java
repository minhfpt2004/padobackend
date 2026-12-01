package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.SellerReviewResponse;

import java.time.Instant;

public record SellerReviewResponseDto(
        Long id,
        Long sellerId,
        String content,
        Instant createdAt,
        Instant updatedAt,
        long version
) {
    public static SellerReviewResponseDto from(SellerReviewResponse response) {
        if (response == null) return null;
        return new SellerReviewResponseDto(
                response.getId(),
                response.getSellerId(),
                response.getContent(),
                response.getCreatedAt(),
                response.getUpdatedAt(),
                response.getVersion());
    }
}
