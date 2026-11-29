package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.Favorite;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface FavoriteRepository extends JpaRepository<Favorite, Long> {
    Optional<Favorite> findByUserIdAndProductId(Long userId, Long productId);

    boolean existsByUserIdAndProductId(Long userId, Long productId);

    long countByProductId(Long productId);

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
