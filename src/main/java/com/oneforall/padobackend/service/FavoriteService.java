package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.FavoriteItemResponse;
import com.oneforall.padobackend.dto.FavoritePageResponse;
import com.oneforall.padobackend.dto.FavoriteStateResponse;
import com.oneforall.padobackend.dto.ProductResponse;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.Favorite;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.FavoriteRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Service
public class FavoriteService {
    private static final List<ListingStatus> PUBLIC_DETAIL_STATUSES =
            List.of(ListingStatus.PUBLISHED, ListingStatus.RESERVED, ListingStatus.SOLD);
    private static final Sort NEWEST_FIRST = Sort.by(
            Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final FavoriteRepository favorites;
    private final ProductRepository products;
    private final UserRepository users;
    private final ProductResponseAssembler responseAssembler;
    private final AuditService auditService;

    public FavoriteService(FavoriteRepository favorites, ProductRepository products,
                           UserRepository users, ProductResponseAssembler responseAssembler,
                           AuditService auditService) {
        this.favorites = favorites;
        this.products = products;
        this.users = users;
        this.responseAssembler = responseAssembler;
        this.auditService = auditService;
    }

    @Transactional
    public FavoriteStateResponse add(Long productId, String email) {
        User user = requireUser(email);
        Product product = products.findByIdForUpdate(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        if (!ListingLifecyclePolicy.isPublicDetailVisible(
                product.getListingStatus(), product.getModerationStatus())
                || product.isModerationHidden()) {
            throw new ResourceNotFoundException("Product not found");
        }
        if (product.getOwner().getId().equals(user.getId())) {
            throw new ConflictException("You cannot favorite your own product");
        }

        if (!favorites.existsByUserIdAndProductId(user.getId(), productId)) {
            Favorite favorite = favorites.saveAndFlush(new Favorite(user, product));
            FavoriteStateResponse response = state(productId, true);
            recordChange(AuditEventType.FAVORITE_ADDED, favorite.getId(), product, user, response);
            return response;
        }
        return state(productId, true);
    }

    @Transactional
    public FavoriteStateResponse remove(Long productId, String email) {
        User user = requireUser(email);
        return products.findByIdForUpdate(productId)
                .map(product -> {
                    Favorite favorite = favorites.findByUserIdAndProductId(user.getId(), productId).orElse(null);
                    if (favorite != null) {
                        Long favoriteId = favorite.getId();
                        favorites.delete(favorite);
                        favorites.flush();
                        FavoriteStateResponse response = state(productId, false);
                        recordChange(AuditEventType.FAVORITE_REMOVED, favoriteId, product, user, response);
                        return response;
                    }
                    return state(productId, false);
                })
                .orElseGet(() -> new FavoriteStateResponse(productId, 0, false));
    }

    @Transactional(readOnly = true)
    public FavoritePageResponse list(String email, int page, int size) {
        Page<Favorite> favoritesPage = favorites.findVisibleByUserEmail(
                email, PUBLIC_DETAIL_STATUSES, ProductModerationStatus.APPROVED,
                PageRequest.of(page, size, NEWEST_FIRST));
        Map<Long, ProductResponse> productResponses = responseAssembler.toResponseMap(
                favoritesPage.getContent().stream().map(Favorite::getProduct).toList(), email);
        Page<FavoriteItemResponse> responsePage = favoritesPage.map(favorite ->
                new FavoriteItemResponse(favorite.getCreatedAt(),
                        productResponses.get(favorite.getProduct().getId())));
        return FavoritePageResponse.from(responsePage);
    }

    private FavoriteStateResponse state(Long productId, boolean favorited) {
        return new FavoriteStateResponse(productId, favorites.countByProductId(productId), favorited);
    }

    private void recordChange(AuditEventType eventType, Long favoriteId, Product product,
                              User actor, FavoriteStateResponse response) {
        auditService.recordSuccess(eventType, actor, AuditTargetType.FAVORITE, favoriteId, Map.of(
                "productId", product.getId(),
                "ownerUserId", product.getOwner().getId(),
                "favoriteCountAfter", response.favoriteCount()
        ));
    }

    private User requireUser(String email) {
        return users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}
