# Yêu thích sản phẩm

Tài liệu này là domain và API contract của P0-04. Phase 0 đã chốt hành vi, test matrix và release gate. Phase 1 đã triển khai persistence; Phase 2 đã triển khai API; Phase 3 đã hoàn tất count và viewer state; Phase 4 đã hoàn tất Frontend optimistic add/remove; Phase 5 đã nối trang `Đã lưu` vào API thật; Phase 6 đã hoàn tất audit và release gate.

## 0. Trạng thái triển khai

- Phase 0: hoàn tất contract, visibility/lifecycle policy, test matrix và release gate.
- Phase 1: hoàn tất entity `Favorite`, unique constraint, foreign key, indexes, repository và cleanup khi hard-delete product/user.
- Phase 2: hoàn tất `PUT/DELETE /api/favorites/{productId}` và `GET /api/favorites`, gồm authentication, validation, visibility, self-favorite guard, idempotency, pagination và khóa cạnh tranh theo product.
- Phase 3: mọi `ProductResponse` có `favoriteCount` và `favoritedByCurrentUser`, dùng một aggregate query theo tập product ID qua assembler chung, không N+1.
- Phase 4: Frontend dùng chung một `Product` cache model và favorite mutation cho card/detail, có guest auth gate, optimistic count/viewer state, server reconciliation, rollback toàn bộ snapshot, chống request trùng và reset cache khi auth thay đổi.
- Phase 5: tab `Đã lưu` gọi favorite page API thật, có total badge, loading/error/retry/empty state, pagination và optimistic remove dùng chung với card/detail.
- Phase 6: add/remove ghi `FAVORITE_ADDED/REMOVED` đúng một lần cho thay đổi thật, giữ request ID và metadata tối thiểu; request idempotent hoặc cạnh tranh không ghi event lặp.
- P0-04 hoàn tất trong phạm vi source; rollout production được theo dõi như công việc vận hành riêng.
- Bằng chứng release gate: Backend 56/56 tests pass; Frontend 23/23 test files và 104/104 tests pass; Frontend typecheck và production build pass.

## 1. Mục tiêu và phạm vi

- Lưu yêu thích thật theo tài khoản, dùng thống nhất ở product card, trang chi tiết và tab `Đã lưu`.
- Product response có số lượt yêu thích và trạng thái của người xem hiện tại.
- Mutation ở Frontend cập nhật lạc quan và rollback đầy đủ khi API lỗi.
- Add/remove idempotent, an toàn khi có request đồng thời và có audit cho thay đổi thật.
- Danh sách đã lưu có pagination và tuân theo visibility contract của P0-03.

Ngoài phạm vi P0-04:

- Notification khi giảm giá hoặc có người hỏi mua thuộc P1-01.
- Sort/filter favorite phía server trên feed/search thuộc P2-01.
- Analytics/funnel favorite thuộc P2-02.

## 2. Domain model

Entity `Favorite` có các trường tối thiểu:

| Field | Quy tắc |
|---|---|
| `id` | `BIGINT`, primary key, identity |
| `user_id` | Bắt buộc, foreign key tới `users.id` |
| `product_id` | Bắt buộc, foreign key tới `products.id` |
| `created_at` | UTC timestamp, immutable |

Invariant database:

- Unique constraint `uk_favorites_user_product (user_id, product_id)`.
- Index `idx_favorites_user_created (user_id, created_at)` phục vụ trang đã lưu.
- Index `idx_favorites_product (product_id)` phục vụ aggregate count.
- Xóa product hoặc user phải dọn các favorite liên quan trong cùng transaction, không để orphan row hoặc lỗi foreign key.

## 3. Visibility và lifecycle policy

### Thêm yêu thích

Chỉ thêm được khi product đồng thời:

```text
listingStatus in (PUBLISHED, RESERVED, SOLD)
moderationStatus = APPROVED
moderationHidden = false
```

Đây là cùng tập trạng thái được xem ở public detail trong P0-03. Không cho user tự yêu thích product của chính mình; trả `409 Conflict`.

Product không tồn tại hoặc không public-detail-visible được trả như `404 Not Found` để không làm lộ tin ẩn.

### Xóa yêu thích

- User chỉ xóa quan hệ của chính mình.
- Xóa một quan hệ không tồn tại vẫn thành công và không tạo audit.
- Nếu product đã bị ẩn/archive nhưng quan hệ còn tồn tại, user vẫn được xóa quan hệ bằng product ID.

### Danh sách đã lưu

- Chỉ trả `PUBLISHED`, `RESERVED`, `SOLD` đã được duyệt và không bị ẩn.
- `DRAFT`, `PAUSED`, `ARCHIVED`, `REJECTED` không xuất hiện.
- Quan hệ với product bị ẩn/archive được giữ lại, không âm thầm xóa dữ liệu người dùng. Hard delete mới dọn quan hệ.
- `RESERVED` và `SOLD` vẫn có thể xuất hiện với badge trạng thái nhưng không thể mua.
- Sort cố định theo `Favorite.createdAt DESC`, sau đó `Favorite.id DESC` để thứ tự ổn định.

## 4. API contract

Mọi endpoint `/api/favorites/**` yêu cầu Bearer token hợp lệ.

### Thêm yêu thích

```http
PUT /api/favorites/{productId}
Authorization: Bearer <token>
```

Response `200 OK`, kể cả khi quan hệ đã tồn tại:

```json
{
  "productId": 42,
  "favoriteCount": 12,
  "favoritedByCurrentUser": true
}
```

### Xóa yêu thích

