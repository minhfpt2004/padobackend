package com.oneforall.padobackend.entity;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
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
import org.hibernate.annotations.BatchSize;

import java.time.Instant;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

@Entity
@Table(name = "reviews",
        uniqueConstraints = @UniqueConstraint(name = "uk_reviews_order", columnNames = "order_id"),
        check = @CheckConstraint(name = "ck_reviews_rating", constraint = "rating between 1 and 5"),
        indexes = {
                @Index(name = "idx_reviews_seller_status_created",
                        columnList = "seller_id,moderation_status,created_at"),
                @Index(name = "idx_reviews_product", columnList = "product_id"),
                @Index(name = "idx_reviews_reviewer_created", columnList = "reviewer_id,created_at")
        })
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Review {
    private static final int MAX_CONTENT_LENGTH = 2_000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private long version;

    // Cardinality is enforced by the named table-level unique constraint.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_reviews_order"))
    private PurchaseOrder order;

    @Column(name = "product_id", nullable = false, updatable = false)
    private Long productId;

    @Column(name = "reviewer_id", nullable = false, updatable = false)
    private Long reviewerId;

    @Column(name = "seller_id", nullable = false, updatable = false)
    private Long sellerId;

    @Column(nullable = false)
    private int rating;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "review_criteria",
            joinColumns = @JoinColumn(name = "review_id"),
            foreignKey = @ForeignKey(name = "fk_review_criteria_review"),
            uniqueConstraints = @UniqueConstraint(name = "uk_review_criteria_review_criterion",
                    columnNames = {"review_id", "criterion"}))
    @Enumerated(EnumType.STRING)
    @Column(name = "criterion", nullable = false, length = 40)
    @BatchSize(size = 50)
    private Set<ReviewCriterion> criteria = new LinkedHashSet<>();

    @Column(columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(name = "moderation_status", nullable = false, length = 20)
    private ReviewModerationStatus moderationStatus = ReviewModerationStatus.VISIBLE;

    @Column(name = "editable_until", nullable = false, updatable = false)
    private Instant editableUntil;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Review(PurchaseOrder order, int rating, Collection<ReviewCriterion> criteria,
                  String content, Instant editableUntil) {
        this.order = Objects.requireNonNull(order, "Review order is required");
        this.productId = Objects.requireNonNull(order.getProductId(), "Order product is required");
        this.reviewerId = Objects.requireNonNull(order.getBuyerId(), "Order buyer is required");
        this.sellerId = Objects.requireNonNull(order.getSellerId(), "Order seller is required");
        this.editableUntil = Objects.requireNonNull(editableUntil, "Review edit deadline is required");
        update(rating, criteria, content);
    }

    public static Review create(PurchaseOrder order, int rating,
                                Collection<ReviewCriterion> criteria, String content,
                                Instant createdAt, Duration editWindow) {
        Objects.requireNonNull(createdAt, "Review creation time is required");
        Objects.requireNonNull(editWindow, "Review edit window is required");
        if (editWindow.isZero() || editWindow.isNegative()) {
            throw new IllegalArgumentException("Review edit window must be positive");
        }
        Review review = new Review(order, rating, criteria, content, createdAt.plus(editWindow));
        review.createdAt = createdAt;
        review.updatedAt = createdAt;
        return review;
    }

    public void update(int rating, Collection<ReviewCriterion> criteria, String content) {
        if (rating < 1 || rating > 5) {
            throw new IllegalArgumentException("Review rating must be between 1 and 5");
        }
        Set<ReviewCriterion> normalizedCriteria = normalizeCriteria(criteria);
        String normalizedContent = normalizeOptionalContent(content);
        this.rating = rating;
        this.criteria.clear();
        this.criteria.addAll(normalizedCriteria);
        this.content = normalizedContent;
    }

    public void hide() {
        this.moderationStatus = ReviewModerationStatus.HIDDEN;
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

    private String normalizeOptionalContent(String value) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim();
        if (normalized.length() > MAX_CONTENT_LENGTH) {
            throw new IllegalArgumentException("Review content must not exceed 2000 characters");
        }
        return normalized;
    }

    private Set<ReviewCriterion> normalizeCriteria(Collection<ReviewCriterion> values) {
        Set<ReviewCriterion> normalized = new LinkedHashSet<>();
        if (values != null) {
            values.forEach(value -> normalized.add(
                    Objects.requireNonNull(value, "Review criterion must not be null")));
        }
        return normalized;
    }
}
