package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.CreateReviewRequest;
import com.oneforall.padobackend.dto.ReviewResponse;
import com.oneforall.padobackend.dto.ReviewPageResponse;
import com.oneforall.padobackend.dto.SellerReviewResponseDto;
import com.oneforall.padobackend.dto.UpdateReviewRequest;
import com.oneforall.padobackend.dto.UpsertSellerReviewResponseRequest;
import com.oneforall.padobackend.service.ReviewService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api")
public class ReviewController {
    private final ReviewService reviewService;

    public ReviewController(ReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @PostMapping("/orders/{orderId}/review")
    ResponseEntity<ReviewResponse> create(
            @PathVariable @Positive Long orderId,
            @Valid @RequestBody CreateReviewRequest request,
            Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(reviewService.create(orderId, request, authentication.getName()));
    }

    @GetMapping("/orders/{orderId}/review")
    ReviewResponse findByOrder(@PathVariable @Positive Long orderId,
                               Authentication authentication) {
        return reviewService.findByOrder(orderId, authentication.getName());
    }

    @GetMapping("/users/{sellerId}/reviews")
    ReviewPageResponse listSellerReviews(
            @PathVariable @Positive Long sellerId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int size,
            Authentication authentication) {
        return reviewService.listSellerReviews(
                sellerId, page, size, viewerEmail(authentication));
    }

    @PutMapping("/reviews/{reviewId}")
    ReviewResponse update(@PathVariable @Positive Long reviewId,
                          @Valid @RequestBody UpdateReviewRequest request,
                          Authentication authentication) {
        return reviewService.update(reviewId, request, authentication.getName());
    }

    @PutMapping("/reviews/{reviewId}/response")
    SellerReviewResponseDto upsertResponse(
            @PathVariable @Positive Long reviewId,
            @Valid @RequestBody UpsertSellerReviewResponseRequest request,
            Authentication authentication) {
        return reviewService.upsertResponse(reviewId, request, authentication.getName());
    }

    private String viewerEmail(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return authentication.getName();
    }
}
