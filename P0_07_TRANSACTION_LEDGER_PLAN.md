# P0-07 — Sổ giao dịch tập trung và timeout

Trạng thái: ✅ Phase 7 hoàn thành ngày 2026-12-01. Bước tiếp theo là Phase 8.

## 1. Mục tiêu

Xây dựng một nguồn dữ liệu giao dịch duy nhất để:

- Người mua xem được các giao dịch mua của mình.
- Người bán xem được các giao dịch liên quan đến sản phẩm của mình.
- Admin xem và đối soát được toàn bộ giao dịch.
- Mọi bên nhìn thấy cùng mã giao dịch, số tiền và trạng thái.
- Giao dịch chờ quá thời hạn tự chuyển sang thất bại do timeout.
- Mọi thay đổi trạng thái đều có timeline và audit.
- Dashboard admin tính số liệu từ giao dịch thật, không dùng giá hard-code.

Không tạo ba bản ghi giao dịch riêng cho buyer, seller và admin. Database chỉ lưu một giao dịch chuẩn; API áp dụng phân quyền để tạo các góc nhìn phù hợp cho từng vai trò.

## 2. Hiện trạng cần xử lý

- `PurchaseOrder` đã lưu `itemPrice`, `shippingFee`, `totalAmount`, buyer và seller nhưng chưa có payment/transaction state độc lập.
- Order hiện có các trạng thái `PENDING`, `CONFIRMED`, `COMPLETED`, `CANCELLED`.
- Payment gói hội viên được lưu riêng trong `MembershipPayment`.
- API admin payment trả toàn bộ nhưng UI admin chỉ render 20 bản ghi gần nhất.
- Admin chưa có API/màn hình xem toàn bộ giao dịch đơn hàng.
- Dashboard MRR đang tính từ số user nhân với giá hard-code, không tính từ payment thành công.
- Boost Ledger là sổ credit Boost, không phải sổ giao dịch tiền.
- Project đã bật Spring Scheduling và có mẫu scheduler xử lý Boost hết hạn.

### 2.1. Kết quả đối chiếu source tại Phase 0

- `OrderService` đang cập nhật order, product lifecycle và audit trong cùng Spring transaction. Luồng xác nhận khóa product trước, sau đó khóa order; product chuyển `PUBLISHED -> RESERVED`, các order `PENDING` khác bị `CANCELLED`. Hoàn tất chuyển product `RESERVED -> SOLD`; hủy order `CONFIRMED` trả product về `PUBLISHED` nhưng vẫn giữ nguyên trục moderation.
- Order chưa có deadline, reason code, transaction code độc lập hoặc event timeline. `Instant.now()` đang được gọi trực tiếp; Phase 2/4 phải dùng injectable `Clock` cho mọi quyết định deadline.
- `MembershipPaymentService` đang dùng cùng bảng/API cho membership và gói Boost. Plan có `BillingCycle.PER_USE` (hiện là `BOOST`) chỉ cấp Boost, không đổi membership.
- Confirm membership/payment đã dùng pessimistic lock. Payment, membership benefit, `users.boost_balance`, Boost Ledger và audit cùng tham gia transaction hiện tại. Credit Boost đã idempotent bằng operation key `MEMBERSHIP_PAYMENT:<paymentId>` và unique source reference.
- Membership payment hiện chỉ có `PENDING`, `PAID`, `CANCELLED`; chưa có timeout/failed, chưa có idempotency cho create, và gọi cancel lại một payment đã `CANCELLED` vẫn có thể ghi audit lặp.
- `OrderRepository` có row lock cho order và nhóm order của product; `ProductRepository` có row lock cho product. Đây là nền để tuần tự hóa hai seller-confirm cạnh tranh trên cùng sản phẩm.
- `BoostExpiryScheduler` chạy UTC theo batch và xử lý từng candidate ở transaction riêng; timeout engine sẽ dùng cùng mô hình query-candidate-không-lock rồi lock/recheck từng aggregate.
- Frontend `profile.tsx` đang lấy toàn bộ purchases/sales, tự lọc/sắp xếp và chỉ hiển thị order status; chưa có transaction code/stage/deadline/timeline.
- Frontend `admin.tsx` lấy toàn bộ membership payments nhưng render `slice(0, 20)`. MRR dùng `PRO * 99.000 + PLUS * 39.000` và biểu đồ revenue là dữ liệu hard-code.
- `application.properties` trỏ tới PostgreSQL qua datasource env, dùng UTC và `ddl-auto=update`. Migration P0-07 không được dựa riêng vào Hibernate update: phải dùng startup migration có version, PostgreSQL advisory lock và SQL idempotent trên chính datasource Supabase.

Các source chính cần đọc trước khi triển khai:

- `ORDER_API.md`
- `src/main/java/com/oneforall/padobackend/entity/PurchaseOrder.java`
- `src/main/java/com/oneforall/padobackend/service/OrderService.java`
- `src/main/java/com/oneforall/padobackend/service/MembershipPaymentService.java`
- `src/main/java/com/oneforall/padobackend/config/BoostExpiryScheduler.java`
- `src/main/java/com/oneforall/padobackend/service/BoostExpiryBatchService.java`
- `src/main/java/com/oneforall/padobackend/service/AdminAuditService.java`
- Frontend `pado-shop/src/routes/profile.tsx`
- Frontend `pado-shop/src/routes/admin.tsx`
- Frontend `pado-shop/src/services/order.service.ts`
- Frontend `pado-shop/src/services/membership.service.ts`

## 3. Phạm vi giao dịch — đã chốt

### 3.1. Loại giao dịch

- `ORDER_PAYMENT`: một lần đặt mua sản phẩm.
- `MEMBERSHIP_PAYMENT`: mua hoặc gia hạn PLUS/PRO.
- `BOOST_PURCHASE`: mua gói lượt Boost.

Quy tắc phân loại:

- Mỗi `PurchaseOrder` có đúng một `ORDER_PAYMENT` attempt số 1. Đây là ledger giá trị giao dịch, không khẳng định PADO đã xử lý dòng tiền ngoài nền tảng.
- Payment của plan có `BillingCycle.PER_USE` là `BOOST_PURCHASE`; payment của plan trả phí còn lại là `MEMBERSHIP_PAYMENT`.
- Retry payment sau cancel/fail/timeout tạo `MembershipPayment` và financial transaction mới; không hồi sinh terminal transaction cũ.

Không đưa các thao tác sau vào sổ tiền:

- Sử dụng một lượt Boost cho sản phẩm.
- Admin cộng/trừ lượt Boost.
- Opening balance Boost.

Các thao tác đó tiếp tục thuộc Boost Ledger. Một `BOOST_PURCHASE` thành công có thể tạo credit tương ứng trong Boost Ledger bằng `sourceReference` tới transaction/payment.

### 3.2. Ý nghĩa số liệu

- `Platform revenue`: tổng payment gói hội viên và Boost thành công.
- `GMV`: tổng giá trị order thành công.
- Không tính GMV là doanh thu nền tảng khi chưa có phí/hoa hồng.
- Chỉ giao dịch `SUCCEEDED` được tính vào số liệu hoàn tất.

## 4. State machine đã chốt

### 4.1. Trạng thái chính

