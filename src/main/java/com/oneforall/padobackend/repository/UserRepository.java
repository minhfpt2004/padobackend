package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.time.Instant;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmailIgnoreCase(String email);
    boolean existsByEmailIgnoreCase(String email);
    long countByMembershipPlan_Code(String code);
    List<User> findByEmailEndingWithIgnoreCase(String suffix);

    @Query("select u from User u where lower(u.email) in :emails")
    List<User> findByCanonicalEmails(@Param("emails") List<String> emails);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<User> findByEmailEndingWithIgnoreCaseOrderById(String suffix);

    List<User> findByBoostBalanceGreaterThan(int balance);

    @Query("""
            select u.id from User u where u.membershipExpiresAt > :now and u.membershipExpiresAt <= :until
              and u.moderationStatus in ('ACTIVE', 'WARNED') and u.membershipPlan is not null
              and not exists (select 1 from TransactionNotification n where n.recipientId = u.id
                  and n.kind = com.oneforall.padobackend.entity.TransactionNotification.Kind.MEMBERSHIP_EXPIRING
                  and n.deadlineAt = u.membershipExpiresAt)
            order by u.membershipExpiresAt, u.id
            """)
    List<Long> findMembershipReminderCandidates(Instant now, Instant until, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select user from User user where user.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select user from User user where upper(user.email) = upper(:email)")
    Optional<User> findByEmailIgnoreCaseForUpdate(@Param("email") String email);
}
