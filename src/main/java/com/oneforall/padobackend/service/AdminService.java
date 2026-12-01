package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.AdminCreateUserRequest;
import com.oneforall.padobackend.dto.AdminUpdateUserRequest;
import com.oneforall.padobackend.dto.UserResponse;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.BillingCycle;
import com.oneforall.padobackend.entity.MembershipPlan;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.entity.UserModerationStatus;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.FavoriteRepository;
import com.oneforall.padobackend.repository.MembershipPlanRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AdminService {
    private final UserRepository users;
    private final ProductRepository products;
    private final FavoriteRepository favorites;
    private final AuditService auditService;
    private final ReviewAggregateService reviewAggregates;
    private final MembershipPlanRepository membershipPlans;
    private final PasswordEncoder passwordEncoder;

    public AdminService(UserRepository users, ProductRepository products,
                        FavoriteRepository favorites, AuditService auditService,
                        ReviewAggregateService reviewAggregates,
                        MembershipPlanRepository membershipPlans,
                        PasswordEncoder passwordEncoder) {
        this.users = users;
        this.products = products;
        this.favorites = favorites;
        this.auditService = auditService;
        this.reviewAggregates = reviewAggregates;
        this.membershipPlans = membershipPlans;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public UserResponse createUser(AdminCreateUserRequest request, String adminEmail) {
        User actor = requireAdmin(adminEmail);
        String email = normalizeEmail(request.email());
        if (users.existsByEmailIgnoreCase(email)) {
            throw new ConflictException("Email is already registered");
        }
        User user = new User();
        user.setEmail(email);
        user.setDisplayName(normalizeNullable(request.displayName()));
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRole(request.role());
        user.setModerationStatus(request.moderationStatus());
        user.setModerationReason(normalizeModerationReason(
                request.moderationStatus(), request.moderationReason()));
        user.setLocationLabel(normalizeNullable(request.locationLabel()));
        applyMembership(user, request.membershipPlanCode());
        User saved = users.save(user);
        auditService.recordSuccess(AuditEventType.ADMIN_USER_CREATED, actor,
                AuditTargetType.USER, saved.getId(), Map.of(
                        "email", saved.getEmail(),
                        "role", saved.getRole().name(),
                        "moderationStatus", saved.getModerationStatus().name(),
                        "membershipPlan", saved.getMembershipPlan() == null
                                ? "FREE" : saved.getMembershipPlan().getCode()));
        return UserResponse.from(saved, null, 0);
    }

    @Transactional
    public UserResponse updateUser(Long id, AdminUpdateUserRequest request, String adminEmail) {
        User actor = requireAdmin(adminEmail);
        User target = users.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        Role nextRole = request.role() == null ? target.getRole() : request.role();
        UserModerationStatus nextStatus = request.moderationStatus() == null
                ? target.getModerationStatus() : request.moderationStatus();
        if (target.getId().equals(actor.getId())
                && (nextRole != Role.ADMIN || nextStatus != UserModerationStatus.ACTIVE)) {
            throw new ConflictException("Admin cannot remove or suspend their own access");
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("previousRole", target.getRole().name());
        metadata.put("previousModerationStatus", target.getModerationStatus().name());
        metadata.put("previousMembershipPlan", target.getMembershipPlan() == null
                ? "FREE" : target.getMembershipPlan().getCode());

        target.setRole(nextRole);
        target.setModerationStatus(nextStatus);
        if (request.moderationStatus() != null || request.moderationReason() != null) {
            target.setModerationReason(normalizeModerationReason(nextStatus, request.moderationReason()));
        }
        if (request.locationLabel() != null) {
            target.setLocationLabel(normalizeNullable(request.locationLabel()));
        }
        if (request.displayName() != null) {
            target.setDisplayName(normalizeNullable(request.displayName()));
        }
        if (request.membershipPlanCode() != null) {
            applyMembership(target, request.membershipPlanCode());
        }
        if (request.password() != null && !request.password().isBlank()) {
            target.setPasswordHash(passwordEncoder.encode(request.password()));
        }
        User saved = users.save(target);
        metadata.put("role", saved.getRole().name());
        metadata.put("moderationStatus", saved.getModerationStatus().name());
        metadata.put("membershipPlan", saved.getMembershipPlan() == null
                ? "FREE" : saved.getMembershipPlan().getCode());
        auditService.recordSuccess(AuditEventType.ADMIN_USER_UPDATED, actor,
                AuditTargetType.USER, saved.getId(), metadata);
        SellerRatingSnapshot rating = reviewAggregates.summarize(List.of(saved.getId()))
                .getOrDefault(saved.getId(), SellerRatingSnapshot.EMPTY);
        return UserResponse.from(saved, rating.ratingAverage(), rating.reviewCount());
    }

    @Transactional(readOnly = true)
    public List<UserResponse> listUsers() {
        List<User> result = users.findAll(Sort.by(Sort.Direction.DESC, "createdAt"));
        Map<Long, SellerRatingSnapshot> ratings = reviewAggregates.summarize(
                result.stream().map(User::getId).toList());
        return result.stream().map(user -> {
            SellerRatingSnapshot rating = ratings.getOrDefault(user.getId(), SellerRatingSnapshot.EMPTY);
            return UserResponse.from(user, rating.ratingAverage(), rating.reviewCount());
        }).toList();
    }

    @Transactional
    public void deleteUser(Long id, String adminEmail) {
        User actor = requireAdmin(adminEmail);
        User user = users.findById(id).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (user.getEmail().equalsIgnoreCase(adminEmail)) throw new ConflictException("Admin cannot delete their own account");
        int deletedProductCount = products.findByOwnerIdOrderByCreatedAtDesc(id).size();
        Map<String, Object> metadata = Map.of(
                "deletedUserEmail", user.getEmail(),
                "deletedUserRole", user.getRole().name(),
                "deletedProductCount", deletedProductCount
        );
        favorites.deleteAllByProductOwnerId(id);
        favorites.deleteAllByUserId(id);
        products.deleteAllByOwnerId(id);
        users.delete(user);
        auditService.recordSuccess(AuditEventType.ADMIN_USER_DELETED, actor,
                AuditTargetType.USER, id, metadata);
    }

    private User requireAdmin(String email) {
        User actor = users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("Admin not found"));
        if (actor.getRole() != Role.ADMIN) throw new ConflictException("Admin role is required");
        return actor;
    }

    private void applyMembership(User user, String code) {
        String normalizedCode = code == null || code.isBlank() ? "FREE" : code.trim().toUpperCase();
        MembershipPlan plan = membershipPlans.findById(normalizedCode)
                .orElseThrow(() -> new ResourceNotFoundException("Membership plan not found"));
        user.setMembershipPlan(plan);
        if ("FREE".equals(normalizedCode) || plan.getBillingCycle() == BillingCycle.PER_USE) {
            user.setMembershipStartedAt(null);
            user.setMembershipExpiresAt(null);
            return;
        }
        Instant now = Instant.now();
        user.setMembershipStartedAt(now);
        user.setMembershipExpiresAt(switch (plan.getBillingCycle()) {
            case MONTHLY -> now.plus(30, ChronoUnit.DAYS);
            case YEARLY -> now.plus(365, ChronoUnit.DAYS);
            case LIFETIME, PER_USE -> null;
        });
    }

    private String normalizeModerationReason(UserModerationStatus status, String reason) {
        if (status == UserModerationStatus.ACTIVE) return null;
        String normalized = normalizeNullable(reason);
        if (normalized == null) {
            throw new BadRequestException("Moderation reason is required for restricted accounts");
        }
        return normalized;
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase();
    }

    private String normalizeNullable(String value) {
        if (value == null) return null;
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }
}
