# Sử dụng Boost end-to-end

Tài liệu này là domain và API contract của P0-06. Phase 0 chốt quy tắc số dư, ledger, idempotency, ranking, expiry, admin adjustment, audit và test/release gate trước khi thay đổi runtime source.

## 0. Trạng thái triển khai

- Phase 0: hoàn tất contract, ranking/expiry policy, concurrency matrix và release gate.
- Phase 1: hoàn tất `BoostLedgerEntry`, named constraints/indexes/check, `Product.boostedUntil`, user pessimistic lock, balance service, opening-balance bootstrap và chuyển membership credit sang ledger.
- Phase 2: hoàn tất product Boost/history API, eligibility, atomic debit, idempotency replay, re-Boost 24 giờ, audit và concurrency tests.
- Phase 3: hoàn tất `ProductResponse` Boost state, public feed/nearby ranking và ranking/read-performance tests; endpoint search đầy đủ tiếp tục thuộc P2-01.
- Phase 4: hoàn tất Frontend chọn/re-Boost tin, idempotent retry, optimistic cache rollback, balance/deadline sync, badge/countdown và lịch sử phân trang.
- Phase 5: hoàn tất admin adjustment nguyên tử/idempotent có reason, admin ledger phân trang, authorization, audit metadata và UI dùng API thật.
- Phase 6: hoàn tất expiry scheduler theo batch, product lock + deadline recheck, `BOOST_EXPIRED`, index candidate, H2 regression và PostgreSQL 16 concurrency/query-plan release gate.
- Payment đã xác nhận credit qua balance service trong cùng transaction với payment, ledger và audit; retry payment không cộng hoặc ghi ledger lần hai.
- Public feed/nearby đã ưu tiên active Boost theo controlled `now`; server-side search đầy đủ tiếp tục thuộc P2-01.

## 1. Mục tiêu và phạm vi

- Biến `boostBalance` thành quyền lợi có thể tiêu để ưu tiên một tin đăng hợp lệ.
- Mọi thay đổi số dư có ledger append-only, truy được nguồn và số dư trước/sau.
- Mutation Boost và admin adjustment phải nguyên tử, idempotent và không bao giờ tạo số dư âm.
- Trạng thái active Boost được xác định từ deadline UTC, không phụ thuộc scheduler chạy đúng từng giây.
- Feed/nearby ưu tiên Boost theo quy tắc ổn định và có tie-breaker rõ ràng.
- Người bán chọn tin, xem thời hạn và lịch sử từ API thật; admin điều chỉnh phải có lý do.

Ngoài phạm vi P0-06:

- Mua Boost qua payment provider/webhook production thuộc P1-04; P0-06 tiếp tục dùng luồng confirm hiện có.
- Notification tập trung khi Boost sắp/hết hạn thuộc P1-01; P0-06 chỉ tạo audit/domain hook hết hạn.
- Endpoint search/filter/pagination đầy đủ thuộc P2-01. P0-06 định nghĩa ranking hook dùng chung để P2-01 không viết lại policy.
- Analytics hiệu quả Boost thuộc P2-02.
- Versioned database migration/rollback production thuộc P2-04; P0-06 vẫn phải có bootstrap tương thích dữ liệu hiện có và smoke-test rollout.

## 2. Quy tắc nghiệp vụ

### Eligibility

Một product chỉ được Boost khi đồng thời thỏa mãn:

```text
authenticatedUser.id = product.owner.id
product.listingStatus = PUBLISHED
product.moderationStatus = APPROVED
product.moderationHidden = false
user.boostBalance >= 1
```

- Admin không Boost thay user bằng product endpoint; admin chỉ dùng adjustment endpoint để thay đổi số dư.
- Product không tồn tại trả `404`. Product tồn tại nhưng caller không phải owner trả `403`.
- Tin `DRAFT`, `PAUSED`, `RESERVED`, `SOLD`, `ARCHIVED`, `REJECTED` hoặc bị ẩn trả `409` và không trừ số dư.
- Security hiện có tiếp tục chặn tài khoản bị đình chỉ trước khi vào service.