- `PENDING`: đang chờ hành động đầu tiên.
- `PROCESSING`: giao dịch đã được chấp nhận và đang chờ hoàn tất.
- `SUCCEEDED`: hoàn tất thành công.
- `FAILED`: thất bại, bao gồm timeout.
- `CANCELLED`: bị hủy chủ động hoặc tự hủy vì order khác được chọn.
- `REFUNDED`: đã hoàn tiền; P0-07 chỉ chuẩn bị schema/khả năng đọc. Không có action chuyển sang `REFUNDED` cho tới khi có quy trình refund riêng.

Invariants:

- Active status chỉ gồm `PENDING`, `PROCESSING`; terminal status gồm `SUCCEEDED`, `FAILED`, `CANCELLED`, `REFUNDED`.
- Terminal transaction bất biến. Retry nghiệp vụ tạo attempt mới; không sửa ngược terminal status.
- `PROCESSING` chỉ áp dụng cho `ORDER_PAYMENT`. Membership/Boost đi thẳng `PENDING -> SUCCEEDED` khi xác nhận tiền.
- `pendingStage` bắt buộc với active transaction và phải `null` ở terminal transaction.
- `failureCode` bắt buộc cho `FAILED` và code hủy bắt buộc cho `CANCELLED`; `SUCCEEDED` không có reason code.
- `expiresAt` bắt buộc với active transaction và phải `null` sau terminal transition.

### 4.2. Pending stage

- `AWAITING_SELLER`: buyer đã đặt, chờ seller phản hồi.
- `AWAITING_COMPLETION`: seller đã xác nhận, chờ buyer hoàn tất giao dịch/nhận hàng.
- `AWAITING_PAYMENT_CONFIRMATION`: VietQR đã được tạo, chờ admin hoặc payment provider xác nhận.

Mapping hợp lệ duy nhất:

| Type | Status | Pending stage |
|---|---|---|
| `ORDER_PAYMENT` | `PENDING` | `AWAITING_SELLER` |
| `ORDER_PAYMENT` | `PROCESSING` | `AWAITING_COMPLETION` |
| `MEMBERSHIP_PAYMENT` | `PENDING` | `AWAITING_PAYMENT_CONFIRMATION` |
| `BOOST_PURCHASE` | `PENDING` | `AWAITING_PAYMENT_CONFIRMATION` |
| mọi type | terminal | `null` |

### 4.3. Failure/cancellation reason code

- `TIMEOUT`
- `USER_CANCELLED`
- `SELLER_CANCELLED`
- `ADMIN_CANCELLED`
- `ANOTHER_ORDER_CONFIRMED`
- `PRODUCT_UNAVAILABLE`
- `ADMIN_REJECTED`
- `PAYMENT_MISMATCH`
- `PROVIDER_REJECTED`
- `SYSTEM_ERROR`
- `LEGACY_CANCELLED`

Quy tắc dùng code:

- `USER_CANCELLED`: buyer hủy order hoặc payer hủy membership/Boost payment của chính mình.
- `SELLER_CANCELLED`: seller hủy order thuộc sản phẩm của mình.
- `ADMIN_CANCELLED`, `ADMIN_REJECTED`, `PAYMENT_MISMATCH`, `SYSTEM_ERROR` bắt buộc có free-text reason không rỗng và audit actor/request.
- `PRODUCT_UNAVAILABLE`: order bị hủy vì moderation hoặc product lifecycle khiến giao dịch không thể tiếp tục; metadata phải ghi nguyên nhân nguồn.
- `LEGACY_CANCELLED` chỉ dùng cho backfill vì dữ liệu cũ không đủ thông tin suy ra actor/lý do thật.
- Không dùng `SYSTEM_ERROR` để che exception trong transaction. Exception phải rollback toàn bộ; code này chỉ dành cho reconciliation có chủ đích, có audit.

### 4.4. Event/audit vocabulary

Transaction Event append-only:

- `TRANSACTION_CREATED`
- `ORDER_ACCEPTED`
- `ORDER_COMPLETED`
- `PAYMENT_CONFIRMED`
- `TRANSACTION_CANCELLED`
- `TRANSACTION_FAILED`
- `TRANSACTION_TIMED_OUT`
- `LEGACY_BACKFILLED`
- `TRANSACTION_REFUNDED` — reserved, chưa có action trong P0-07

Audit Event cần khai báo cùng enum/constraint ở Phase 1 và được domain service sử dụng từ Phase 2: `FINANCIAL_TRANSACTION_CREATED`, `FINANCIAL_TRANSACTION_PROCESSING`, `FINANCIAL_TRANSACTION_SUCCEEDED`, `FINANCIAL_TRANSACTION_CANCELLED`, `FINANCIAL_TRANSACTION_FAILED`, `FINANCIAL_TRANSACTION_TIMED_OUT`, `FINANCIAL_TRANSACTION_BACKFILLED`; reserved `FINANCIAL_TRANSACTION_REFUNDED`. Audit domain hiện có (`ORDER_*`, `MEMBERSHIP_*`, `PRODUCT_*`, `BOOST_CREDITED`) vẫn được ghi, không bị transaction event thay thế.

### 4.5. Transition matrix — `ORDER_PAYMENT`

Trong bảng, “event/audit” luôn nằm trong cùng DB transaction với state và side effects. `SYSTEM` là scheduler/lazy-expiration backend, không phải frontend.

| Nguồn | Action | Actor được phép | Đích | Deadline mới | Side effects nguyên tử | Event và audit |
|---|---|---|---|---|---|---|
| Chưa có | Tạo order | Buyer đã đăng nhập, khác seller | `PENDING / AWAITING_SELLER` | `now + 24h` | Tạo `PurchaseOrder.PENDING`; snapshot price/fee/participants; product giữ nguyên, chưa reserve | `TRANSACTION_CREATED`; `FINANCIAL_TRANSACTION_CREATED` + `ORDER_CREATED` |
| `PENDING / AWAITING_SELLER` | Seller chọn/xác nhận | Seller của product hoặc admin | `PROCESSING / AWAITING_COMPLETION` | `now + 7d` | Order `CONFIRMED`; product `RESERVED`, `sold=true`; tất cả candidate `PENDING` khác của product chuyển order/transaction sang `CANCELLED / ANOTHER_ORDER_CONFIRMED` | Winner: `ORDER_ACCEPTED`; `FINANCIAL_TRANSACTION_PROCESSING` + `ORDER_CONFIRMED` + `PRODUCT_RESERVED`. Mỗi loser: `TRANSACTION_CANCELLED`; transaction/order cancel audit |
| `PENDING / AWAITING_SELLER` | Buyer/seller/admin hủy | Participant tương ứng hoặc admin | `CANCELLED` + `USER_CANCELLED`/`SELLER_CANCELLED`/`ADMIN_CANCELLED` | `null` | Order `CANCELLED`; product không đổi vì chưa reserve | `TRANSACTION_CANCELLED`; transaction + `ORDER_CANCELLED` audit |
| `PROCESSING / AWAITING_COMPLETION` | Buyer xác nhận đã nhận | Buyer hoặc admin | `SUCCEEDED` | `null` | Order `COMPLETED`, set `completedAt`; product `SOLD`, `sold=true` | `ORDER_COMPLETED`; `FINANCIAL_TRANSACTION_SUCCEEDED` + `ORDER_COMPLETED` + `PRODUCT_SOLD` |
| `PROCESSING / AWAITING_COMPLETION` | Buyer/seller/admin hủy | Participant tương ứng hoặc admin | `CANCELLED` + actor-specific code | `null` | Order `CANCELLED`; release đúng reservation của order, product `RESERVED -> PUBLISHED`, `sold=false`; không hồi sinh candidate cũ | `TRANSACTION_CANCELLED`; transaction + `ORDER_CANCELLED` + `PRODUCT_RESERVATION_RELEASED` audit |
| `PENDING / AWAITING_SELLER` | Hết hạn | `SYSTEM` | `FAILED / TIMEOUT` | `null` | Order `CANCELLED`; product không đổi | `TRANSACTION_TIMED_OUT`; `FINANCIAL_TRANSACTION_TIMED_OUT` + `ORDER_CANCELLED` audit |
| `PROCESSING / AWAITING_COMPLETION` | Hết hạn | `SYSTEM` | `FAILED / TIMEOUT` | `null` | Order `CANCELLED`; release reservation; product về `PUBLISHED`, `sold=false`, giữ moderation state | `TRANSACTION_TIMED_OUT`; timeout + order cancel + product release audit |
| `PENDING` hoặc `PROCESSING` | Product bị moderation/unavailable | Admin action hoặc `SYSTEM` cascade | `CANCELLED / PRODUCT_UNAVAILABLE` | `null` | Order `CANCELLED`; nếu đang reserve thì release; giữ moderation state đã quyết định bởi luồng moderation | `TRANSACTION_CANCELLED`; transaction + order/product/moderation audit |

