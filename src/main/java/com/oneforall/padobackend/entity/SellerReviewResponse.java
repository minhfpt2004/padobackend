package com.oneforall.padobackend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "seller_review_responses",
        uniqueConstraints = @UniqueConstraint(name = "uk_seller_review_responses_review",
                columnNames = "review_id"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SellerReviewResponse {
    private static final int MAX_CONTENT_LENGTH = 2_000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private long version;

    // Cardinality is enforced by the named table-level unique constraint.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "review_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_seller_review_responses_review"))
    private Review review;

    @Column(name = "seller_id", nullable = false, updatable = false)
    private Long sellerId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public SellerReviewResponse(Review review, Long sellerId, String content) {
        this.review = Objects.requireNonNull(review, "Review response review is required");
        this.sellerId = Objects.requireNonNull(sellerId, "Review response seller is required");
        if (!sellerId.equals(review.getSellerId())) {
            throw new IllegalArgumentException("Review response seller must match the reviewed seller");
        }
        updateContent(content);
    }

    public void updateContent(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Review response content is required");
        }
        String normalized = content.trim();
        if (normalized.length() > MAX_CONTENT_LENGTH) {
            throw new IllegalArgumentException("Review response content must not exceed 2000 characters");
        }
        this.content = normalized;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
