package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.entity.UserModerationStatus;

import java.time.Instant;
import java.math.BigDecimal;

public record UserResponse(Long id, String email, String displayName, String customerCode, String username,
                           Role role, UserModerationStatus moderationStatus,
                           String moderationReason, Instant createdAt,
                           String locationLabel, String membershipPlanCode, int boostBalance,
                           Instant membershipStartedAt, Instant membershipExpiresAt,
                           BigDecimal ratingAverage, long reviewCount) {
    public static UserResponse from(User user, BigDecimal ratingAverage, long reviewCount) {
        return new UserResponse(user.getId(), user.getEmail(), user.getDisplayName(), user.getCustomerCode(),
                user.getUsername(), user.getRole(),
                user.getModerationStatus(),
                user.getModerationReason(), user.getCreatedAt(),
                user.getLocationLabel(),
                user.getMembershipPlan() == null ? "FREE" : user.getMembershipPlan().getCode(),
                user.getBoostBalance(), user.getMembershipStartedAt(), user.getMembershipExpiresAt(),
                ratingAverage, reviewCount);
    }
}