Các candidate bị `ANOTHER_ORDER_CONFIRMED` là chủ động kết thúc theo kết quả chọn winner nên dùng `CANCELLED`, không dùng `FAILED`.

### 4.6. Transition matrix — `MEMBERSHIP_PAYMENT` và `BOOST_PURCHASE`

| Nguồn | Action | Actor được phép | Đích | Deadline mới | Side effects nguyên tử | Event và audit |
|---|---|---|---|---|---|---|
| Chưa có | Tạo payment attempt | Payer đã đăng nhập | `PENDING / AWAITING_PAYMENT_CONFIRMATION` | `now + 30m` theo type | Tạo `MembershipPayment.PENDING`; chưa cấp membership/Boost | `TRANSACTION_CREATED`; `FINANCIAL_TRANSACTION_CREATED` + `MEMBERSHIP_PAYMENT_CREATED` |
| `PENDING` membership | Xác nhận đã nhận tiền | Admin/provider; payer chỉ khi payment mock và mock mode bật | `SUCCEEDED` | `null` | Payment `PAID`, set `paidAt`; kích hoạt/gia hạn membership theo rule hiện hành; credit quota Boost đúng một lần | `PAYMENT_CONFIRMED`; transaction success + membership payment/activation + `BOOST_CREDITED` audit |
| `PENDING` Boost | Xác nhận đã nhận tiền | Admin/provider; payer chỉ trong mock mode | `SUCCEEDED` | `null` | Payment `PAID`, set `paidAt`; không đổi membership; credit Boost Ledger và balance đúng một lần | `PAYMENT_CONFIRMED`; transaction success + payment + `BOOST_CREDITED` audit |
| `PENDING` | Payer hủy | Payer sở hữu payment | `CANCELLED / USER_CANCELLED` | `null` | Payment `CANCELLED`; không cấp/revoke benefit | `TRANSACTION_CANCELLED`; transaction + `MEMBERSHIP_PAYMENT_CANCELLED` audit |
| `PENDING` | Admin từ chối/mismatch hoặc provider reject | Admin/provider; admin bắt buộc reason | `FAILED / ADMIN_REJECTED`, `PAYMENT_MISMATCH` hoặc `PROVIDER_REJECTED` | `null` | Payment mirror `FAILED`; không cấp benefit | `TRANSACTION_FAILED`; transaction failure + payment rejection audit |
| `PENDING` | Hết hạn | `SYSTEM` | `FAILED / TIMEOUT` | `null` | Payment mirror `FAILED`; không cấp benefit | `TRANSACTION_TIMED_OUT`; transaction timeout + payment timeout audit |

`MembershipPayment.status` chỉ là mirror tương thích; financial transaction là authority. Phase 2 phải bổ sung `FAILED` cho payment mirror: `PENDING -> PENDING`, `SUCCEEDED -> PAID`, `CANCELLED -> CANCELLED`, `FAILED -> FAILED`. Reason chi tiết chỉ nằm ở financial transaction/event.

### 4.7. Quy tắc terminal, idempotency và cạnh tranh

- Gọi lại đúng action với cùng idempotency key và cùng payload trả lại representation hiện có, không tạo transaction/event/audit/benefit mới. Cùng key nhưng payload khác trả `409`.
- Gọi lại action đã đạt cùng đích mà không có key chỉ được coi là safe replay nếu actor vẫn có quyền và request không mâu thuẫn; không ghi event lần hai. Action khác trên terminal transaction trả `409`.
- `expiresAt <= clock.instant()` được coi là đã hết hạn. Confirm/complete đến đúng deadline hoặc muộn hơn không được thắng chỉ vì lấy lock trước; service phải expire dưới lock hoặc trả conflict sau khi bảo đảm timeout transition được thực hiện đúng một lần.
- Order aggregate khóa theo thứ tự cố định: product trước, sau đó order/financial transaction liên quan theo ID tăng dần. Confirm hai candidate cùng product vì thế chỉ có một winner và không deadlock.
- Membership/Boost khóa financial transaction, payment, rồi beneficiary user; Boost Ledger dựa thêm vào unique operation key/source reference.
- Candidate query của scheduler không giữ lock dài. Mỗi candidate được xử lý ở transaction riêng, lock và recheck status/deadline; nhiều instance cùng chạy chỉ một instance tạo terminal event.
- Transaction, event, audit và mọi domain side effect phải commit/rollback cùng nhau. Notification là hậu xử lý ngoài transaction và không được thay đổi state.

### 4.8. Sơ đồ tóm tắt order

```text
Buyer tạo order
    -> transaction PENDING / AWAITING_SELLER

Seller xác nhận
    -> transaction PROCESSING / AWAITING_COMPLETION
    -> các order ứng viên khác: CANCELLED / ANOTHER_ORDER_CONFIRMED

Buyer xác nhận đã nhận hàng
    -> transaction SUCCEEDED

PENDING hoặc PROCESSING bị hủy
    -> transaction CANCELLED

PENDING hoặc PROCESSING quá expiresAt
    -> transaction FAILED / TIMEOUT
    -> order CANCELLED
    -> nếu order đã reserve sản phẩm thì mở bán lại sản phẩm
```

Order transaction là bản ghi giá trị của một lần đặt mua; nó không tự khẳng định tiền đã chuyển. Chỉ `SUCCEEDED` mới được coi là giao dịch mua bán hoàn tất.

### 4.9. Sơ đồ tóm tắt membership/Boost purchase

```text
Tạo VietQR
    -> transaction PENDING / AWAITING_PAYMENT_CONFIRMATION

Admin/provider xác nhận
    -> transaction SUCCEEDED
    -> kích hoạt membership hoặc credit Boost nguyên tử

User hủy
    -> transaction CANCELLED

Quá expiresAt
    -> transaction FAILED / TIMEOUT
```