```http
DELETE /api/favorites/{productId}
Authorization: Bearer <token>
```

Response `200 OK`, kể cả khi quan hệ không tồn tại:

```json
{
  "productId": 42,
  "favoriteCount": 11,
  "favoritedByCurrentUser": false
}
```

### Danh sách đã lưu

```http
GET /api/favorites?page=0&size=20
Authorization: Bearer <token>
```

- `page` mặc định `0`, không âm.
- `size` mặc định `20`, hợp lệ từ `1` đến `100`.

Response `200 OK`:

```json
{
  "content": [
    {
      "favoritedAt": "2026-11-29T04:00:00Z",
      "product": {
        "id": 42,
        "title": "Áo khoác denim",
        "favoriteCount": 12,
        "favoritedByCurrentUser": true
      }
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

DTO dự kiến:

- `FavoriteStateResponse(productId, favoriteCount, favoritedByCurrentUser)`.
- `FavoriteItemResponse(favoritedAt, product)`.
- `FavoritePageResponse(content, page, size, totalElements, totalPages, first, last)`.

## 5. Product response contract

Mọi `ProductResponse` bổ sung:

```json
{
  "favoriteCount": 12,
  "favoritedByCurrentUser": false
}
```

- `favoriteCount` là số quan hệ favorite hiện có của product và không âm.
- Guest luôn nhận `favoritedByCurrentUser = false`.
- User đã đăng nhập nhận viewer state của chính họ.
- Contract áp dụng đồng nhất cho list, nearby, detail, mine, lifecycle mutation và product nằm trong favorite page.
- Dùng response assembler chung; không để từng service tự gắn default khác nhau.

## 6. Idempotency, concurrency và hiệu năng

- Unique constraint là lớp bảo vệ cuối cùng khi hai request add chạy đồng thời.
- Hai request add đồng thời chỉ tạo một row, count chỉ tăng một và không trả `500`.
- Hai request remove đồng thời kết thúc ở cùng trạng thái `false`, count không âm.
- Audit chỉ phát sinh cho transaction thực sự insert/delete.
- Aggregate count/viewer state phải chạy theo tập product ID, không gọi `count`/`exists` cho từng product.

Query budget mục tiêu:

| Luồng | Tối đa |
|---|---:|
| Product list/nearby, guest hoặc authenticated | 4 query |
| Product detail | 2 query |
| Favorite page | 5 query |

Các budget này được khóa bằng integration/performance test để ngăn N+1.

## 7. Frontend cache và optimistic UI

- Cache product list/detail/nearby/mine dùng cùng model `Product`; không trộn `ApiProduct[]` và `Product[]` trong các cache cần optimistic update.
- Mutation dùng một hook chung cho card, detail và trang đã lưu.
- `onMutate`: cancel query, snapshot dữ liệu liên quan, đổi viewer state/count ngay.
- `onError`: phục hồi toàn bộ snapshot.
- `onSuccess`: áp dụng `favoriteCount` chính xác từ server.
- `onSettled`: invalidate các query cần đối soát.
- Login/logout phải reset hoặc invalidate product/favorite query để không rò viewer state giữa guest và các tài khoản.
- Khi remove ở tab `Đã lưu`, item và pagination count được cập nhật lạc quan; lỗi phải đưa item về đúng vị trí.

## 8. Audit contract

Chỉ ghi hai event đã có sẵn:

- `FAVORITE_ADDED`
- `FAVORITE_REMOVED`

Audit dùng `targetType = FAVORITE`, `targetId = favorite.id` và metadata tối thiểu:

```json
{
  "productId": 42,
  "ownerUserId": 7,
  "favoriteCountAfter": 12
}
```

Không ghi token, nội dung mô tả sản phẩm hoặc dữ liệu nhạy cảm. Request ID từ `AuditRequestFilter` phải được giữ nguyên.

## 9. Test matrix bắt buộc

### Backend

- Schema, foreign key, unique constraint và index.
- `401` cho add/remove/list không đăng nhập.
- Add thành công; add lặp lại và add đồng thời vẫn chỉ có một row.
- Chặn self-favorite bằng `409`.
- Add product không tồn tại/không public-visible trả `404`.
- Remove thành công; remove lặp lại/đồng thời vẫn idempotent.
- Pagination, thứ tự ổn định và giới hạn page size.
- Hidden/archive biến mất khỏi list nhưng quan hệ được giữ; hard delete dọn quan hệ.
- Count và viewer state đúng cho guest, user A, user B và owner.
- Audit chỉ có một event cho mỗi thay đổi thật, đúng metadata và request ID.
- Query-count regression cho list/detail/favorite page.

### Frontend

- Service gọi đúng method/path và map page response.
- Guest click heart mở auth modal, không mutation API.
- Card/detail dùng viewer state từ API, không local state độc lập.
- Optimistic add/remove cập nhật ngay và đồng bộ các bản sao của cùng product.
- API error rollback state, count và favorite page item.
- Chặn double-click khi mutation đang pending.
- Tab `Đã lưu` có loading, empty, error/retry và pagination/xem thêm.
- Homepage sort `Yêu thích nhất` bằng `favoriteCount` thật.
- Login/logout không tái sử dụng viewer state của phiên trước.

## 10. Release gate

```powershell
# Backend
.\mvnw.cmd test

# Frontend
npm test
npm run typecheck
npm run build
```

P0-04 chỉ hoàn thành khi không còn local state/mock làm nguồn dữ liệu favorite, toàn bộ release gate pass, `FAVORITE_API.md` khớp implementation và progress log có bằng chứng kiểm thử.

