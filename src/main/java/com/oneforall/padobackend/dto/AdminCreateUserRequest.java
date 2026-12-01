package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.UserModerationStatus;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AdminCreateUserRequest(
        @NotBlank @Email @Size(max = 320) String email,
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotNull Role role,
        @NotNull UserModerationStatus moderationStatus,
        @Size(max = 2000) String moderationReason,
        @Size(max = 100) String locationLabel,
        @NotBlank @Size(max = 40) String membershipPlanCode,
        @Size(max = 100) String displayName
) {}
