package com.oneforall.padobackend.entity;

/**
 * Commercial lifecycle of a product listing.
 *
 * <p>Moderation is deliberately modeled separately by
 * {@link ProductModerationStatus}; a reserved or sold listing can still be
 * rejected without losing its commercial state.</p>
 */
public enum ListingStatus {
    DRAFT,
    PUBLISHED,
    PAUSED,
    RESERVED,
    SOLD,
    ARCHIVED
}
