package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.dto.CreateOrderRequest;
import com.oneforall.padobackend.entity.AppSchemaMigration;
import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.OrderStatus;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.FinancialTransactionRepository;
import com.oneforall.padobackend.repository.MembershipPlanRepository;
import com.oneforall.padobackend.repository.TransactionNotificationRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.service.FinancialTransactionService.CreationKey;
import com.oneforall.padobackend.service.OrderService;
import com.oneforall.padobackend.service.ProductBoostService;
import com.oneforall.padobackend.service.ProductService;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;

@Service
public class MarketplaceSeedService {
    static final String MARKER = "SEED:" + MarketplaceSeedFixture.BATCH_ID;
    static final String PRESENTATION_MARKER = MARKER + ":PRESENTATION";

    private final Environment environment;
    private final JdbcTemplate jdbc;
    private final MembershipPlanRepository plans;
    private final AppSchemaMigrationRepository migrations;
    private final UserRepository users;
    private final FinancialTransactionRepository ledger;
    private final BoostLedgerRepository boosts;
    private final TransactionNotificationRepository notifications;
    private final ProductService products;
    private final OrderService orders;
    private final ProductBoostService productBoost;
    private final Clock clock;

    public MarketplaceSeedService(Environment environment, JdbcTemplate jdbc, MembershipPlanRepository plans,
                                  AppSchemaMigrationRepository migrations, UserRepository users,
                                  FinancialTransactionRepository ledger, BoostLedgerRepository boosts,
                                  TransactionNotificationRepository notifications, ProductService products,
                                  OrderService orders, ProductBoostService productBoost, Clock clock) {
        this.environment = environment;
        this.jdbc = jdbc;
        this.plans = plans;
        this.migrations = migrations;
        this.users = users;
        this.ledger = ledger;
        this.boosts = boosts;
        this.notifications = notifications;
        this.products = products;
        this.orders = orders;
        this.productBoost = productBoost;
        this.clock = clock;
    }