Không cho xác nhận một giao dịch đã timeout. Người dùng phải tạo payment attempt mới. Admin override trong tương lai phải là action riêng, bắt buộc lý do và audit, không sửa trực tiếp terminal state.

## 5. Timeout đã chốt

Giá trị đề xuất, phải cấu hình được bằng `.env`:

```properties
app.transaction.timeout.enabled=true
app.transaction.timeout.cron=0 * * * * *
app.transaction.timeout.batch-size=100
app.transaction.membership-payment-timeout-minutes=30
app.transaction.boost-purchase-timeout-minutes=30
app.transaction.order-awaiting-seller-timeout-hours=24
app.transaction.order-awaiting-completion-timeout-days=7
```

- `MEMBERSHIP_PAYMENT / AWAITING_PAYMENT_CONFIRMATION`: 30 phút từ lúc attempt được tạo.
- `BOOST_PURCHASE / AWAITING_PAYMENT_CONFIRMATION`: 30 phút từ lúc attempt được tạo.
- `ORDER_PAYMENT / AWAITING_SELLER`: 24 giờ từ lúc order được tạo.
- `ORDER_PAYMENT / AWAITING_COMPLETION`: reset thành 7 ngày từ lúc seller/admin xác nhận; không cộng tiếp deadline cũ.

Tất cả duration phải dương, backend fail-fast khi config không hợp lệ. Timestamp lưu/so sánh ở UTC bằng injectable `Clock`. Scheduler chạy mỗi phút chỉ là cơ chế dọn dẹp; lazy-expiration trong read/action path bảo đảm backend không trả active hoặc cho phép action trên giao dịch đã hết hạn giữa hai lần scheduler chạy. Frontend chỉ hiển thị countdown từ `expiresAt`, không tự chuyển status.

## 6. Phân quyền đã chốt

| Capability | Buyer/payer | Seller | Admin | Provider/SYSTEM |
|---|---|---|---|---|
| List purchases | Các transaction có `buyerId=self` hoặc `payerId=self`, gồm cả 3 type | Không | Tất cả | Không có API người dùng |
| List sales | Không | Chỉ `ORDER_PAYMENT` có `sellerId=self` | Tất cả | Không |
| Detail/event timeline | Chỉ transaction mình tham gia | Chỉ order sale của mình | Tất cả | Nội bộ |
| Tạo order/payment | Chính mình | Buyer role nếu đồng thời là người mua, nhưng không được mua sản phẩm của mình | Không tạo thay user trong P0-07 | Provider không tạo |
| Confirm order | Không | Seller sở hữu product/order | Có | Không |
| Complete order | Buyer của order | Không | Có | Không |
| Cancel order | Buyer của order | Seller của order | Có, bắt buộc reason | Cascade nội bộ có code xác định |
| Confirm membership/Boost | Chỉ mock payment khi mock mode bật | Như payer nếu là chủ payment | Có | Webhook/provider đã xác thực |
| Cancel membership/Boost | Payer của payment | Không | Dùng reject/cancel endpoint cụ thể, bắt buộc reason | Provider reject |
| Sửa status trực tiếp | Không | Không | Không | Không; chỉ domain action/service |

Object-level authorization dùng ID đã xác thực từ database, không tin buyer/seller/user ID từ request. DTO seller không lộ địa chỉ/điện thoại buyer ngoài dữ liệu order mà luồng fulfillment thực sự cần; transaction list chỉ trả snapshot tài chính và định danh tối thiểu. Admin action phải qua endpoint riêng, có reason, request ID và audit; không có generic `PATCH status` cho financial transaction.

P0-07 không thay đổi công thức benefit membership hiện tại: khi xác nhận thành công, plan được mua thay plan hiện tại, `membershipStartedAt=confirmedAt`, expiry là `confirmedAt + 30 ngày` hoặc `+365 ngày` theo billing cycle, và quota Boost của plan được credit đúng một lần. Việc cộng dồn phần thời gian còn lại khi gia hạn là thay đổi nghiệp vụ riêng, không được tự suy diễn trong Phase 2.

## 7. Mapping/backfill dữ liệu cũ đã chốt

### 7.1. Mapping

| Legacy source | Legacy status | Type/status/stage mới | Deadline/timestamp | Ghi chú |
|---|---|---|---|---|
| `purchase_orders` | `PENDING` | `ORDER_PAYMENT / PENDING / AWAITING_SELLER` | `expiresAt = cutoverAt + 24h` | Không thay product/order trong migration |
| `purchase_orders` | `CONFIRMED` | `ORDER_PAYMENT / PROCESSING / AWAITING_COMPLETION` | `expiresAt = cutoverAt + 7d` | Product hiện tại phải `RESERVED`; anomaly được report, không tự sửa âm thầm |
| `purchase_orders` | `COMPLETED` | `ORDER_PAYMENT / SUCCEEDED` | `completedAt = completed_at`, fallback `updated_at` | Amount=`total_amount`, buyer/seller snapshot từ order |
| `purchase_orders` | `CANCELLED` | `ORDER_PAYMENT / CANCELLED / LEGACY_CANCELLED` | `cancelledAt = cancelled_at`, fallback `updated_at` | Metadata đánh dấu timestamp/reason inferred |
| `membership_payments` | `PENDING` | type theo rule bên dưới, `PENDING / AWAITING_PAYMENT_CONFIRMATION` | `expiresAt = cutoverAt + 30m` | Không cấp benefit trong migration |
| `membership_payments` | `PAID` | type theo rule bên dưới, `SUCCEEDED` | `completedAt = paid_at`, fallback `created_at` | Không credit Boost/kích hoạt membership lần nữa |
| `membership_payments` | `CANCELLED` | type theo rule bên dưới, `CANCELLED / LEGACY_CANCELLED` | `cancelledAt = created_at` và metadata `terminalTimestampInferred=true` | Legacy không có cancelled timestamp |

Rule phân loại legacy payment: `plan_code='BOOST'` là `BOOST_PURCHASE`; plan khác có current `billing_cycle=PER_USE` cũng là `BOOST_PURCHASE`; còn lại là `MEMBERSHIP_PAYMENT`. Plan bị thiếu hoặc classification không chắc chắn phải được ghi anomaly và mặc định an toàn là `MEMBERSHIP_PAYMENT`, không bỏ row.

`cutoverAt` là một UTC timestamp cố định cho toàn bộ migration run. Active legacy rows nhận trọn grace window tính từ cutover để deploy không lập tức hủy hàng loạt đơn/payment cũ. Từ sau cutover, row mới dùng deadline tính từ action thực tế.

### 7.2. Identity, event và kiểm tra benefit

- Mỗi legacy order/payment tạo đúng một transaction attempt số 1. Unique `(reference_type, reference_id)` ràng buộc một transaction trên mỗi order/payment row; retry payment có payment ID mới. Idempotency key lần lượt là `BACKFILL:ORDER:<id>` và `BACKFILL:MEMBERSHIP_PAYMENT:<id>`.
- Transaction code backfill deterministic và không đổi qua restart: `TX-ORD-<orderId>` và `TX-PAY-<paymentId>`. `payment_code` cũ vẫn là transfer content/snapshot, không bị ghi đè.
- Mỗi transaction backfill có đúng một `LEGACY_BACKFILLED` event từ `null` tới current status, actor `SYSTEM`, metadata chứa legacy status và mọi field inferred. Một audit migration summary theo batch/run ghi counts/anomalies; không giả mạo actor lịch sử.
- Với payment `PAID`, migration chỉ kiểm tra Boost Ledger hiện có bằng source `MEMBERSHIP_PAYMENT:<paymentId>`/source reference. Không tạo lại credit hoặc membership benefit. Missing/duplicate/inconsistent credit là anomaly cần báo cáo để xử lý riêng.

