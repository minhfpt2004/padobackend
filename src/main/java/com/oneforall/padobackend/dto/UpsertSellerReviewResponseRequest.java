package com.oneforall.padobackend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record UpsertSellerReviewResponseRequest(
        @NotBlank @Size(max = 2000) String content,
        @PositiveOrZero Long version
) {}
