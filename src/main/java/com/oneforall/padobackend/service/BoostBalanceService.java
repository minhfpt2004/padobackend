package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@Service
public class BoostBalanceService {
    private final UserRepository users;
    private final BoostLedgerRepository ledger;
    private final AuditService auditService;
    private final Clock clock;
    private final EntityManager entityManager;

    public BoostBalanceService(UserRepository users, BoostLedgerRepository ledger,
                               AuditService auditService, Clock clock, EntityManager entityManager) {
        this.users = users;
        this.ledger = ledger;
        this.auditService = auditService;
        this.clock = clock;
        this.entityManager = entityManager;
    }

    /**
     * Locks the beneficiary and applies one membership credit. When called from payment
     * confirmation this method joins the caller transaction, so payment state, balance,
     * ledger and audit either commit or roll back together.
     */
    @Transactional
    public MembershipCreditResult creditMembership(Long beneficiaryUserId, User actor,
                                                   int amount, Long paymentId) {
        return creditMembershipAt(beneficiaryUserId, actor, amount, paymentId, clock.instant());
    }

    @Transactional
    public MembershipCreditResult creditMembershipAt(Long beneficiaryUserId, User actor,
                                                     int amount, Long paymentId, Instant occurredAt) {
        Objects.requireNonNull(beneficiaryUserId, "Boost beneficiary is required");
        Objects.requireNonNull(paymentId, "Membership payment is required");
        if (amount < 0) throw new IllegalArgumentException("Membership Boost credit must not be negative");

        User beneficiary = users.findByIdForUpdate(beneficiaryUserId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        // The payer may already be managed from authentication, before this row was locked.
        entityManager.refresh(beneficiary);
        if (amount == 0) return new MembershipCreditResult(beneficiary, null, false);

        String sourceReference = String.valueOf(paymentId);
        String operationKey = "MEMBERSHIP_PAYMENT:" + sourceReference;
        BoostLedgerEntry existing = ledger
                .findByUserIdAndOperationKey(beneficiaryUserId, operationKey)
                .orElse(null);
        if (existing != null) {
            validateMembershipReplay(existing, amount, sourceReference);
            return new MembershipCreditResult(beneficiary, existing, true);
        }

        BoostLedgerEntry sourceEntry = ledger
                .findBySourceTypeAndSourceReference(
                        BoostSourceType.MEMBERSHIP_PAYMENT, sourceReference)
                .orElse(null);
        if (sourceEntry != null) {
            throw new ConflictException("Membership payment Boost credit already belongs to another user");
        }

        int balanceBefore = beneficiary.getBoostBalance();
        int balanceAfter;
        try {
            balanceAfter = Math.addExact(balanceBefore, amount);
        } catch (ArithmeticException exception) {
            throw new ConflictException("Boost balance limit exceeded");
        }

        beneficiary.setBoostBalance(balanceAfter);
        users.save(beneficiary);
        BoostLedgerEntry entry = ledger.saveAndFlush(BoostLedgerEntry.membershipCredit(
                beneficiary, actor, amount, balanceBefore, balanceAfter, paymentId, occurredAt));

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("ledgerEntryId", entry.getId());
        metadata.put("beneficiaryUserId", beneficiary.getId());
        metadata.put("paymentId", paymentId);
        metadata.put("creditedAmount", amount);
        metadata.put("balanceBefore", balanceBefore);
        metadata.put("balanceAfter", balanceAfter);
        if (actor == null) {
            auditService.recordSystemSuccessAt(AuditEventType.BOOST_CREDITED,
                    AuditTargetType.BOOST_LEDGER, entry.getId(), metadata, occurredAt);
        } else {
            auditService.recordSuccessAt(AuditEventType.BOOST_CREDITED, actor,
                    AuditTargetType.BOOST_LEDGER, entry.getId(), metadata, occurredAt);
        }
        return new MembershipCreditResult(beneficiary, entry, false);
    }

    private void validateMembershipReplay(BoostLedgerEntry entry, int amount,
                                          String sourceReference) {
        if (entry.getSourceType() != BoostSourceType.MEMBERSHIP_PAYMENT
                || entry.getDelta() != amount
                || !Objects.equals(entry.getSourceReference(), sourceReference)) {
            throw new ConflictException("Boost operation key was already used with different data");
        }
    }

    public record MembershipCreditResult(
            User beneficiary,
            BoostLedgerEntry ledgerEntry,
            boolean replayed
    ) {
    }
}
