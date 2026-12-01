package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.ReviewModerationStatus;
import com.oneforall.padobackend.repository.ReviewRatingSummary;
import com.oneforall.padobackend.repository.ReviewRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Component
public class ReviewAggregateService {
    private final ReviewRepository reviews;

    public ReviewAggregateService(ReviewRepository reviews) {
        this.reviews = reviews;
    }

    public SellerRatingSnapshot summarize(Long sellerId) {
        return summarize(List.of(sellerId)).getOrDefault(sellerId, SellerRatingSnapshot.EMPTY);
    }

    public Map<Long, SellerRatingSnapshot> summarize(Collection<Long> sellerIds) {
        List<Long> distinctIds = sellerIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (distinctIds.isEmpty()) return Map.of();

        Map<Long, SellerRatingSnapshot> snapshots = new LinkedHashMap<>();
        reviews.summarizeRatings(distinctIds, ReviewModerationStatus.VISIBLE)
                .forEach(summary -> snapshots.put(summary.getSellerId(), from(summary)));
        return snapshots;
    }

    private SellerRatingSnapshot from(ReviewRatingSummary summary) {
        BigDecimal average = summary.getRatingAverage() == null
                ? null
                : BigDecimal.valueOf(summary.getRatingAverage()).setScale(2, RoundingMode.HALF_UP);
        return new SellerRatingSnapshot(average, summary.getReviewCount());
    }
}
