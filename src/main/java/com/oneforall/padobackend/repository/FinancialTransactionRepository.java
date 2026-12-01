package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.TransactionNotification.Kind;
import com.oneforall.padobackend.entity.TransactionPendingStage;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.entity.TransactionType;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.Collection;
import java.util.List;
import java.time.Instant;

public interface FinancialTransactionRepository
        extends JpaRepository<FinancialTransaction, Long>, JpaSpecificationExecutor<FinancialTransaction> {
    Optional<FinancialTransaction> findByReferenceTypeAndReferenceId(
            TransactionReferenceType referenceType, Long referenceId);

    List<FinancialTransaction> findByReferenceTypeAndReferenceIdIn(
            TransactionReferenceType referenceType, Collection<Long> referenceIds);

    Optional<FinancialTransaction> findByTransactionCode(String transactionCode);

    Optional<FinancialTransaction> findByIdempotencyKey(String idempotencyKey);
    List<FinancialTransaction> findByIdempotencyKeyStartingWith(String prefix);

    List<FinancialTransaction> findByIdempotencyKeyIn(Collection<String> keys);

    Page<FinancialTransaction> findByPayerIdOrderByCreatedAtDescIdDesc(Long payerId, Pageable pageable);

    Page<FinancialTransaction> findByTypeAndSellerIdOrderByCreatedAtDescIdDesc(
            TransactionType type, Long sellerId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from FinancialTransaction t where t.id = :id")
    Optional<FinancialTransaction> findByIdForUpdate(Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from FinancialTransaction t where t.referenceType = :type and t.referenceId = :id")
    Optional<FinancialTransaction> findReferenceForUpdate(TransactionReferenceType type, Long id);

    @Query("""
            select new com.oneforall.padobackend.repository.TransactionDeadline(
                t.id, t.referenceType, t.referenceId, t.expiresAt)
            from FinancialTransaction t
            where t.status = :status and t.expiresAt <= :cutoff
            order by t.expiresAt, t.id
            """)
    List<TransactionDeadline> findDue(TransactionStatus status, Instant cutoff, Pageable pageable);

    @Query("""
            select t.id from FinancialTransaction t
            where t.status = :status and t.pendingStage = :stage
            and t.expiresAt > :now and t.expiresAt <= :cutoff
            and not exists (select 1 from TransactionNotification n where n.transaction = t and n.kind = :kind)
            order by t.expiresAt, t.id
            """)
    List<Long> findReminderCandidates(TransactionStatus status, TransactionPendingStage stage, Kind kind,
                                      Instant now, Instant cutoff, Pageable pageable);
}
