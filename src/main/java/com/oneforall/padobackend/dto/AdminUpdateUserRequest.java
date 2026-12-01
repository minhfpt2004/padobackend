package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.UserModerationStatus;
import jakarta.validation.constraints.Size;

public record AdminUpdateUserRequest(
        Role role,
        UserModerationStatus moderationStatus,
        @Size(max = 2000) String moderationReason,
        @Size(max = 100) String locationLabel,
        @Size(max = 40) String membershipPlanCode,
        @Size(min = 8, max = 72) String password,
        @Size(max = 100) String displayName
) {}
