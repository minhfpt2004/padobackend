package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.ProductResponse;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.repository.FavoriteProductSummary;
import com.oneforall.padobackend.repository.FavoriteRepository;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class ProductResponseAssembler {
    private static final String GUEST_VIEWER = "";

    private final FavoriteRepository favorites;
    private final ReviewAggregateService reviewAggregates;
    private final Clock clock;

    public ProductResponseAssembler(FavoriteRepository favorites,
                                    ReviewAggregateService reviewAggregates,
                                    Clock clock) {
        this.favorites = favorites;
        this.reviewAggregates = reviewAggregates;
        this.clock = clock;
    }

    public ProductResponse toResponse(Product product, String viewerEmail) {
        return toResponses(List.of(product), viewerEmail).getFirst();
    }

    public List<ProductResponse> toResponses(Collection<Product> products, String viewerEmail) {
        if (products.isEmpty()) return List.of();

        List<Long> productIds = products.stream().map(Product::getId).distinct().toList();
        Map<Long, FavoriteSnapshot> snapshots = new LinkedHashMap<>();
        favorites.summarizeByProductIds(productIds, normalizeViewer(viewerEmail)).forEach(summary ->
                snapshots.put(summary.getProductId(), FavoriteSnapshot.from(summary)));
        Map<Long, SellerRatingSnapshot> ratings = reviewAggregates.summarize(
                products.stream().map(product -> product.getOwner().getId()).distinct().toList());
        Instant now = clock.instant();

        return products.stream().map(product -> {
            FavoriteSnapshot snapshot = snapshots.getOrDefault(product.getId(), FavoriteSnapshot.EMPTY);
            SellerRatingSnapshot rating = ratings.getOrDefault(
                    product.getOwner().getId(), SellerRatingSnapshot.EMPTY);
            return ProductResponse.from(
                    product,
                    snapshot.count(),
                    snapshot.favoritedByViewer(),
                    rating.ratingAverage(),
                    rating.reviewCount(),
                    now);
        }).toList();
    }

    public Map<Long, ProductResponse> toResponseMap(Collection<Product> products, String viewerEmail) {
        Map<Long, ProductResponse> responses = new LinkedHashMap<>();
        toResponses(products, viewerEmail).forEach(response -> responses.put(response.id(), response));
        return responses;
    }

    private String normalizeViewer(String viewerEmail) {
        return viewerEmail == null ? GUEST_VIEWER : viewerEmail;
    }

    private record FavoriteSnapshot(long count, boolean favoritedByViewer) {
        private static final FavoriteSnapshot EMPTY = new FavoriteSnapshot(0, false);

        private static FavoriteSnapshot from(FavoriteProductSummary summary) {
            return new FavoriteSnapshot(summary.getFavoriteCount(), summary.getViewerFavoriteCount() > 0);
        }
    }
}
