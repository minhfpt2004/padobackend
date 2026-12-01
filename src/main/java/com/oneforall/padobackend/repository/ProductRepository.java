package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.Collection;
import java.time.Instant;

public interface ProductRepository extends JpaRepository<Product, Long> {
    @EntityGraph(attributePaths = "owner")
    @Query("""
            select p from Product p
            where p.listingStatus = :listingStatus
              and p.moderationStatus = :moderationStatus
              and p.moderationHidden = false
            order by
              case when p.boostedUntil > :now then 1 else 0 end desc,
              case when p.boostedUntil > :now then p.boostedUntil else null end desc,
              p.createdAt desc,
              p.id desc
            """)
    List<Product> findAllPublic(@Param("listingStatus") ListingStatus listingStatus,
                                @Param("moderationStatus") ProductModerationStatus moderationStatus,
                                @Param("now") Instant now);

    @EntityGraph(attributePaths = "owner")
    List<Product> findByOwnerIdOrderByCreatedAtDesc(Long ownerId);

    @EntityGraph(attributePaths = {"owner", "images", "deliveryOptions"})
    @Query("""
            select distinct p from Product p
            where p.id = :id
              and p.listingStatus in :listingStatuses
              and p.moderationStatus = :moderationStatus
              and p.moderationHidden = false
            """)
    Optional<Product> findVisibleDetailById(
            @Param("id") Long id,
            @Param("listingStatuses") Collection<ListingStatus> listingStatuses,
            @Param("moderationStatus") ProductModerationStatus moderationStatus);

    boolean existsByOwnerIdAndTitleIgnoreCase(Long ownerId, String title);
    Optional<Product> findByOwnerIdAndTitleIgnoreCase(Long ownerId, String title);
    void deleteAllByOwnerId(Long ownerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id")
    Optional<Product> findByIdForUpdate(@Param("id") Long id);

    @Query("""
            select p.id from Product p
            where p.boostedUntil is not null
              and p.boostedUntil <= :cutoff
            order by p.boostedUntil asc, p.id asc
            """)
    List<Long> findExpiredBoostIds(@Param("cutoff") Instant cutoff, Pageable pageable);
}
