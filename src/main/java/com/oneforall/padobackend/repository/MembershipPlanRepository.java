package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.MembershipPlan;
import com.oneforall.padobackend.entity.MembershipPlanStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.Collection;
import java.util.List;

public interface MembershipPlanRepository extends JpaRepository<MembershipPlan, String> {
    List<MembershipPlan> findByStatusOrderByPriceAsc(MembershipPlanStatus status);
    List<MembershipPlan> findAllByOrderByPriceAsc();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<MembershipPlan> findByCodeInOrderByCodeAsc(Collection<String> codes);
}
