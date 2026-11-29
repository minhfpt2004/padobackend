package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.Favorite;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface FavoriteRepository extends JpaRepository<Favorite, Long> {
    Optional<Favorite> findByUserIdAndProductId(Long userId, Long productId);

    boolean existsByUserIdAndProductId(Long userId, Long productId);

    long countByProductId(Long productId);

    @Query("""
            select favorite.product.id as productId,
                   count(favorite.id) as favoriteCount,
                   sum(case when lower(favorite.user.email) = lower(:viewerEmail) then 1 else 0 end)
                       as viewerFavoriteCount
            from Favorite favorite
            where favorite.product.id in :productIds
            group by favorite.product.id
            """)
    List<FavoriteProductSummary> summarizeByProductIds(
            @Param("productIds") Collection<Long> productIds,
            @Param("viewerEmail") String viewerEmail);

    @EntityGraph(attributePaths = {"product", "product.owner"})
    @Query("""
            select favorite from Favorite favorite
            where lower(favorite.user.email) = lower(:userEmail)
              and favorite.product.listingStatus in :listingStatuses
              and favorite.product.moderationStatus = :moderationStatus
              and favorite.product.moderationHidden = false
            """)
    Page<Favorite> findVisibleByUserEmail(
            @Param("userEmail") String userEmail,
            @Param("listingStatuses") Collection<ListingStatus> listingStatuses,
            @Param("moderationStatus") ProductModerationStatus moderationStatus,
            Pageable pageable);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from Favorite favorite where favorite.product.id = :productId")
    int deleteAllByProductId(@Param("productId") Long productId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from Favorite favorite where favorite.product.owner.id = :ownerId")
    int deleteAllByProductOwnerId(@Param("ownerId") Long ownerId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from Favorite favorite where favorite.user.id = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);
}
