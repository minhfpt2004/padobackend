package com.oneforall.padobackend.repository;

public interface FavoriteProductSummary {
    Long getProductId();

    long getFavoriteCount();

    long getViewerFavoriteCount();
}
