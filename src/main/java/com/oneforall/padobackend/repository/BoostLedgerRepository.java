package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostSourceType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface BoostLedgerRepository extends JpaRepository<BoostLedgerEntry, Long> {
    Optional<BoostLedgerEntry> findByUserIdAndOperationKey(Long userId, String operationKey);

    Optional<BoostLedgerEntry> findByIdAndUserId(Long id, Long userId);

    Optional<BoostLedgerEntry> findBySourceTypeAndSourceReference(
            BoostSourceType sourceType, String sourceReference);

    List<BoostLedgerEntry> findBySourceTypeAndSourceReferenceIn(BoostSourceType sourceType, Collection<String> references);

    Optional<BoostLedgerEntry> findFirstByProductIdAndUserIdAndSourceTypeAndEffectiveUntilOrderByIdDesc(
            Long productId, Long userId, BoostSourceType sourceType, Instant effectiveUntil);

    List<BoostLedgerEntry> findByUserIdOrderByCreatedAtDescIdDesc(Long userId);

    List<BoostLedgerEntry> findByOperationKeyStartingWith(String prefix);

    @Query("select coalesce(sum(entry.delta), 0) from BoostLedgerEntry entry where entry.userId = :userId")
    long balanceForUser(Long userId);

    Page<BoostLedgerEntry> findByUserId(Long userId, Pageable pageable);

    boolean existsByUserId(Long userId);

    long countBySourceTypeAndSourceReference(BoostSourceType sourceType, String sourceReference);
}
