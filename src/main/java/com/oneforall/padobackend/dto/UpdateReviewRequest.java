package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.ReviewCriterion;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.Set;

public record UpdateReviewRequest(
        @NotNull @Min(1) @Max(5) Integer rating,
        @Size(max = 4) Set<@NotNull ReviewCriterion> criteria,
        @Size(max = 2000) String content,
        @NotNull @PositiveOrZero Long version
) {}