### 7.3. Cơ chế migration Supabase

- Startup migration version `P0_07_TRANSACTION_LEDGER_V1` chạy trên datasource PostgreSQL/Supabase hiện tại; không tạo hoặc chuyển sang database local.
- Dùng `pg_advisory_xact_lock(hashtext(version))`, bảng `app_schema_migrations`, DDL `IF NOT EXISTS`, `INSERT ... SELECT ... ON CONFLICT DO NOTHING`, rồi validate counts/constraints trước khi ghi migration version.
- Schema, backfill, event backfill và migration marker nằm trong một transaction PostgreSQL khi khả thi; lỗi validation phải rollback và fail startup thay vì chạy app với schema nửa vời.
- Restart hoặc nhiều backend instance không tạo trùng nhờ advisory lock, migration marker và unique constraints. Không dựa riêng vào `spring.jpa.hibernate.ddl-auto=update` cho constraint/backfill.

## 8. Test matrix và acceptance criteria Phase 0

| # | Tình huống | Kết quả bắt buộc |
|---|---|---|
| T01 | Tạo order với cùng idempotency key hai lần | Một order, một transaction, một created event; response cùng ID/code |
| T02 | Cùng key nhưng payload khác | `409`, không có side effect mới |
| T03 | Hai buyer đặt cùng product | Hai transaction `PENDING`; product vẫn `PUBLISHED` |
| T04 | Seller đồng thời confirm hai candidate cùng product | Đúng một `PROCESSING` winner; candidate còn lại `CANCELLED/ANOTHER_ORDER_CONFIRMED`; product reserve đúng winner; không deadlock |
| T05 | Replay confirm winner | Không có event/audit/product transition lặp |
| T06 | Complete và cancel cùng order `PROCESSING` | Chỉ một terminal state; nếu complete thì product `SOLD`, nếu cancel thì release về `PUBLISHED`; state không lai |
| T07 | Confirm order và timeout cạnh tranh trước deadline | Confirm có thể thắng; scheduler recheck và no-op, chỉ một `ORDER_ACCEPTED` |
| T08 | Confirm/complete tại hoặc sau deadline | Timeout thắng theo rule `<=`; action trả conflict, order/product cascade đúng một lần |
| T09 | Hai scheduler instance timeout cùng row | Một `FAILED/TIMEOUT`, một timeout event/audit, side effect một lần |
| T10 | Hủy order `PENDING` và `PROCESSING` | PENDING không đổi product; PROCESSING release đúng reservation; reason theo actor |
| T11 | Moderation hủy nhiều order | Mọi active transaction kết thúc `PRODUCT_UNAVAILABLE`; product moderation/lifecycle nhất quán; events đủ |
| T12 | Confirm membership hai lần/đồng thời | Một `SUCCEEDED`, một activation/extension, một Boost credit, một payment confirmed event |
| T13 | Confirm Boost purchase hai lần/đồng thời | Balance tăng đúng quota một lần; một Boost Ledger source reference |
| T14 | Confirm payment và payer cancel cạnh tranh | Một terminal winner; nếu cancel thắng không có benefit; nếu success thắng cancel bị từ chối |
| T15 | Confirm payment và timeout cạnh tranh | Trước deadline chỉ một winner; tại/sau deadline luôn timeout; không cấp benefit khi timeout |
| T16 | Exception sau khi update transaction nhưng trước/sau credit/audit | Toàn bộ transaction/payment/user/ledger/event/audit rollback; retry sạch |
| T17 | Retry sau timeout | Attempt mới có ID/code/deadline mới; attempt cũ bất biến |
| T18 | Buyer/seller đọc transaction không thuộc mình | `403` hoặc `404` nhất quán, không rò metadata; admin đọc được |
| T19 | Buyer và seller đọc cùng order transaction | Cùng ID/code/type/amount/status/stage/deadline/version |
| T20 | Backfill chạy lại hoặc hai instance khởi động | Không duplicate transaction/event/benefit; migration counts ổn định |
| T21 | Backfill active legacy rất cũ | Nhận grace deadline từ `cutoverAt`, không timeout ngay trong migration |
| T22 | Summary | Platform Revenue chỉ cộng `SUCCEEDED` membership+Boost; GMV chỉ cộng `SUCCEEDED` order; refund future bị trừ/loại theo spec refund sau này |
| T23 | Lazy-expiration trước scheduler | Read/action không trả active state đã quá hạn; transition timeout vẫn đúng một lần |
| T24 | Rollback candidate fan-out | Lỗi khi cancel một candidate làm rollback winner, toàn bộ candidates, product, events và audits |

Acceptance chung:

1. Mọi transition trong matrix có unit test; mọi illegal edge và terminal mutation trả conflict.
2. Test concurrency dùng barrier/latch và database PostgreSQL tương thích production, không chỉ mock tuần tự.
3. Test timeout dùng injected/fixed `Clock`, gồm mốc trước deadline 1 ns, đúng deadline và sau deadline 1 ns.
4. Kiểm tra count chính xác cho transaction, event, audit, Boost Ledger và benefit; không chỉ kiểm tra status cuối.
5. API authorization test cả list và detail/event; pagination/filter không làm lộ row ngoài scope.
6. Migration test trên schema rỗng, legacy fixture đầy đủ, anomaly fixture, restart và hai runner cạnh tranh.
7. Mỗi test atomicity phải có failure injection và xác nhận không tồn tại partial state.

## 9. Mô hình dữ liệu

### 9.1. `financial_transactions`

Các trường tối thiểu:

- `id`
- `transaction_code`
- `type`
- `reference_type`, `reference_id`
- `attempt_number`
- `buyer_id`, `seller_id`
- `payer_id`, `payee_id`
- `amount`, `currency`
- `payment_method`
- `status`, `pending_stage`
- `reason_code`, `reason`
- `expires_at`
- `completed_at`, `failed_at`, `cancelled_at`, `refunded_at`
- `idempotency_key`
- `version`
- `created_at`, `updated_at`

Participant/amount mapping:

- Order: `buyerId=payerId=order.buyerId`, `sellerId=payeeId=order.sellerId`, `amount=totalAmount`, `currency=VND`, `paymentMethod=OFF_PLATFORM`. Đây là value ledger; `OFF_PLATFORM` không khẳng định tiền đã được PADO xử lý.
- Membership/Boost: `payerId=membershipPayment.userId`, buyer/seller/payee đều `null` vì platform chưa được model bằng user row; `amount=payment.amount`, `currency=VND`, method snapshot từ payment (`QR`/`MOMO`).

Constraint/index:

- Unique `transaction_code`.
- Unique `idempotency_key` khi không null.
- Amount không âm và currency không rỗng.
- Check constraint bảo đảm type/status/stage/deadline/reason tuân theo invariants ở mục 4.
- Unique `(reference_type, reference_id)` áp dụng cho cả active và terminal row. Order và mỗi payment attempt có một reference riêng.
- Index `(status, expires_at)`.
- Index `(buyer_id, created_at)` và `(seller_id, created_at)`.
- Index `(type, reference_id)`.