### Chi phí, thời hạn và re-Boost

- Mỗi request thành công tiêu đúng `1` Boost.
- Thời hạn mặc định: `24` giờ, cấu hình bằng `app.boost.duration-hours=${BOOST_DURATION_HOURS:24}`.
- Server dùng `Clock` UTC; client không được gửi chi phí hoặc thời lượng.
- Đặt `effectiveFrom = max(now, currentBoostedUntil)`; với product chưa active thì giá trị này chính là `now`.
- Gán `newBoostedUntil = effectiveFrom + configuredDuration`.
- Khi re-Boost, product vẫn active liên tục và ledger mới mô tả đúng đoạn 24 giờ được nối thêm từ deadline cũ.
- Mỗi lần re-Boost tạo một debit ledger mới; không gộp hoặc sửa ledger cũ.

### Tương tác với vòng đời tin

- Pause, reserve, sold, archive, reject hoặc moderation hidden làm tin mất khỏi feed/Boost priority ngay theo visibility hiện có.
- Thời gian Boost vẫn trôi theo wall clock; không pause, hoàn hoặc đóng băng quyền lợi.
- Nếu tin được đưa lại về `PUBLISHED` và visible trước deadline, priority được khôi phục cho phần thời gian còn lại.
- Hard-delete product không xóa lịch sử ledger; ledger giữ snapshot `productId` và `productTitle`.

## 3. Domain model

### `Product.boostedUntil`

Thêm trường nullable `boosted_until` kiểu UTC timestamp.

- Không lưu boolean `boosted`; active state luôn là `boostedUntil != null && boostedUntil > now`.
- `ProductResponse.boosted` được server tính bằng controlled clock.
- `ProductResponse.boostedUntil` có thể là `null`; sau khi deadline qua, response không bao giờ trả `boosted=true`.
- Job hết hạn có thể clear deadline đã qua, nhưng tính đúng hiển thị không được phụ thuộc job.

### Entity `BoostLedgerEntry`

Ledger là append-only; không có API sửa/xóa entry.

| Field | Quy tắc |
|---|---|
| `id` | `BIGINT`, primary key, identity |
| `user_id` | Snapshot beneficiary user ID, bắt buộc |
| `actor_user_id` | Snapshot actor ID; user tự Boost, admin adjustment hoặc người confirm payment |
| `product_id` | Snapshot product ID, nullable |
| `product_title` | Snapshot title tại lúc Boost, nullable, tối đa 160 ký tự |
| `entry_type` | `CREDIT`, `DEBIT` hoặc `ADJUSTMENT` |
| `source_type` | `OPENING_BALANCE`, `MEMBERSHIP_PAYMENT`, `PRODUCT_BOOST`, `ADMIN_ADJUSTMENT` |
| `delta` | Số nguyên có dấu, khác `0` |
| `balance_before` | Không âm |
| `balance_after` | Không âm và bằng `balance_before + delta` |
| `operation_key` | Idempotency key đã normalize, bắt buộc |
| `source_reference` | Payment ID hoặc reference nội bộ, nullable |
| `reason` | Bắt buộc với admin adjustment/opening balance; nullable với nguồn khác |
| `effective_from` | Thời điểm bắt đầu lượt Boost sản phẩm, nullable |
| `effective_until` | Deadline sau mutation, nullable |
| `created_at` | UTC timestamp, immutable |

Snapshot ID không tạo foreign key tới user/product để admin hard-delete hiện tại không làm mất lịch sử quyền lợi. Payment source vẫn được định danh bằng `source_reference`, không cascade từ payment.

Named constraints/indexes dự kiến:

- `uk_boost_ledger_user_operation (user_id, operation_key)` bảo vệ idempotency theo beneficiary.
- `uk_boost_ledger_source (source_type, source_reference)` bảo vệ một credit cho mỗi payment khi reference không null.
- Check `delta <> 0`, `balance_before >= 0`, `balance_after >= 0` và `balance_after = balance_before + delta`.
- `idx_boost_ledger_user_created (user_id, created_at, id)` phục vụ lịch sử.
- `idx_boost_ledger_product_created (product_id, created_at)` phục vụ truy vết product.
- `idx_products_boost_feed (listing_status, moderation_status, moderation_hidden, boosted_until, created_at)` phục vụ public ranking.

`User.boostBalance` tiếp tục là current balance để lock/update nhanh; ledger là lịch sử đối soát. Mọi đường ghi balance phải đi qua một `BoostBalanceService` dùng chung.

## 4. Dữ liệu hiện có và credit từ membership

### Opening balance

Khi rollout, số dư hiện có không được mất hoặc bị cộng lại từ payment history:

- One-time bootstrap dùng marker `P0_06_BOOST_LEDGER_V1`.
- Với mỗi user có `boostBalance > 0` nhưng chưa có ledger, tạo một entry:
  - `entryType = CREDIT`
  - `sourceType = OPENING_BALANCE`
  - `delta = current boostBalance`
  - `balanceBefore = 0`, `balanceAfter = current boostBalance`
  - `operationKey = OPENING_BALANCE:<userId>`
- User có balance `0` không cần entry.
- Bootstrap chạy lại phải không tạo entry thứ hai; lỗi giữa chừng phải có thể retry an toàn.
- Không suy ngược từng payment cũ vì có thể không tái tạo đúng lịch sử đã tiêu trước rollout.

### Membership payment credit

- Confirm payment tiếp tục idempotent ở payment row và phải dùng user pessimistic lock trước khi đổi balance.
- Credit và ledger entry nằm trong cùng transaction với trạng thái payment `PAID`.
- Operation key nội bộ: `MEMBERSHIP_PAYMENT:<paymentId>`; source reference là payment ID.
- Confirm lặp lại không tạo ledger/audit/benefit lần hai.
- Credit payment chạy đồng thời với product debit hoặc admin adjustment phải tuần tự hóa trên cùng user lock, không lost update.

## 5. Idempotency và lock order

Mutation từ HTTP yêu cầu:

```http
Idempotency-Key: <8-100 ký tự [A-Za-z0-9._:-]>
```

- Client tạo UUID mới cho một ý định mới và giữ nguyên key khi retry timeout/network error.
- Cùng user, cùng key và cùng payload nghiệp vụ trả lại kết quả ban đầu, không ghi debit/audit mới.
- Cùng user/key nhưng khác product, delta hoặc reason trả `409 Conflict`.
- Key của user khác được scope độc lập bởi unique `(user_id, operation_key)`.

Thứ tự trong product Boost transaction:

```text
normalize request
  → lock User PESSIMISTIC_WRITE
  → kiểm tra lại ledger theo operation key
  → lock Product PESSIMISTIC_WRITE
  → validate ownership/eligibility/balance
  → update balance + boostedUntil
  → insert ledger + audit
  → commit
```

Việc kiểm tra lại idempotency sau user lock là bắt buộc: hai request có thể cùng không thấy entry trước khi request đầu commit. Named unique constraint là lớp bảo vệ cuối; race constraint phải được map thành replay hoặc `409`, không trả `500`.

Mọi balance mutation dùng cùng user lock. Product lifecycle lock product nhưng không lock user; Boost luôn lock user trước product để tránh đảo lock trong các flow Boost.

## 6. API contract cho người dùng

Mọi endpoint mutation/history yêu cầu Bearer token hợp lệ.

### Boost một product

```http
POST /api/products/{productId}/boosts
Authorization: Bearer <accessToken>
Idempotency-Key: 1bb98a91-12f8-44bd-a467-6a9fd804ab43
```

Không có request body. Response `200 OK` cho cả lần thực thi đầu tiên và replay:

