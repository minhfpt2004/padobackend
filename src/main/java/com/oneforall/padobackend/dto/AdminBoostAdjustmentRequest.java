package com.oneforall.padobackend.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AdminBoostAdjustmentRequest(
        @Min(-10000) @Max(10000) int delta,
        @NotBlank @Size(min = 3, max = 500) String reason
) {
}