### 9.2. `transaction_events`

Lưu append-only:

- `transaction_id`
- `event_type`
- `from_status`, `to_status`
- `actor_user_id`, `actor_role`
- `reason_code`, `reason`
- `metadata`
- `created_at`

Transaction Event là timeline nghiệp vụ. Audit Event tiếp tục dùng cho truy vết bảo mật/admin; không thay thế lẫn nhau.

## 10. API mục tiêu

### Buyer

```http
GET /api/transactions/purchases?page=0&size=20&status=&type=&from=&to=
GET /api/transactions/{id}
GET /api/transactions/{id}/events?page=0&size=20
```

### Seller

```http
GET /api/transactions/sales?page=0&size=20&status=&type=&from=&to=
GET /api/transactions/{id}
GET /api/transactions/{id}/events?page=0&size=20
```

### Admin

```http
GET /api/admin/transactions?page=0&size=20&status=&type=&query=&from=&to=
GET /api/admin/transactions/{id}
GET /api/admin/transactions/{id}/events
GET /api/admin/transactions/summary?from=&to=
POST /api/admin/transactions/{id}/confirm
POST /api/admin/transactions/{id}/complete
POST /api/admin/transactions/{id}/cancel
POST /api/admin/transactions/{id}/reject
```

Các endpoint Order/Membership hiện có vẫn điều khiển nghiệp vụ; không cung cấp generic endpoint cho buyer/seller tự PATCH transaction status tùy ý.

Admin action phải dùng endpoint cụ thể, idempotent và bắt buộc reason, ví dụ confirm/reject/cancel. Refund chỉ được bổ sung khi có đặc tả và endpoint riêng; P0-07 hiện tại không bật transition này.

Hợp đồng request, response và quyền truy cập được ghi trong [TRANSACTION_API.md](TRANSACTION_API.md).

## 11. Kế hoạch theo phase

### Phase 0 — Đặc tả và test matrix

- [x] Chốt transaction types, states, stages và reason codes.
- [x] Chốt timeout cho từng loại/stage.
- [x] Chốt quyền buyer/seller/admin.
- [x] Viết transition matrix: trạng thái nguồn, action, actor, trạng thái đích, deadline, side effects, event và audit.
- [x] Chốt mapping dữ liệu cũ khi backfill.
- [x] Ghi acceptance criteria cho các luồng chính và race conditions.

Kết quả: **hoàn thành ngày 2026-11-30**. State machine không còn edge mơ hồ; actor, deadline, side effect, event/audit, idempotency và race outcome đã được xác định. Phase 1+ chưa được triển khai trong lần cập nhật này.

### Phase 1 — Entity, repository và migration Supabase

- [x] Tạo enums, `FinancialTransaction`, `TransactionEvent`.
- [x] Bổ sung audit enums/category/target cần thiết và refresh PostgreSQL enum CHECK constraints trước backfill.
- [x] Tạo repository và query phân trang.
- [x] Link order/membership payment qua `reference_type` và `reference_id`.
- [x] Tạo schema, constraints và indexes.
- [x] Backfill dữ liệu hiện có với migration marker và khóa advisory PostgreSQL.
- [x] Đăng ký migration startup mặc định bật trên datasource PostgreSQL/Supabase.
- [x] Test migration sạch, dữ liệu legacy, rollback, chạy đồng thời và restart trên PostgreSQL 16 cô lập.

Mapping áp dụng theo mục 7. Migration chụp snapshot một lần, mở RLS cho hai bảng và bảo vệ timeline bằng trigger append-only. Trong lúc chụp snapshot, PostgreSQL tạm chặn ghi trên hai bảng nguồn để kết quả backfill và kiểm tra độ phủ nhất quán.

Nếu Phase 1 được chạy độc lập, order/payment phát sinh hoặc đổi trạng thái sau V1 cần được đối soát khi chuyển sang Phase 2. Chỉ bật luồng đọc ledger sau khi kiểm tra đủ bản ghi và đồng bộ trạng thái ở mốc chuyển tiếp.

Kiểm tra ngày 2026-12-01: `mvn -B "-Dtest=TransactionLedgerPostgresGate,*Tests" "-Dpado.phase1.postgres.port=55437" test` đạt 106/106 test, gồm hai test PostgreSQL. Test legacy xác nhận rollback khi dữ liệu không hợp lệ, sau đó backfill đủ 9 transaction và 9 event với 1 audit tổng hợp, giữ nguyên Boost credit đã có. Gate dùng hai database PostgreSQL 16 tạm trên loopback. Supabase production chưa được chạy migration trong lần kiểm tra này.

### Phase 2 — Domain service và tích hợp order/payment

- [x] Tạo `FinancialTransactionService` làm nguồn duy nhất cho transition.
- [x] Dùng row lock để bảo vệ concurrent update.
- [x] Thêm idempotency cho create/confirm/timeout.
- [x] Ghi transaction event và audit trong cùng transaction.
- [x] Tích hợp `OrderService` và cascade moderation.
- [x] Tích hợp `MembershipPaymentService` và credit Boost.
- [x] Bảo đảm order/product/payment/benefit/ledger commit hoặc rollback cùng nhau.
- [x] Chặn xác nhận lại terminal transaction và cấp quyền lợi lặp.

Migration startup `P0_07_TRANSACTION_DOMAIN_V1` bổ sung trạng thái mirror `FAILED` cho payment, backfill bản ghi mới sau V1 và đối soát các chuyển trạng thái legacy hợp lệ. Migration đánh dấu nguồn lịch sử trong event và audit tổng hợp. Quyền lợi đã cấp được giữ nguyên.

Khi triển khai Phase 2 trên một database từng chạy Phase 1, dừng các instance ghi theo luồng cũ trước lúc chạy migration, rồi chờ backend báo sẵn sàng. Các ghi cũ sau mốc đối soát có thể làm ledger và domain sai lệch. Service từ chối chuyển trạng thái trên bản ghi lệch.

Idempotency cho tạo order/payment dùng header tùy chọn `Idempotency-Key` để tương thích client hiện tại. Retry có khóa trả lại attempt cũ. Các thao tác confirm, cancel và timeout kiểm tra trạng thái dưới row lock. Xác nhận payment của admin qua endpoint cũ ghi lý do cố định `Manual receipt confirmation`. API admin mới và kết nối provider sẽ có đặc tả riêng. Backend áp dụng timeout ngay khi có thao tác trên giao dịch đã quá hạn. Scheduler và cập nhật khi đọc thuộc Phase 4.

Kiểm tra ngày 2026-12-01: `mvn -B "-Dtest=TransactionLedgerPostgresGate,*Tests" "-Dpado.phase1.postgres.port=55438" test` đạt 106/106 test. Gate PostgreSQL 16 kiểm tra đối soát sau V1, tạo và xác nhận đồng thời, hai ứng viên cùng sản phẩm, hoàn tất tranh với hủy, hết hạn đúng deadline và rollback khi cấp Boost lỗi. Supabase production chưa được chạy migration trong lần kiểm tra này.

### Phase 3 — API role-scoped và admin

