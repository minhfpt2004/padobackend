package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.ListingTransition;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ListingLifecyclePolicyTests {
    @Test
    void supportsTheApprovedTransitionMatrix() {
        Map<ListingTransition, ListingStatus> sources = Map.of(
                ListingTransition.PUBLISH, ListingStatus.DRAFT,
                ListingTransition.PAUSE, ListingStatus.PUBLISHED,
                ListingTransition.REPUBLISH, ListingStatus.PAUSED,
                ListingTransition.ARCHIVE, ListingStatus.PUBLISHED,
                ListingTransition.RESERVE, ListingStatus.PUBLISHED,
                ListingTransition.COMPLETE_SALE, ListingStatus.RESERVED,
                ListingTransition.RELEASE_RESERVATION, ListingStatus.RESERVED
        );

        sources.forEach((transition, source) ->
                assertThat(ListingLifecyclePolicy.transition(source, transition))
                        .isEqualTo(transition.target()));

        assertThat(ListingLifecyclePolicy.transition(ListingStatus.DRAFT, ListingTransition.ARCHIVE))
                .isEqualTo(ListingStatus.ARCHIVED);
        assertThat(ListingLifecyclePolicy.transition(ListingStatus.PAUSED, ListingTransition.ARCHIVE))
                .isEqualTo(ListingStatus.ARCHIVED);
    }

    @Test
    void rejectsTransitionsOutsideTheApprovedMatrix() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> ListingLifecyclePolicy.transition(
                        ListingStatus.SOLD, ListingTransition.REPUBLISH));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> ListingLifecyclePolicy.transition(
                        ListingStatus.DRAFT, ListingTransition.RESERVE));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> ListingLifecyclePolicy.transition(
                        ListingStatus.PUBLISHED, ListingTransition.COMPLETE_SALE));
    }

    @Test
    void onlyApprovedPublishedListingsArePublicAndPurchasable() {
        for (ListingStatus status : ListingStatus.values()) {
            boolean expected = status == ListingStatus.PUBLISHED;
            assertThat(ListingLifecyclePolicy.isPubliclyVisible(
                    status, ProductModerationStatus.APPROVED)).isEqualTo(expected);
            assertThat(ListingLifecyclePolicy.isPurchasable(
                    status, ProductModerationStatus.APPROVED)).isEqualTo(expected);
            assertThat(ListingLifecyclePolicy.isPubliclyVisible(
                    status, ProductModerationStatus.REJECTED)).isFalse();
            assertThat(ListingLifecyclePolicy.isPurchasable(
                    status, ProductModerationStatus.REJECTED)).isFalse();
        }
    }

    @Test
    void publicDetailAlsoAllowsApprovedReservedAndSoldListings() {
        for (ListingStatus status : ListingStatus.values()) {
            boolean expected = status == ListingStatus.PUBLISHED
                    || status == ListingStatus.RESERVED
                    || status == ListingStatus.SOLD;
            assertThat(ListingLifecyclePolicy.isPublicDetailVisible(
                    status, ProductModerationStatus.APPROVED)).isEqualTo(expected);
            assertThat(ListingLifecyclePolicy.isPublicDetailVisible(
                    status, ProductModerationStatus.REJECTED)).isFalse();
        }
    }

    @Test
    void identifiesOwnerEditableAndTerminalStates() {
        assertThat(ListingLifecyclePolicy.isOwnerEditable(ListingStatus.DRAFT)).isTrue();
        assertThat(ListingLifecyclePolicy.isOwnerEditable(ListingStatus.PUBLISHED)).isTrue();
        assertThat(ListingLifecyclePolicy.isOwnerEditable(ListingStatus.PAUSED)).isTrue();
        assertThat(ListingLifecyclePolicy.isOwnerEditable(ListingStatus.RESERVED)).isFalse();
        assertThat(ListingLifecyclePolicy.isTerminal(ListingStatus.SOLD)).isTrue();
        assertThat(ListingLifecyclePolicy.isTerminal(ListingStatus.ARCHIVED)).isTrue();
        assertThat(ListingLifecyclePolicy.isTerminal(ListingStatus.PUBLISHED)).isFalse();
    }

    @Test
    void attributesOwnerAndOrderDrivenCommandsExplicitly() {
        assertThat(ListingTransition.PUBLISH.authority()).isEqualTo(ListingTransition.Authority.OWNER);
        assertThat(ListingTransition.PAUSE.authority()).isEqualTo(ListingTransition.Authority.OWNER);
        assertThat(ListingTransition.REPUBLISH.authority()).isEqualTo(ListingTransition.Authority.OWNER);
        assertThat(ListingTransition.ARCHIVE.authority()).isEqualTo(ListingTransition.Authority.OWNER);
        assertThat(ListingTransition.RESERVE.authority()).isEqualTo(ListingTransition.Authority.ORDER);
        assertThat(ListingTransition.COMPLETE_SALE.authority()).isEqualTo(ListingTransition.Authority.ORDER);
        assertThat(ListingTransition.RELEASE_RESERVATION.authority()).isEqualTo(ListingTransition.Authority.ORDER);
    }
}
