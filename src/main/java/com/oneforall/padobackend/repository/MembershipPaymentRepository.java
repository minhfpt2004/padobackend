package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.MembershipPayment;
import com.oneforall.padobackend.entity.PaymentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MembershipPaymentRepository extends JpaRepository<MembershipPayment, Long> {
    List<MembershipPayment> findByUserIdOrderByCreatedAtDesc(Long userId);
    List<MembershipPayment> findAllByOrderByCreatedAtDesc();
    List<MembershipPayment> findByUserIdIn(Collection<Long> userIds);
    Optional<MembershipPayment> findByPaymentCodeIgnoreCase(String paymentCode);

    @Modifying
    @Query("""
            update MembershipPayment p set p.boostQuotaSnapshot = :quota
            where p.planCode = :planCode and p.status = :status and p.boostQuotaSnapshot is null
            """)
    void snapshotPendingBoostQuota(@Param("planCode") String planCode, @Param("status") PaymentStatus status,
                                   @Param("quota") int quota);

    @Query("select p.userId from MembershipPayment p where p.id = :id")
    Optional<Long> findUserId(Long id);

    @Query("select p.paymentCode from MembershipPayment p where p.id = :id")
    Optional<String> findPaymentCode(Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<MembershipPayment> findLockedByIdAndUserId(Long id, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select payment from MembershipPayment payment where payment.id = :id")
    Optional<MembershipPayment> findLockedById(@Param("id") Long id);
}
