package com.oneforall.padobackend.dto;

import java.time.Instant;

public record FavoriteItemResponse(
        Instant favoritedAt,
        ProductResponse product
) {
}