```json
{
  "ledgerEntryId": 91,
  "productId": 42,
  "balanceBefore": 5,
  "balanceAfter": 4,
  "effectiveFrom": "2026-11-30T04:00:00Z",
  "boostedUntil": "2026-12-01T04:00:00Z",
  "replayed": false
}
```

Replay giữ nguyên ledger ID, balance và deadline ban đầu; chỉ `replayed` đổi thành `true`.

### Lịch sử Boost của tôi

```http
GET /api/boosts/me?page=0&size=20
Authorization: Bearer <accessToken>
```

- `page` mặc định `0`, không âm.
- `size` mặc định `20`, hợp lệ từ `1` đến `100`.
- Sort cố định `createdAt DESC, id DESC`.

Response `200 OK`:

```json
{
  "currentBalance": 4,
  "content": [
    {
      "id": 91,
      "entryType": "DEBIT",
      "sourceType": "PRODUCT_BOOST",
      "delta": -1,
      "balanceBefore": 5,
      "balanceAfter": 4,
      "productId": 42,
      "productTitle": "Áo khoác denim",
      "effectiveFrom": "2026-11-30T04:00:00Z",
      "effectiveUntil": "2026-12-01T04:00:00Z",
      "reason": null,
      "createdAt": "2026-11-30T04:00:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

History không trả `operationKey`, full email hoặc payment metadata nhạy cảm.

## 7. Product response và ranking

Mọi `ProductResponse` bổ sung:

```json
{
  "boosted": true,
  "boostedUntil": "2026-12-01T04:00:00Z"
}
```

### Public feed

Chỉ ranking trên tập product public-visible hiện có. Thứ tự:

```text
activeBoost DESC
conditional(activeBoost, boostedUntil) DESC
createdAt DESC
id DESC
```

`conditional` phải trả `null` cho deadline đã hết hạn để product expired không đứng trước product thường chỉ vì còn timestamp cũ.

### Nearby

Sau khi lọc trong bán kính:

```text
activeBoost DESC
distanceKm ASC
conditional(activeBoost, boostedUntil) DESC
createdAt DESC
id DESC
```

- Boost không đưa product ngoài bán kính vào kết quả.
- `limit` được áp dụng sau khi tính Boost + distance ordering, không cắt trước rồi mới ưu tiên.

### Search trong P2-01

P0-06 chưa thêm endpoint search. Ranking hook phải nhận `now` và có thể ghép vào query P2-01. Với default relevance/search result đã match điều kiện, active Boost là bucket ưu tiên rồi mới đến relevance/recency. Sort tường minh do user chọn như price giữ primary sort; Boost chỉ dùng làm tie-break nếu contract P2-01 quy định như vậy.

## 8. Admin adjustment contract

### Điều chỉnh số dư

```http
POST /api/admin/users/{userId}/boost-adjustments
Authorization: Bearer <adminAccessToken>
Idempotency-Key: 614ce12d-45f1-4415-aad3-f16c442e6162
Content-Type: application/json

