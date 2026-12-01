package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.CreateReviewRequest;
import com.oneforall.padobackend.dto.ReviewResponse;
import com.oneforall.padobackend.dto.ReviewPageResponse;
import com.oneforall.padobackend.dto.SellerReviewResponseDto;
import com.oneforall.padobackend.dto.UpdateReviewRequest;
import com.oneforall.padobackend.dto.UpsertSellerReviewResponseRequest;
import com.oneforall.padobackend.entity.TransactionNotification.Kind;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.PurchaseOrder;
import com.oneforall.padobackend.entity.Review;
import com.oneforall.padobackend.entity.ReviewModerationStatus;
import com.oneforall.padobackend.entity.SellerReviewResponse;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ForbiddenException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ReviewRepository;
import com.oneforall.padobackend.repository.SellerReviewResponseRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ReviewService {
    private static final Sort NEWEST_FIRST = Sort.by(
            Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final ReviewRepository reviews;
    private final SellerReviewResponseRepository responses;
    private final OrderRepository orders;
    private final UserRepository users;
    private final ReviewAggregateService aggregates;
    private final AuditService auditService;
    private final Duration editWindow;
    private final Clock clock;
    private final TransactionNotificationService notifications;

    public ReviewService(ReviewRepository reviews,
                         SellerReviewResponseRepository responses,
                         OrderRepository orders,
                         UserRepository users,
                         ReviewAggregateService aggregates,
                         AuditService auditService,
                         TransactionNotificationService notifications,
                         @Value("${app.review.edit-window-days:7}") long editWindowDays,
                         Clock clock) {
        if (editWindowDays < 1) {
            throw new IllegalArgumentException("Review edit window must be at least one day");
        }
        this.reviews = reviews;
        this.responses = responses;
        this.orders = orders;
        this.users = users;
        this.aggregates = aggregates;
        this.auditService = auditService;
        this.notifications = notifications;
        this.editWindow = Duration.ofDays(editWindowDays);
        this.clock = clock;
    }

    @Transactional
    public ReviewResponse create(Long orderId, CreateReviewRequest request, String email) {
        User actor = requireUser(email);
        PurchaseOrder order = orders.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        verifyParticipant(order, actor);
        if (!order.getBuyerId().equals(actor.getId())) {
            throw new ForbiddenException("Only the buyer can review this order");
        }
        if (order.getBuyerId().equals(order.getSellerId())) {
            throw new ConflictException("Buyer and seller must be different users");
        }
        if (order.getStatus() != OrderStatus.COMPLETED || order.getCompletedAt() == null) {
            throw new ConflictException("Only completed orders can be reviewed");
        }
        if (reviews.existsByOrderId(orderId)) {
            throw new ConflictException("This order has already been reviewed");
        }

        Instant now = clock.instant();
        Review saved = reviews.saveAndFlush(Review.create(
                order, request.rating(), request.criteria(), request.content(), now, editWindow));
        auditService.recordSuccess(AuditEventType.REVIEW_CREATED, actor,
                AuditTargetType.REVIEW, saved.getId(), auditMetadata(saved, null, saved.getRating()));
        notifications.enqueueActivity(saved.getSellerId(),
                Kind.REVIEW_RECEIVED,
                saved.getId().toString(), orderId, order.getProductTitle(), now);
        return ReviewResponse.from(saved, null, actor.getId(), now);
    }

    @Transactional(readOnly = true)
    public ReviewResponse findByOrder(Long orderId, String email) {
        User actor = requireUser(email);
        PurchaseOrder order = orders.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        verifyParticipant(order, actor);
        Review review = reviews.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));
        SellerReviewResponse response = responses.findByReviewId(review.getId()).orElse(null);
        return ReviewResponse.from(review, response, actor.getId(), clock.instant());
    }

    @Transactional(readOnly = true)
    public ReviewPageResponse listSellerReviews(Long sellerId, int page, int size,
                                                String viewerEmail) {
        if (!users.existsById(sellerId)) {
            throw new ResourceNotFoundException("Seller not found");
        }
        Long viewerId = viewerEmail == null
                ? null
                : users.findByEmailIgnoreCase(viewerEmail).map(User::getId).orElse(null);
        Page<Review> reviewPage = reviews.findBySellerIdAndModerationStatus(
                sellerId,
                ReviewModerationStatus.VISIBLE,
                PageRequest.of(page, size, NEWEST_FIRST));
        Map<Long, SellerReviewResponse> responseByReviewId = reviewPage.isEmpty()
                ? Map.of()
                : responses.findByReviewIdIn(
                                reviewPage.getContent().stream().map(Review::getId).toList()).stream()
                        .collect(Collectors.toMap(
                                response -> response.getReview().getId(), Function.identity()));
        Instant now = clock.instant();
        Page<ReviewResponse> responsePage = reviewPage.map(review -> ReviewResponse.from(
                review, responseByReviewId.get(review.getId()), viewerId, now));
        SellerRatingSnapshot rating = aggregates.summarize(sellerId);
        return ReviewPageResponse.from(
                sellerId, rating.ratingAverage(), rating.reviewCount(), responsePage);
    }

    @Transactional
    public ReviewResponse update(Long reviewId, UpdateReviewRequest request, String email) {
        User actor = requireUser(email);
        Review review = reviews.findById(reviewId)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));
        verifyParticipant(review, actor);
        if (!review.getReviewerId().equals(actor.getId())) {
            throw new ForbiddenException("Only the buyer can update this review");
        }
        if (review.getModerationStatus() != ReviewModerationStatus.VISIBLE) {
            throw new ConflictException("Hidden reviews cannot be updated");
        }
        Instant now = clock.instant();
        if (!now.isBefore(review.getEditableUntil())) {
            throw new ConflictException("The review edit window has expired");
        }
        requireVersion(request.version(), review.getVersion(), "Review");

        int ratingBefore = review.getRating();
        review.update(request.rating(), request.criteria(), request.content());
        Review saved = reviews.saveAndFlush(review);
        auditService.recordSuccess(AuditEventType.REVIEW_UPDATED, actor,
                AuditTargetType.REVIEW, saved.getId(),
                auditMetadata(saved, ratingBefore, saved.getRating()));
        SellerReviewResponse response = responses.findByReviewId(saved.getId()).orElse(null);
        return ReviewResponse.from(saved, response, actor.getId(), now);
    }

    @Transactional
    public SellerReviewResponseDto upsertResponse(
            Long reviewId, UpsertSellerReviewResponseRequest request, String email) {
        User actor = requireUser(email);
        Review review = reviews.findByIdForUpdate(reviewId)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));
        verifyParticipant(review, actor);
        if (!review.getSellerId().equals(actor.getId())) {
            throw new ForbiddenException("Only the seller can respond to this review");
        }
        if (review.getModerationStatus() != ReviewModerationStatus.VISIBLE) {
            throw new ConflictException("Hidden reviews cannot receive a response");
        }

        SellerReviewResponse response = responses.findByReviewId(reviewId).orElse(null);
        boolean creating = response == null;
        if (creating) {
            if (request.version() != null) {
                throw new ConflictException("Seller response does not exist yet");
            }
            response = new SellerReviewResponse(review, actor.getId(), request.content());
        } else {
            if (request.version() == null) {
                throw new ConflictException("Seller response version is required");
            }
            requireVersion(request.version(), response.getVersion(), "Seller response");
            response.updateContent(request.content());
        }
        SellerReviewResponse saved = responses.saveAndFlush(response);
        auditService.recordSuccess(
                creating ? AuditEventType.REVIEW_RESPONSE_CREATED
                        : AuditEventType.REVIEW_RESPONSE_UPDATED,
                actor, AuditTargetType.REVIEW, review.getId(),
                auditMetadata(review, null, null));
        if (creating) {
            notifications.enqueueActivity(review.getReviewerId(),
                    Kind.REVIEW_REPLIED,
                    saved.getId().toString(), review.getOrder().getId(), null, saved.getCreatedAt());
        }
        return SellerReviewResponseDto.from(saved);
    }

    private User requireUser(String email) {
        return users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private void verifyParticipant(PurchaseOrder order, User actor) {
        if (!order.getBuyerId().equals(actor.getId()) && !order.getSellerId().equals(actor.getId())) {
            throw new ResourceNotFoundException("Order not found");
        }
    }

    private void verifyParticipant(Review review, User actor) {
        if (!review.getReviewerId().equals(actor.getId()) && !review.getSellerId().equals(actor.getId())) {
            throw new ResourceNotFoundException("Review not found");
        }
    }

    private void requireVersion(Long requested, long current, String resource) {
        if (requested == null || requested.longValue() != current) {
            throw new ConflictException(resource + " version is stale");
        }
    }

    private Map<String, Object> auditMetadata(Review review,
                                               Integer ratingBefore,
                                               Integer ratingAfter) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("orderId", review.getOrder().getId());
        metadata.put("productId", review.getProductId());
        metadata.put("reviewerId", review.getReviewerId());
        metadata.put("sellerId", review.getSellerId());
        if (ratingBefore != null) metadata.put("ratingBefore", ratingBefore);
        if (ratingAfter != null) metadata.put("ratingAfter", ratingAfter);
        return metadata;
    }
}