- [x] Buyer purchase transaction list/detail và timeline.
- [x] Seller sales transaction list/detail và timeline.
- [x] Admin list/detail/events/summary.
- [x] Thao tác admin confirm, complete, cancel và reject qua domain service hiện có, có lý do và audit.
- [x] Pagination, filtering, sorting và search ở backend.
- [x] Kiểm tra object-level authorization.
- [x] DTO giới hạn dữ liệu theo quyền người gọi.
- [x] Bổ sung transaction summary vào Order response, dùng một truy vấn ledger theo lô.
- [x] Cập nhật [TRANSACTION_API.md](TRANSACTION_API.md) và [ORDER_API.md](ORDER_API.md).

Kiểm tra ngày 2026-12-01: `mvn -B test` đạt 108/108 test. Cả 4 bài `TransactionApiIntegrationTests` cũng đạt khi chạy riêng trên PostgreSQL 16 cô lập, bao phủ phân quyền, tìm kiếm, phân trang, tổng hợp và thao tác admin. Khi đọc danh sách, khoảng ngày lọc trên `createdAt`. Summary lọc theo `completedAt` của giao dịch `SUCCEEDED`.

### Phase 4 — Timeout engine

- [x] Query ứng viên theo index `idx_financial_transactions_deadline` và sắp xếp theo deadline, ID.
- [x] Scheduler chạy theo batch, UTC và chỉ bắt đầu xử lý khi ứng dụng sẵn sàng.
- [x] Khóa và kiểm tra lại trạng thái cùng deadline trước khi timeout.
- [x] Cascade order/payment/product state nguyên tử.
- [x] Áp dụng lazy-expiration trên API giao dịch, lịch sử order/payment và thao tác nghiệp vụ.
- [x] Ghi event/audit cho timeout trong cùng transaction.
- [x] Bảo vệ nhiều backend instance cùng chạy scheduler bằng khóa trên từng giao dịch.
- [x] Chặn confirm muộn sau timeout.

Mỗi ứng viên chạy trong transaction riêng. Batch mặc định lấy tối đa 100 giao dịch mỗi phút. Ứng viên lỗi được ghi log và vẫn còn đủ điều kiện để thử lại. Detail và timeline áp dụng timeout sau khi xác thực quyền. Danh sách phân trang chỉ ghi timeout cho các dòng trên trang được đọc. Bộ lọc active loại giao dịch đến hạn, còn bộ lọc `FAILED` tính chúng vào tổng. Tắt `TRANSACTION_TIMEOUT_ENABLED` chỉ dừng scheduler.

Kiểm tra ngày 2026-12-01: bộ hồi quy backend và gate PostgreSQL đạt 114/114 test. Tám bài API chạy riêng trên PostgreSQL 16 cô lập cũng đạt, gồm EXPLAIN dùng index deadline, batch lỗi cục bộ, nhiều lượt quét đồng thời, deadline thay đổi và lazy-expiration theo quyền.

### Phase 5 — UI buyer và seller

- [x] Hiển thị mã, số tiền, trạng thái, stage và deadline trong Đơn mua/Đơn bán.
- [x] Hiển thị cùng transaction cho buyer và seller.
- [x] Bộ lọc trạng thái và phân trang theo API ledger.
- [x] Countdown dựa trên `expiresAt` từ server.
- [x] Tải lại giao dịch khi deadline qua, giữ nguyên trạng thái cho tới khi nhận phản hồi.
- [x] Hiển thị lý do thất bại và timeline phân trang.
- [x] Giao diện responsive và các trạng thái đang tải, lỗi/thử lại, trống.

Hai tab dùng API ledger với `type=ORDER_PAYMENT` và lấy chi tiết giao nhận cho các đơn trên trang hiện tại. Chế độ gần người bán nhất dùng danh sách ứng viên đang chờ. Các thao tác xác nhận, từ chối, hủy, xác nhận đã nhận hàng, nhắn tin và đánh giá tiếp tục dùng luồng order hiện có.

Kiểm tra ngày 2026-12-01 tại `pado-shop`: `npm test` đạt 140/140 test, `npm run typecheck` và `npm run build` đều đạt. Kiểm thử giao diện bao phủ tham số phân trang/lọc, dữ liệu hiển thị của buyer/seller, tải timeline theo yêu cầu, retry khi chi tiết lỗi và cập nhật đúng lúc nhận timeout từ backend.

### Phase 6 — UI và báo cáo admin

- [x] Thêm tab `Quản lý giao dịch`.
- [x] Danh sách phân trang, tìm kiếm và lọc.
- [x] Detail drawer có thông tin đối soát và timeline phân trang.
- [x] Các admin action trong sổ giao dịch bắt buộc lý do.
- [x] Summary tách Platform Revenue và GMV.
- [x] Chỉ dùng `SUCCEEDED` cho số liệu thành công.
- [x] Loại bỏ `slice(0, 20)` và giá doanh thu hard-code.
- [ ] Export CSV (tùy chọn, để sau Phase 6).

CMS dùng `/api/admin/transactions` cho đơn hàng, thanh toán hội viên và mua Boost. Danh sách lấy 20 giao dịch mỗi trang từ API, tìm theo mã hoặc ID và lọc theo loại, trạng thái và ngày tạo. Hai đầu mốc ngày theo giờ Việt Nam được gửi dưới dạng khoảng UTC `[from, to)`. Tab quản lý gói dẫn tới sổ giao dịch để đối soát.

Drawer hiển thị mã chuyển khoản, định danh các bên, deadline từ server và lý do trong timeline. Nút thao tác theo loại và trạng thái backend trả về. Từ chối payment hỗ trợ `ADMIN_REJECTED` và `PAYMENT_MISMATCH`. Sau thao tác, CMS làm mới dữ liệu ledger. Nếu nhận `409`, CMS báo giao dịch đã thay đổi hoặc hết hạn và lấy lại trạng thái cùng timeline. Endpoint xác nhận payment cũ tiếp tục tương thích theo Phase 2 với lý do mặc định.

Bảng tổng quan gọi API summary theo `completedAt`, mặc định là tháng hiện tại theo giờ Việt Nam. Có thể chọn tháng khác hoặc xóa tháng để xem toàn bộ thời gian. API chỉ tính `SUCCEEDED` và tách theo đơn vị tiền tệ. Platform Revenue gồm thanh toán hội viên và mua Boost. GMV là giá trị các đơn đã hoàn tất.

Kiểm tra ngày 2026-12-01 tại `pado-shop`: `npm test` đạt 144/144 test, `npm run typecheck` và `npm run build` đều đạt. Ca kiểm thử mới bao phủ phân trang, bộ lọc ngày, đối soát và timeline, lý do bắt buộc, làm mới sau `409` và báo cáo đa tiền tệ. Build cảnh báo bundle admin vượt 500 kB. Phase này được kiểm tra ở frontend với phản hồi API mô phỏng.

### Phase 7 — Audit và notifications

- [x] Audit create, transition, success, cancel, failure, timeout và admin action.
- [x] Notification khi có giao dịch mới, được xác nhận, gần hết hạn, thành công hoặc thất bại.
- [x] Notification retry không làm thay đổi transaction state.
- [x] Xác minh audit retention giữ nguyên transaction và event nghiệp vụ.

Audit của ledger dùng cùng transaction với event và các thay đổi nghiệp vụ. Metadata audit bổ sung loại event, vai trò actor và trạng thái trước đó. Action admin giữ lý do và request ID theo audit trail hiện có. `AuditRetentionService` chỉ xóa các dòng `audit_events` theo cấu hình. Ledger, timeline bất biến và hộp thư có vòng đời riêng.

