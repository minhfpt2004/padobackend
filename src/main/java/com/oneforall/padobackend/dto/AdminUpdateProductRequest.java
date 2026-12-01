package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AdminUpdateProductRequest(
        @NotNull ListingStatus listingStatus,
        @NotNull ProductModerationStatus moderationStatus,
        @Size(max = 2000) String moderationReason
) {}
