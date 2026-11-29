package com.oneforall.padobackend.entity;

import java.util.EnumSet;
import java.util.Set;

/**
 * Explicit commands that are allowed to change a listing's commercial state.
 * Clients must invoke commands rather than submit an arbitrary target status.
 */
public enum ListingTransition {
    PUBLISH(Authority.OWNER, ListingStatus.PUBLISHED, ListingStatus.DRAFT),
    PAUSE(Authority.OWNER, ListingStatus.PAUSED, ListingStatus.PUBLISHED),
    REPUBLISH(Authority.OWNER, ListingStatus.PUBLISHED, ListingStatus.PAUSED),
    ARCHIVE(Authority.OWNER, ListingStatus.ARCHIVED,
            ListingStatus.DRAFT, ListingStatus.PUBLISHED, ListingStatus.PAUSED),
    RESERVE(Authority.ORDER, ListingStatus.RESERVED, ListingStatus.PUBLISHED),
    COMPLETE_SALE(Authority.ORDER, ListingStatus.SOLD, ListingStatus.RESERVED),
    RELEASE_RESERVATION(Authority.ORDER, ListingStatus.PUBLISHED, ListingStatus.RESERVED);

    private final Authority authority;
    private final ListingStatus target;
    private final Set<ListingStatus> sources;

    ListingTransition(Authority authority, ListingStatus target, ListingStatus... sources) {
        this.authority = authority;
        this.target = target;
        this.sources = EnumSet.copyOf(Set.of(sources));
    }

    public Authority authority() {
        return authority;
    }

    public ListingStatus target() {
        return target;
    }

    public boolean supports(ListingStatus source) {
        return sources.contains(source);
    }

    public enum Authority {
        OWNER,
        ORDER
    }
}
