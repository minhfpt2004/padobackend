package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.ListingTransition;
import com.oneforall.padobackend.entity.ProductModerationStatus;

import java.util.Objects;

/**
 * Pure domain policy for listing transitions and public availability.
 * Database locking, authorization and active-order checks belong to the
 * lifecycle application service introduced in the next implementation step.
 */
public final class ListingLifecyclePolicy {
    private ListingLifecyclePolicy() {
    }

    public static boolean canTransition(ListingStatus current, ListingTransition transition) {
        return transition.supports(current);
    }

    public static ListingStatus transition(ListingStatus current, ListingTransition transition) {
        Objects.requireNonNull(current, "current status is required");
        Objects.requireNonNull(transition, "transition is required");
        if (!canTransition(current, transition)) {
            throw new IllegalArgumentException(
                    "Cannot apply " + transition + " to listing in status " + current);
        }
        return transition.target();
    }

    public static boolean isPubliclyVisible(ListingStatus status,
                                            ProductModerationStatus moderationStatus) {
        return status == ListingStatus.PUBLISHED
                && moderationStatus == ProductModerationStatus.APPROVED;
    }

    public static boolean isPurchasable(ListingStatus status,
                                        ProductModerationStatus moderationStatus) {
        return isPubliclyVisible(status, moderationStatus);
    }

    public static boolean isPublicDetailVisible(ListingStatus status,
                                                ProductModerationStatus moderationStatus) {
        return (status == ListingStatus.PUBLISHED
                || status == ListingStatus.RESERVED
                || status == ListingStatus.SOLD)
                && moderationStatus == ProductModerationStatus.APPROVED;
    }

    public static boolean isOwnerEditable(ListingStatus status) {
        return status == ListingStatus.DRAFT
                || status == ListingStatus.PUBLISHED
                || status == ListingStatus.PAUSED;
    }

    public static boolean isTerminal(ListingStatus status) {
        return status == ListingStatus.SOLD || status == ListingStatus.ARCHIVED;
    }
}
