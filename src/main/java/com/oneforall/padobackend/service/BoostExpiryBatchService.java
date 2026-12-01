package com.oneforall.padobackend.service;

import com.oneforall.padobackend.repository.ProductRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

@Service
public class BoostExpiryBatchService {
    private final ProductRepository products;
    private final BoostExpiryService expiryService;

    public BoostExpiryBatchService(ProductRepository products, BoostExpiryService expiryService) {
        this.products = products;
        this.expiryService = expiryService;
    }

    public BoostExpiryBatchResult runBatch(Instant cutoff, int batchSize) {
        Objects.requireNonNull(cutoff, "Boost expiry cutoff is required");
        if (batchSize < 1) throw new IllegalArgumentException("Boost expiry batch size must be positive");

        List<Long> candidateIds = products.findExpiredBoostIds(
                cutoff, PageRequest.of(0, batchSize));
        int expired = 0;
        for (Long productId : candidateIds) {
            if (expiryService.expireOne(productId, cutoff)) expired++;
        }
        return new BoostExpiryBatchResult(candidateIds.size(), expired);
    }

    public record BoostExpiryBatchResult(int candidates, int expired) {
    }
}
