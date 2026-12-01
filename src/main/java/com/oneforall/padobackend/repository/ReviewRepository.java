package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.Review;
import com.oneforall.padobackend.entity.ReviewModerationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ReviewRepository extends JpaRepository<Review, Long> {
    Optional<Review> findByOrderId(Long orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select review from Review review where review.id = :id")
    Optional<Review> findByIdForUpdate(@Param("id") Long id);

    boolean existsByOrderId(Long orderId);

    List<Review> findByOrderIdIn(Collection<Long> orderIds);

    @EntityGraph(attributePaths = "order")
    Page<Review> findBySellerIdAndModerationStatus(
            Long sellerId, ReviewModerationStatus moderationStatus, Pageable pageable);

    long countBySellerIdAndModerationStatus(
            Long sellerId, ReviewModerationStatus moderationStatus);

    @Query("""
            select review.sellerId as sellerId,
                   avg(review.rating) as ratingAverage,
                   count(review.id) as reviewCount
            from Review review
            where review.sellerId in :sellerIds
              and review.moderationStatus = :status
            group by review.sellerId
            """)
    List<ReviewRatingSummary> summarizeRatings(
            @Param("sellerIds") Collection<Long> sellerIds,
            @Param("status") ReviewModerationStatus status);

    @Query("""
            select review.order.id as orderId,
                   review.id as reviewId,
                   review.editableUntil as editableUntil,
                   review.moderationStatus as moderationStatus,
                   case when count(response.id) > 0 then true else false end as sellerResponded
            from Review review
            left join SellerReviewResponse response on response.review.id = review.id
            where review.order.id in :orderIds
            group by review.order.id, review.id, review.editableUntil, review.moderationStatus
            """)
    List<OrderReviewStateSummary> summarizeOrderStates(
            @Param("orderIds") Collection<Long> orderIds);
}
