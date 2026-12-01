package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.ProductRequest;
import com.oneforall.padobackend.dto.ProductResponse;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.ListingStatus;
import com.oneforall.padobackend.entity.Product;
import com.oneforall.padobackend.entity.ProductModerationStatus;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ForbiddenException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.repository.FavoriteRepository;
import com.oneforall.padobackend.repository.OrderRepository;
import com.oneforall.padobackend.repository.ProductRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Comparator;
import java.util.Map;

@Service
public class ProductService {
    private static final List<OrderStatus> PROTECTED_ORDER_STATUSES =
            List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.COMPLETED);
    private static final List<ListingStatus> PUBLIC_DETAIL_STATUSES =
            List.of(ListingStatus.PUBLISHED, ListingStatus.RESERVED, ListingStatus.SOLD);

    private final ProductRepository products;
    private final UserRepository users;
    private final OrderRepository orders;
    private final FavoriteRepository favorites;
    private final ProductResponseAssembler responseAssembler;
    private final AuditService auditService;
    private final Clock clock;

    public ProductService(ProductRepository products, UserRepository users, OrderRepository orders,
                          FavoriteRepository favorites, ProductResponseAssembler responseAssembler,
                          AuditService auditService, Clock clock) {
        this.products = products;
        this.users = users;
        this.orders = orders;
        this.favorites = favorites;
        this.responseAssembler = responseAssembler;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> findAll(String viewerEmail) {
        Instant now = clock.instant();
        List<Product> visible = products.findAllPublic(
                ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, now);
        return responseAssembler.toResponses(visible, viewerEmail);
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> findNearby(double latitude, double longitude, double radiusKm,
                                            int limit, String viewerEmail) {
        validateNearbyRequest(latitude, longitude, radiusKm, limit);
        Instant now = clock.instant();
        List<Product> nearby = products.findAllPublic(
                        ListingStatus.PUBLISHED, ProductModerationStatus.APPROVED, now).stream()
                .filter(product -> product.getLatitude() != null && product.getLongitude() != null)
                .map(product -> new ProductDistance(product, distanceKm(
                        latitude, longitude, product.getLatitude(), product.getLongitude())))
                .filter(item -> item.distanceKm() <= radiusKm)
                .sorted(nearbyRanking(now))
                .limit(limit)
                .map(ProductDistance::product)
                .toList();
        return responseAssembler.toResponses(nearby, viewerEmail);
    }

    @Transactional(readOnly = true)
    public ProductResponse findById(Long id, String viewerEmail) {
        Product product = products.findVisibleDetailById(
                        id, PUBLIC_DETAIL_STATUSES, ProductModerationStatus.APPROVED)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        return responseAssembler.toResponse(product, viewerEmail);
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> findMine(String email) {
        User user = requireUser(email);
        return responseAssembler.toResponses(
                products.findByOwnerIdOrderByCreatedAtDesc(user.getId()), email);
    }

    @Transactional
    public ProductResponse create(ProductRequest request, String email) {
        return create(request, email, ListingStatus.PUBLISHED);
    }

    @Transactional
    public ProductResponse createDraft(ProductRequest request, String email) {
        return create(request, email, ListingStatus.DRAFT);
    }

    private ProductResponse create(ProductRequest request, String email, ListingStatus initialStatus) {
        Product product = new Product();
        User actor = requireUser(email);
        product.setOwner(actor);
        apply(product, request);
        product.setListingStatus(initialStatus);
        product.setSold(false);
        Product saved = products.save(product);
        AuditEventType eventType = initialStatus == ListingStatus.DRAFT
                ? AuditEventType.PRODUCT_DRAFT_CREATED
                : AuditEventType.PRODUCT_CREATED;
        auditService.recordSuccess(eventType, actor,
                AuditTargetType.PRODUCT, saved.getId(), productMetadata(saved));
        return responseAssembler.toResponse(saved, email);
    }

    @Transactional
    public ProductResponse update(Long id, ProductRequest request, String email) {
        Product product = requireProduct(id);
        User actor = requireUser(email);
        verifyOwnerOrAdmin(product, actor);
        verifyNoProtectedOrder(product);
        if (!ListingLifecyclePolicy.isOwnerEditable(product.getListingStatus())) {
            throw new ConflictException("Product in status " + product.getListingStatus()
                    + " cannot be edited");
        }
        apply(product, request);
        Product saved = products.save(product);
        auditService.recordSuccess(AuditEventType.PRODUCT_UPDATED, actor,
                AuditTargetType.PRODUCT, saved.getId(), productMetadata(saved));
        return responseAssembler.toResponse(saved, email);
    }

    @Transactional
    public void delete(Long id, String email) {
        Product product = requireProduct(id);
        User actor = requireUser(email);
        verifyOwnerOrAdmin(product, actor);
        verifyNoProtectedOrder(product);
        Map<String, Object> metadata = productMetadata(product);
        favorites.deleteAllByProductId(product.getId());
        products.delete(product);
        auditService.recordSuccess(AuditEventType.PRODUCT_DELETED, actor,
                AuditTargetType.PRODUCT, product.getId(), metadata);
    }

    private Product requireProduct(Long id) {
        return products.findById(id).orElseThrow(() -> new ResourceNotFoundException("Product not found"));
    }

    private User requireUser(String email) {
        return users.findByEmailIgnoreCase(email).orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private void verifyOwnerOrAdmin(Product product, User actor) {
        if (actor.getRole() != Role.ADMIN && !product.getOwner().getId().equals(actor.getId())) {
            throw new ForbiddenException("You can only modify your own products");
        }
    }

    private void verifyNoProtectedOrder(Product product) {
        if (orders.existsByProductIdAndStatusIn(product.getId(), PROTECTED_ORDER_STATUSES)) {
            throw new ConflictException(
                    "Product with an active or completed order cannot be modified or deleted");
        }
    }

    private void apply(Product product, ProductRequest request) {
        if ((request.latitude() == null) != (request.longitude() == null)) {
            throw new BadRequestException("Product location requires both latitude and longitude or neither");
        }
        product.setTitle(request.title().trim());
        product.setBrand(request.brand().trim());
        product.setCategory(request.category().trim());
        product.setSize(request.size().trim());
        product.setColor(request.color().trim());
        product.setCondition(request.condition().trim());
        product.setPrice(request.price());
        product.setOriginalPrice(request.originalPrice());
        product.setShippingFee(request.shippingFee());
        product.setDescription(request.description().trim());
        product.setReason(request.reason() == null ? null : request.reason().trim());
        product.setSellerLocation(request.sellerLocation().trim());
        product.setLatitude(request.latitude());
        product.setLongitude(request.longitude());
        product.getImages().clear();
        product.getImages().addAll(request.images());
        product.getDeliveryOptions().clear();
        product.getDeliveryOptions().addAll(request.deliveryOptions());
    }

    private Map<String, Object> productMetadata(Product product) {
        return Map.of(
                "title", product.getTitle(),
                "ownerUserId", product.getOwner().getId(),
                "sold", product.isSold(),
                "listingStatus", product.getListingStatus().name(),
                "moderationStatus", product.getModerationStatus().name()
        );
    }

    private void validateNearbyRequest(double latitude, double longitude, double radiusKm, int limit) {
        if (!Double.isFinite(latitude) || latitude < -90 || latitude > 90
                || !Double.isFinite(longitude) || longitude < -180 || longitude > 180) {
            throw new BadRequestException("Invalid location coordinates");
        }
        if (!Double.isFinite(radiusKm) || radiusKm <= 0 || radiusKm > 200) {
            throw new BadRequestException("Nearby radius must be between 0 and 200 km");
        }
        if (limit < 1 || limit > 100) throw new BadRequestException("Nearby result limit must be between 1 and 100");
    }

    private double distanceKm(double latitudeA, double longitudeA, double latitudeB, double longitudeB) {
        double latitudeDelta = Math.toRadians(latitudeB - latitudeA);
        double longitudeDelta = Math.toRadians(longitudeB - longitudeA);
        double value = Math.sin(latitudeDelta / 2) * Math.sin(latitudeDelta / 2)
                + Math.cos(Math.toRadians(latitudeA)) * Math.cos(Math.toRadians(latitudeB))
                * Math.sin(longitudeDelta / 2) * Math.sin(longitudeDelta / 2);
        return 6371 * 2 * Math.asin(Math.sqrt(Math.min(1, Math.max(0, value))));
    }

    private Comparator<ProductDistance> nearbyRanking(Instant now) {
        Comparator<Instant> newestFirst = Comparator.nullsLast(Comparator.reverseOrder());
        return Comparator.<ProductDistance, Boolean>comparing(
                        item -> isActiveBoost(item.product(), now), Comparator.reverseOrder())
                .thenComparingDouble(ProductDistance::distanceKm)
                .thenComparing(item -> activeBoostDeadline(item.product(), now), newestFirst)
                .thenComparing(item -> item.product().getCreatedAt(), newestFirst)
                .thenComparing(item -> item.product().getId(), Comparator.reverseOrder());
    }

    private boolean isActiveBoost(Product product, Instant now) {
        return product.getBoostedUntil() != null && product.getBoostedUntil().isAfter(now);
    }

    private Instant activeBoostDeadline(Product product, Instant now) {
        return isActiveBoost(product, now) ? product.getBoostedUntil() : null;
    }

    private record ProductDistance(Product product, double distanceKm) {
    }
}
