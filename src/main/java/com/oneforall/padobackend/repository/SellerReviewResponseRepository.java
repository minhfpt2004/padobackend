package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.SellerReviewResponse;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface SellerReviewResponseRepository extends JpaRepository<SellerReviewResponse, Long> {
    Optional<SellerReviewResponse> findByReviewId(Long reviewId);

    boolean existsByReviewId(Long reviewId);

    List<SellerReviewResponse> findByReviewIdIn(Collection<Long> reviewIds);
}
