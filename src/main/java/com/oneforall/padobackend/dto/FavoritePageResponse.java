package com.oneforall.padobackend.dto;

import org.springframework.data.domain.Page;

import java.util.List;

public record FavoritePageResponse(
        List<FavoriteItemResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
    public static FavoritePageResponse from(Page<FavoriteItemResponse> result) {
        return new FavoritePageResponse(result.getContent(), result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages(), result.isFirst(), result.isLast());
    }
}