{
  "delta": 5,
  "reason": "Bồi hoàn do sự cố hiển thị ngày 30/11"
}
```

- `delta` là số nguyên khác `0`, từ `-10000` đến `10000`.
- `reason` sau trim dài từ `3` đến `500` ký tự.
- Adjustment âm không được làm balance âm.
- Admin không có endpoint đặt balance tuyệt đối; mọi thay đổi là delta có ledger.
- Response `200 OK` trả ledger ID, user ID, delta, balance trước/sau, reason và `replayed`.

### Xem ledger của user

```http
GET /api/admin/users/{userId}/boost-ledger?page=0&size=20
Authorization: Bearer <adminAccessToken>
```

Pagination/sort giống history người dùng; admin thấy actor ID và source reference cần đối soát nhưng không thấy idempotency key.

## 9. Error contract

Lỗi dùng `ApiError` hiện có.

| Status | Trường hợp |
|---|---|
| `400` | Idempotency key, page/size, delta hoặc reason không hợp lệ |
| `401` | Endpoint bảo vệ không có JWT hợp lệ |
| `403` | Caller không phải product owner hoặc không phải admin |
| `404` | Product/user không tồn tại |
| `409` | Tin không eligible, balance không đủ, adjustment làm balance âm, key bị reuse cho payload khác hoặc arithmetic overflow |

Không trả stack trace, operation key, thông tin payment nội bộ hoặc moderation reason trong error response.

## 10. Expiry và scheduler

- Read/ranking luôn dùng `boostedUntil > clock.instant()`; hết deadline là mất priority ngay.
- Scheduler cấu hình dự kiến:
  - `app.boost.expiry.enabled=${BOOST_EXPIRY_ENABLED:true}`
  - `app.boost.expiry.cron=${BOOST_EXPIRY_CRON:0 */5 * * * *}`
  - `app.boost.expiry.batch-size=${BOOST_EXPIRY_BATCH_SIZE:100}`
- Job lấy batch product có `boostedUntil <= now`, lock từng product và kiểm tra lại deadline trước khi clear.
- Nếu một request re-Boost đã gia hạn deadline, job không được clear giá trị mới.
- Clear `boostedUntil` và ghi `BOOST_EXPIRED` trong cùng transaction; clear thành công là idempotency marker tự nhiên nên job chạy lại không ghi event thứ hai.
- Ledger giữ `effectiveUntil`, vì vậy cleanup product không làm mất lịch sử.
- Nhiều instance scheduler phải dùng database locking/claim strategy để một product chỉ được xử lý một lần.

## 11. Frontend contract

- Profile dùng danh sách `/products/mine`; chỉ tin eligible có action `Boost tin`.
- Modal xác nhận hiển thị balance hiện tại, chi phí `1`, deadline dự kiến và cảnh báo re-Boost nối thêm 24 giờ.
- Mỗi lần mở/xác nhận ý định mới tạo một UUID; retry lỗi mạng giữ nguyên UUID. Đóng modal hoặc thành công mới bỏ key.
- Pending disable submit để chống double-click. Server response là nguồn chuẩn cho balance/deadline; không tự trừ quyền lợi chỉ bằng local state.
- Thành công cập nhật/invalidate membership current, product mine/detail, public feed/nearby và boost history.
- Card/detail hiển thị badge khi `boosted=true`; countdown chỉ là trình bày và phải chuyển inactive khi deadline qua.
- History có loading, empty, error/retry, pagination và phân biệt credit/debit/adjustment.
- Admin thay handler deferred bằng modal delta + reason; không cập nhật `boostCount` giả trong local account map.

## 12. Audit contract

Thêm `AuditCategory.BOOST`, `AuditTargetType.BOOST_LEDGER` và các event:

- `BOOST_CREDITED`
- `PRODUCT_BOOSTED`
- `BOOST_ADMIN_ADJUSTED`
- `BOOST_EXPIRED`
- `BOOST_OPENING_BALANCE_MIGRATED`

Từ Phase 1, credit mới dùng category `BOOST`; audit lịch sử đã ghi category `MEMBERSHIP` không bắt buộc backfill.

Metadata theo event có thể gồm:

```json
{
  "ledgerEntryId": 91,
  "userId": 7,
  "productId": 42,
  "paymentId": 18,
  "delta": -1,
  "balanceBefore": 5,
  "balanceAfter": 4,
  "boostedUntil": "2026-12-01T04:00:00Z",
  "reason": "Bồi hoàn do sự cố hiển thị ngày 30/11"
}
```

- Chỉ gửi key phù hợp từng event.
- Không ghi operation key, product description, token, email hoặc receiving-account data.
- Mutation idempotent replay, request thất bại và transaction rollback không tạo audit mới.
- Request ID từ `AuditRequestFilter` phải được giữ nguyên.

## 13. Test matrix bắt buộc

### Backend persistence và API

- Named constraints/checks/indexes, UTC timestamps và ledger append-only.
- Opening balance bootstrap chạy một lần, retry an toàn và không cộng lại payment cũ.
- Membership confirm tạo đúng một credit ledger; confirm lặp không tạo benefit/audit thứ hai.
- Chỉ owner Boost được product `PUBLISHED` + approved + visible.
- Chặn draft/paused/reserved/sold/archive/rejected/hidden và không đổi balance/deadline.
- Boost mới và re-Boost tính deadline đúng bằng controlled clock; không dùng `sleep`.
- History privacy, pagination, stable sort và product snapshot sau hard-delete.
- Product response active/inactive đúng tại trước, đúng và sau deadline.
- Admin adjustment bắt buộc reason, hỗ trợ delta dương/âm và chặn balance âm.
- Error/status mapping không trả `500` cho business/unique race đã biết.

### Concurrency và idempotency

- Balance bằng `1`, hai product Boost đồng thời: đúng một thành công, balance cuối `0`, một debit.
- Hai request cùng key/payload: cùng business result, một ledger và một audit.
- Cùng key khác product/payload: `409`, không mutation thứ hai.
- Hai key khác nhau Boost cùng product: cả hai debit và deadline nối chính xác, không lost update.
- Payment credit đồng thời product debit và admin adjustment đồng thời debit: balance/ledger hội tụ đúng.
- Expiry job đồng thời re-Boost không clear deadline mới.
- Hai scheduler worker không tạo hai expiry audit.

Concurrency gate phải có integration test trên PostgreSQL/Testcontainers hoặc database tương đương production; H2-only không đủ để chứng minh pessimistic locking/unique-race semantics.

### Ranking và hiệu năng

- Feed active Boost trước non-Boost; expired được xếp như thường.
- Tie-breaker deadline/createdAt/id ổn định.
- Nearby lọc radius trước, sau đó Boost + distance, rồi mới limit.
- Product list/mine/detail không phát sinh query ledger từng product; active state lấy trực tiếp từ product.
- Query plan/index smoke test trên PostgreSQL với dữ liệu đủ lớn để phát hiện full scan bất hợp lý.

### Frontend

- Service gọi đúng path/header và giữ idempotency key khi retry.
- Eligibility/action state đúng cho từng listing/moderation status.
- Pending chặn double-submit; API error giữ modal/key và không tự trừ balance.
- Thành công đồng bộ balance, deadline, badge và invalidate đúng cache.
- Countdown hết hạn tự ẩn badge và lần refetch khớp server.
- User/admin history có loading/empty/error/retry/pagination.
- Admin adjustment validate delta/reason và không dùng local mock handler.

### Regression

- Membership/payment, product lifecycle, order, favorite, review/report và audit hiện có vẫn pass.
- Không còn đường ghi trực tiếp `boostBalance` ngoài `BoostBalanceService`/bootstrap được kiểm soát.
- Không còn UI thông báo “Backend MVP chưa có API Boost”.

## 14. Release và rollout gate

```powershell
# Backend
cd padobackend\padobackend
.\mvnw.cmd test

# Frontend
cd pado-shop
npm test
npm run typecheck
npm run build
```

Trước production rollout:

1. Backup database và ghi nhận tổng `SUM(users.boost_balance)` cùng số user có balance dương.
2. Deploy Backend/schema trước, chạy bootstrap và đối chiếu tổng opening ledger với baseline.
3. Smoke test payment credit, product Boost, history, feed ranking và admin adjustment.
4. Deploy Frontend sau khi API ổn định.
5. Theo dõi balance âm, duplicate operation/source key, scheduler failure và audit event trong giai đoạn đầu.

P0-06 chỉ hoàn thành khi contract khớp implementation, toàn bộ release gate pass, concurrency đã được kiểm chứng trên PostgreSQL-compatible runtime, progress log có bằng chứng và không còn mock/local state làm nguồn dữ liệu Boost.
