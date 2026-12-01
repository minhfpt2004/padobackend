package com.oneforall.padobackend.service;

import java.math.BigDecimal;

public record SellerRatingSnapshot(BigDecimal ratingAverage, long reviewCount) {
    public static final SellerRatingSnapshot EMPTY = new SellerRatingSnapshot(null, 0);
}