    @Transactional
    public Result seed() {
        if (!environment.matchesProfiles("(local | demo) & !prod & !production")) {
            throw new IllegalStateException("MARKETPLACE_SEED_ENABLED requires a local or demo profile");
        }
        String url = jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getURL());
        if (!MembershipAccountSeedService.isLocalDatabase(url)) {
            throw new IllegalStateException("Marketplace seed requires a loopback PostgreSQL or in-memory H2 database");
        }
        return seedBatch(true);
    }

    @Transactional
    Result seedExistingBatch() {
        return seedBatch(false);
    }

    private Result seedBatch(boolean refreshLocalCopy) {
        // Share the membership seed's catalog lock before reading either batch marker.
        if (plans.findByCodeInOrderByCodeAsc(List.of("FREE")).isEmpty()
                || !migrations.existsById(MembershipTransactionSeedService.PAYMENTS_MARKER)) {
            throw new IllegalStateException("Marketplace seed requires the completed membership seed batch");
        }
        var activities = MarketplaceSeedFixture.activities();
        var emails = activities.stream().flatMap(activity -> Stream.of(
                activity.buyer().email(), activity.seller().email())).distinct().toList();
        var accounts = users.findByCanonicalEmails(emails)
                .stream().collect(toMap(User::getEmail, identity()));
        if (activities.stream().anyMatch(activity -> !accounts.containsKey(activity.buyer().email())
                || !accounts.containsKey(activity.seller().email()))) {
            throw new IllegalStateException("Marketplace seed accounts are missing");
        }
        var orderKeys = activities.stream().map(activity -> orderScope(activity.number(),
                accounts.get(activity.buyer().email()).getId())).toList();
        var orderRows = ledger.findByIdempotencyKeyIn(orderKeys);
        var boostRows = boosts.findByOperationKeyStartingWith(MarketplaceSeedFixture.BOOST_KEY_PREFIX);
        int orderCount = orderRows.size();
        int boostCount = boostRows.size();
        if (migrations.existsById(MARKER)) {
            if (orderCount != activities.size() || boostCount != activities.size()) {
                throw new IllegalStateException("Marketplace seed counts differ from the recorded batch");
            }
            if (refreshLocalCopy && !migrations.existsById(PRESENTATION_MARKER)) {
                var ordersByScope = orderRows.stream().collect(toMap(FinancialTransaction::getIdempotencyKey, identity()));
                var boostsByKey = boostRows.stream().collect(toMap(BoostLedgerEntry::getOperationKey, identity()));
                for (var activity : activities) {
                    var buyer = accounts.get(activity.buyer().email());
                    var seller = accounts.get(activity.seller().email());
                    refreshActivity(activity, buyer, seller, ordersByScope.get(orderScope(activity.number(), buyer.getId())),
                            boostsByKey.get(boostKey(activity.number())));
                }
                recordPresentation();
            }
            return new Result(0, 0, 0);
        }
        if (orderCount != 0 || boostCount != 0) {
            throw new IllegalStateException("Marketplace seed found rows without its batch marker");
        }

        int listingCount = 0;
        for (var activity : activities) {
            String sellerEmail = activity.seller().email();
            long listingId = products.create(activity.listing().request(), sellerEmail).id();
            long boostListingId = listingId;
            listingCount++;
            if (!activity.listing().equals(activity.boostListing())) {
                boostListingId = products.create(activity.boostListing().request(), sellerEmail).id();
                listingCount++;
            }
            var boost = productBoost.boostProduct(boostListingId, sellerEmail, boostKey(activity.number()));
            notifications.archiveUnpublishedBoost(boost.ledgerEntryId(), clock.instant());
            placeOrder(activity, accounts.get(activity.buyer().email()), listingId);
        }
        migrations.save(new AppSchemaMigration(MARKER, clock.instant(),
                "Simulated %d orders and %d uses of credited Boost".formatted(activities.size(), activities.size())));
        if (refreshLocalCopy) recordPresentation();
        return new Result(activities.size(), activities.size(), listingCount);
    }

    private void recordPresentation() {
        migrations.save(new AppSchemaMigration(PRESENTATION_MARKER, clock.instant(), "Refined marketplace listing and order copy"));
    }

    private void refreshActivity(MarketplaceSeedFixture.Activity activity, User buyer, User seller,
                                 FinancialTransaction transaction, BoostLedgerEntry boost) {
        if (transaction.getReferenceType() != TransactionReferenceType.ORDER
                || !buyer.getId().equals(transaction.getBuyerId()) || !seller.getId().equals(transaction.getSellerId())
                || boost == null || !seller.getId().equals(boost.getUserId())) {
            throw new IllegalStateException("Marketplace seed links differ for activity " + activity.number());
        }
        long orderId = transaction.getReferenceId();
        Long productId = jdbc.queryForObject("""
                select product_id from purchase_orders where id = ? and buyer_id = ? and seller_id = ?
                """, Long.class, orderId, buyer.getId(), seller.getId());
        if (productId == null) throw new IllegalStateException("Marketplace seed listing is missing");
        refreshListing(productId, seller.getId(), activity.listing());
        if (!activity.listing().equals(activity.boostListing())) {
            refreshListing(boost.getProductId(), seller.getId(), activity.boostListing());
        }
        var previous = orderRequest(activity, buyer, productId, true);
        var current = orderRequest(activity, buyer, productId, false);
        String originalFingerprint = orderFingerprint(activity.number(), buyer.getId(), previous);
        if (!originalFingerprint.equals(transaction.getRequestFingerprint())) return;
        int changed = jdbc.update("""
                update purchase_orders set delivery_address = ?, note = ?
                where id = ? and buyer_phone = ? and note = ?
                    and delivery_address is not distinct from ?
                """, current.deliveryAddress(), current.note(), orderId, previous.buyerPhone(), previous.note(),
                previous.deliveryAddress());
        if (changed == 1 && jdbc.update("""
                update financial_transactions set request_fingerprint = ?, version = version + 1
                where id = ? and request_fingerprint = ?
                """, orderFingerprint(activity.number(), buyer.getId(), current), transaction.getId(), originalFingerprint) != 1) {
            throw new IllegalStateException("Marketplace seed request changed while it was being refreshed");
        }
    }

    private void refreshListing(long productId, long sellerId, MarketplaceSeedFixture.Listing listing) {
        var request = listing.request();
        jdbc.update("""
                update products set description = ?, reason = ?, version = version + 1
                where id = ? and owner_id = ? and title = ? and description = ? and reason = ?
                """, request.description(), request.reason(), productId, sellerId, request.title(),
                listing.previousDescription(), listing.previousReason());
    }

    static String orderFingerprint(int number, long buyerId, CreateOrderRequest request) {
        return CreationKey.from(TransactionReferenceType.ORDER, buyerId,
                MarketplaceSeedFixture.ORDER_KEY_PREFIX + number, request.productId(), request.deliveryType(),
                request.buyerName(), request.buyerPhone(), request.deliveryAddress(), request.meetupLocation(),
                request.note(), request.buyerLatitude(), request.buyerLongitude()).fingerprint();
    }

    private void placeOrder(MarketplaceSeedFixture.Activity activity, User buyer, long listingId) {
        var request = orderRequest(activity, buyer, listingId, false);
        var order = orders.create(request, buyer.getEmail(), MarketplaceSeedFixture.ORDER_KEY_PREFIX + activity.number());
        if (activity.status() == OrderStatus.CONFIRMED || activity.status() == OrderStatus.COMPLETED) {
            orders.updateStatus(order.id(), OrderStatus.CONFIRMED, activity.seller().email(), null);
        }
        if (activity.status() == OrderStatus.COMPLETED) {
            orders.updateStatus(order.id(), OrderStatus.COMPLETED, buyer.getEmail(), null);
        }
        if (activity.status() == OrderStatus.CANCELLED) {
            orders.updateStatus(order.id(), OrderStatus.CANCELLED, buyer.getEmail(), "Mình xin hủy vì đổi lịch nhận đồ.");
        }
        notifications.archiveUnpublished(order.transaction().id(), clock.instant());
    }

    static CreateOrderRequest orderRequest(MarketplaceSeedFixture.Activity activity, User buyer, long listingId,
                                           boolean previous) {
        boolean ship = activity.deliveryType() == DeliveryType.SHIP;
        var market = activity.market();
        String receivingPoint = previous ? "Điểm nhận mẫu" : market.receivingPoint();
        String note = previous ? (ship ? "Nhắn mình trước khi giao nhé." : "Mình rảnh sau 18h, hẹn trước giúp mình nhé.")
                : activity.buyerNote();
        return new CreateOrderRequest(listingId, activity.deliveryType(), buyer.getDisplayName(),
                String.format(Locale.ROOT, "000000%04d", activity.number()),
                ship ? receivingPoint + ", " + market.label() : null,
                ship ? null : market.meetup() + ", " + market.label(),
                note,
                market.latitude() - 0.006, market.longitude() + 0.004);
    }

    static String orderScope(int number, long buyerId) {
        return CreationKey.from(TransactionReferenceType.ORDER, buyerId,
                MarketplaceSeedFixture.ORDER_KEY_PREFIX + number).scope();
    }

    static String boostKey(int number) {
        return MarketplaceSeedFixture.BOOST_KEY_PREFIX + number;
    }

    public record Result(int createdOrders, int usedBoosts, int createdListings) {}
}