Hộp thư trong ứng dụng được đọc qua [Transaction API](TRANSACTION_API.md). Đơn hàng gửi thông báo vòng đời cho buyer và seller. Payment hội viên hoặc Boost gửi cho payer. `PAYMENT_CONFIRMED` được hiển thị một lần dưới dạng giao dịch thành công. Chuông hiển thị số chưa đọc, phân trang và cho đánh dấu từng mục đã đọc. Đơn bán chờ xử lý vẫn truy cập được từ chuông.

Migration startup `P0_07_TRANSACTION_NOTIFICATIONS_V1` tạo bảng `transaction_notifications`, index và RLS trên cùng PostgreSQL/Supabase. Ý định gửi được lưu cùng event rồi worker công bố sau commit. Khóa duy nhất `(transaction_id, recipient_id, kind)` và cập nhật có điều kiện giúp retry và nhiều instance giao cùng một mục đúng một lần. Worker chỉ ghi hộp thư. Tắt scheduler vẫn lưu ý định giao, có thể giao tiếp khi bật lại.

Nhắc hạn mặc định trước 60 phút cho order và 5 phút cho payment. Worker kiểm tra lại stage và deadline dưới khóa ledger rồi giao cho seller, buyer hoặc payer theo người cần hành động. Dữ liệu backfill đang hoạt động có thể nhận nhắc hạn. Các sự kiện lịch sử được giữ trong timeline, và hộp thư vòng đời bắt đầu từ các chuyển trạng thái ghi bởi phiên bản mới.

Kiểm tra ngày 2026-12-01. Backend `mvn -o -B test` đạt 115/115 test. `TransactionApiIntegrationTests` và `TransactionLedgerPostgresGate` đạt 13/13 trên PostgreSQL 18 cô lập, gồm migration đồng thời và restart, phân quyền hộp thư, rollback và retry khi lỗi giao, nhắc sát deadline, bảo toàn ledger/event khi dọn audit. Frontend `npm test` đạt 146/146 test và `npm run typecheck`, `npm run build` đều đạt. Build phát cảnh báo kích thước bundle trên 500 kB. Smoke test Supabase thuộc Phase 8.

### Phase 8 — Tests, rollout và nghiệm thu

- [ ] Unit test transition matrix.
- [ ] Repository/constraint tests.
- [ ] API authorization tests.
- [ ] Timeout tests dùng injectable `Clock`.
- [ ] Concurrent confirm-vs-timeout và cancel-vs-complete tests.
- [ ] Scheduler multi-run/idempotency tests.
- [ ] Migration/backfill tests.
- [ ] Frontend service/component/interaction tests.
- [ ] Backend full test suite.
- [ ] Frontend test, typecheck và production build.
- [ ] Smoke test trên Supabase bằng buyer, seller và admin.

## 12. Điều kiện nghiệm thu bắt buộc

1. Buyer tạo order: buyer, seller và admin thấy cùng transaction code, amount và status.
2. Seller xác nhận: cả ba bên thấy `PROCESSING`.
3. Buyer hoàn tất: cả ba bên thấy `SUCCEEDED`.
4. Candidate khác bị hủy: transaction mang reason `ANOTHER_ORDER_CONFIRMED`.
5. Order chờ quá hạn: transaction `FAILED/TIMEOUT`, order bị hủy và sản phẩm được mở lại đúng trường hợp.
6. VietQR quá hạn: không thể confirm và không cấp membership/Boost.
7. Confirm đồng thời với timeout: chỉ một terminal transition thắng.
8. Retry request không tạo giao dịch/event/benefit trùng.
9. Buyer/seller không xem được transaction không thuộc mình.
10. Admin list có pagination và xem được toàn bộ lịch sử.
11. Revenue và GMV được tính từ transaction thật, không dùng dữ liệu hard-code.
12. Mọi thay đổi quan trọng có transaction event và audit event.

## 13. Quy tắc triển khai

- Thực hiện tuần tự Phase 0 -> Phase 8.
- Trước mỗi phase phải đọc lại source liên quan và kiểm tra thay đổi đang có trong worktree.
- Không ghi đè hoặc hoàn tác thay đổi không liên quan của người dùng.
- Không dùng frontend làm nguồn quyết định timeout/status.
- Mọi side effect tài chính phải nguyên tử và idempotent.
- Dùng UTC trong database/backend; chỉ format múi giờ ở UI.
- Không sửa trực tiếp transaction terminal; retry phải tạo attempt mới khi nghiệp vụ yêu cầu.
- Sau mỗi phase phải cập nhật checklist trong file này và ghi rõ tests đã chạy.

## 14. Nhật ký kiểm tra Phase 0

- Đã kiểm tra `git status --short --branch` ở backend và frontend trước khi sửa; cả hai worktree có nhiều thay đổi P0-03..P0-06 đang tồn tại và được giữ nguyên.
- Đã đọc toàn bộ file kế hoạch, `ORDER_API.md`, frontend `AGENTS.md` và các source backend/frontend được liệt kê ở mục 2; đồng thời đối chiếu controller, repository, plan initializer, Boost balance/ledger, product lifecycle, migration runner và integration tests liên quan.
- Đã đối chiếu database target từ config/env: production dùng PostgreSQL/Supabase qua datasource env; Phase 0 không thay datasource và không tạo database local.
- Kiểm tra trong Phase 0 là review tĩnh, Git diff và kiểm tra cấu trúc tài liệu. Không chạy backend/frontend test suite vì session không thay production code/entity/API/UI; test matrix ở mục 8 là đầu vào bắt buộc cho các phase triển khai sau.

## 15. Rủi ro và lưu ý chuyển phase

- `PurchaseOrder` không có `confirmedAt`; vì vậy backfill `CONFIRMED` phải dùng `cutoverAt + 7d`, không thể khôi phục deadline lịch sử chính xác.
- `MembershipPayment` chỉ snapshot plan code/name, không snapshot billing cycle. Plan `PER_USE` ngoài code `BOOST` có thể bị phân loại theo trạng thái plan hiện tại; migration phải log anomaly.
- Benefit membership hiện reset thời hạn từ lúc confirm thay vì cộng dồn thời gian còn lại. P0-07 giữ nguyên hành vi để tránh mở rộng scope; nếu muốn renewal cộng dồn cần một quyết định nghiệp vụ và test riêng trước Phase 2.
- Lazy-expiration có thể biến một GET thành write. API/service phải tách rõ transaction boundary, tránh N+1 write khi list và không che lỗi timeout cascade.
- `spring.jpa.hibernate.ddl-auto=update` không bảo đảm partial unique index, CHECK constraint hoặc backfill. Startup migration có version phải hoàn tất trước khi repository/API transaction được sử dụng.
- Audit enums hiện được bảo vệ bằng PostgreSQL CHECK constraint; thứ tự migration enum constraint phải đi trước lần ghi audit transaction đầu tiên.
- Race/lock tests phải chạy trên PostgreSQL tương thích Supabase. H2 hoặc mock test không chứng minh được advisory lock, partial index hay pessimistic-lock behavior.
- Cả hai worktree đang dirty và các file domain/UI liên quan đã có thay đổi từ phase trước; Phase 1+ phải tiếp tục kiểm tra diff theo từng file và không overwrite các thay đổi đó.
