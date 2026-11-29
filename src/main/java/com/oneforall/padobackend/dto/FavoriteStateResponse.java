package com.oneforall.padobackend.dto;

public record FavoriteStateResponse(
        Long productId,
        long favoriteCount,
        boolean favoritedByCurrentUser
) {
}
