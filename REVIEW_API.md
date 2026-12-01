# Đánh giá sau giao dịch

Tài liệu này là domain và API contract của P0-05. Phase 0 đã chốt policy, DTO, concurrency, aggregate, moderation, test matrix và release gate. Phase 1–2 đã triển khai persistence cùng mutation/order-scoped API; public list và aggregate bắt đầu từ Phase 3.

## 0. Trạng thái triển khai

- Phase 0: hoàn tất contract và test/release gate.
- Phase 1: hoàn tất `Review`, criteria collection, `SellerReviewResponse`, named constraints/indexes, repositories và persistence tests.
- Phase 2: hoàn tất create/get/update review, seller-response upsert, eligibility, edit window, locking/version và integration tests.
- Phase 3: hoàn tất public seller list, aggregate rating và batch viewer state cho order/user/product.
- Phase 4: hoàn tất Frontend create/edit/list, seller response, profile/product detail và aggregate thật.
- Phase 5: hoàn tất report target `REVIEW`, admin action `HIDE_REVIEW` và đồng bộ public aggregate.
- Phase 6: hoàn tất audit chuyên biệt và release verification; toàn bộ Backend 80/80 tests, Frontend 117/117 tests, typecheck và production build đều pass.

## 1. Mục tiêu và phạm vi

- Chỉ buyer của một order `COMPLETED` được đánh giá seller của giao dịch đó.
- Mỗi order có tối đa một review và mỗi review có tối đa một seller response.
- Review được sửa trong thời hạn cố định tại lúc tạo; seller response được phép sửa nhưng không tạo thêm response thứ hai.
- Rating/count của seller được tính từ review công khai thật, không dùng mock và không duy trì counter thủ công trên `User`.
- Review có thể bị báo cáo và ẩn bởi moderation; review bị ẩn không tham gia aggregate công khai.
- Dữ liệu review được giữ như bằng chứng giao dịch khi product hoặc user bị hard-delete theo cơ chế hiện tại.

Ngoài phạm vi P0-05:

- Notification tập trung khi có review/response thuộc P1-01.
- Tranh chấp, hoàn tiền và khiếu nại order thuộc P1-02.
- Analytics review/funnel thuộc P2-02.
- Report riêng cho phần seller response là phần mở rộng sau P0-05; target `REVIEW` trong phase này đại diện cho nội dung review của buyer.
- Migration versioned/rollback production thuộc P2-04; source hiện tiếp tục dùng cơ chế Hibernate `ddl-auto` của dự án.

## 2. Invariant và lifecycle

### Eligibility

Review chỉ được tạo khi đồng thời thỏa mãn:

```text
authenticatedUser.id = order.buyerId
order.status = COMPLETED
order.completedAt != null
order.buyerId != order.sellerId
review(order.id) chưa tồn tại
```

- Seller, admin hoặc user ngoài giao dịch không được tạo review thay buyer.
- Product hiện đã bán, archive, bị ẩn hoặc đã hard-delete không làm mất quyền review của một order đã `COMPLETED`.
- Seller đang bị đình chỉ không làm mất review lịch sử; enforcement tài khoản vẫn do security/moderation hiện có xử lý.

### Review lifecycle

```text
không có review --buyer tạo--> VISIBLE --admin HIDE_REVIEW--> HIDDEN
                                      |
                                      +--buyer sửa trong edit window--> VISIBLE
```

- Buyer không có API xóa review.
- Review `HIDDEN` là terminal đối với public API và không được buyer sửa.
- Dismiss report không đổi trạng thái review.
- P0-05 không có action unhide; nếu sau này cần khôi phục phải bổ sung action và audit riêng.

### Edit window

- Cấu hình dự kiến: `app.review.edit-window-days=${REVIEW_EDIT_WINDOW_DAYS:7}`.
- Khi tạo review, server lưu `editableUntil = createdAt + configuredDays`.
- Thay đổi cấu hình sau này không làm thay đổi deadline của review đã tồn tại.
- So sánh thời gian theo UTC/server clock; tại đúng `editableUntil`, review không còn sửa được.
- Seller response không có edit deadline trong P0-05.

## 3. Domain model

### Entity `Review`

| Field | Quy tắc |
|---|---|
| `id` | `BIGINT`, primary key, identity |
| `order_id` | Bắt buộc, foreign key tới `purchase_orders.id`, unique |
| `product_id` | Snapshot ID từ order, bắt buộc |
| `reviewer_id` | Snapshot `order.buyerId`, bắt buộc |
| `seller_id` | Snapshot `order.sellerId`, bắt buộc |
| `rating` | Số nguyên từ `1` đến `5` |
| `content` | Tùy chọn, trim, tối đa 2.000 ký tự |
| `moderation_status` | `VISIBLE` hoặc `HIDDEN`, mặc định `VISIBLE` |
| `editable_until` | UTC timestamp, immutable sau khi tạo |
| `created_at` | UTC timestamp, immutable |
| `updated_at` | UTC timestamp |
| `version` | Optimistic-lock version |

Criteria là `Set<ReviewCriterion>` lưu trong bảng `review_criteria`:

- `DESCRIPTION_ACCURACY`
- `ITEM_CONDITION`
- `COMMUNICATION`
- `DELIVERY`

Request có thể gửi từ 0 đến 4 criteria; duplicate được chuẩn hóa thành set. Giá trị lạ bị từ chối bằng `400 Bad Request`.

### Entity `SellerReviewResponse`

| Field | Quy tắc |
|---|---|
| `id` | `BIGINT`, primary key, identity |
| `review_id` | Bắt buộc, foreign key tới `reviews.id`, unique |
| `seller_id` | Snapshot seller ID, bắt buộc |
| `content` | Bắt buộc sau trim, từ 1 đến 2.000 ký tự |
| `created_at` | UTC timestamp, immutable |
| `updated_at` | UTC timestamp |
| `version` | Optimistic-lock version |

Seller response là entity 1–1 riêng vì có ownership, timestamps, optimistic lock và audit lifecycle độc lập. `PUT` lần đầu tạo row; các lần sau cập nhật cùng row.

Trong JPA, liên kết order/review được map lazy và cardinality 1–1 được thực thi bằng named unique constraint ở database. Cách này giữ đúng tên constraint trên cả H2 test và PostgreSQL thay vì để provider tự sinh tên vô danh.

### Constraint và index

- `uk_reviews_order (order_id)` bảo vệ một review/order ở tầng database.
- Check constraint `rating between 1 and 5` nếu database/runtime hiện tại hỗ trợ ổn định; Bean Validation vẫn là lớp kiểm tra API.
- `uk_seller_review_responses_review (review_id)` bảo vệ một response/review.
- `idx_reviews_seller_status_created (seller_id, moderation_status, created_at)` phục vụ public list và aggregate.
- `idx_reviews_product (product_id)` phục vụ truy vết product/order.
- `idx_reviews_reviewer_created (reviewer_id, created_at)` phục vụ history/audit.

`reviewer_id`, `seller_id` và `product_id` là snapshot ID giống cách `PurchaseOrder` đang lưu participant/product. Không tạo foreign key tới user/product để việc hard-delete hiện tại không xóa hoặc làm hỏng bằng chứng giao dịch. `order_id` là liên kết chuẩn và order không có luồng hard-delete công khai.

## 4. Authorization và visibility

| Hành động | Quyền |
|---|---|
| Tạo review | Buyer của order `COMPLETED` |
| Xem review theo order | Buyer hoặc seller của order; thấy cả trạng thái moderation |
| Sửa review | Chính buyer, còn edit window, review `VISIBLE` |
| Tạo/sửa seller response | Seller của order, review `VISIBLE` |
| List review seller | Public; chỉ trả review `VISIBLE` |
| Report review | User đã đăng nhập, không phải reviewer, review `VISIBLE` |
| Ẩn review | Admin qua report flow |

- Với user ngoài giao dịch, lookup theo order/review trả `404` để không xác nhận tài nguyên riêng tư có tồn tại.
- Với participant đúng giao dịch nhưng sai vai trò, trả `403`.
- Public list không trả email buyer/seller. `reviewerDisplayName` được tạo từ public-safe handle hiện có; không trả full email trong review public DTO.
- Buyer/seller vẫn có thể xem review bị `HIDDEN` qua order endpoint để biết trạng thái, nhưng nội dung không xuất hiện ở product detail/profile công khai.

## 5. API contract

Các mutation và order-scoped read yêu cầu:

```http
Authorization: Bearer <accessToken>
```

### Tạo review

```http
POST /api/orders/{orderId}/review
Content-Type: application/json

{
  "rating": 5,
  "criteria": ["DESCRIPTION_ACCURACY", "ITEM_CONDITION", "COMMUNICATION"],
  "content": "Sản phẩm đúng mô tả, người bán giao tiếp tốt."
}
```

Response `201 Created`: `ReviewResponse`.

### Xem review của order

```http
GET /api/orders/{orderId}/review
Authorization: Bearer <accessToken>
```

- Chỉ buyer hoặc seller của order được gọi.
- Response `200 OK` khi đã có review.
- Response `404 Not Found` khi chưa có review hoặc caller không phải participant.

### Sửa review

```http
PUT /api/reviews/{reviewId}
Content-Type: application/json

{
  "rating": 4,
  "criteria": ["DESCRIPTION_ACCURACY", "COMMUNICATION"],
  "content": "Cập nhật nhận xét sau khi kiểm tra lại sản phẩm.",
  "version": 0
}
```

- Request gửi toàn bộ ba trường nghiệp vụ theo semantics thay thế resource.
- `version` bắt buộc để phát hiện form cũ/lost update.
- Response `200 OK`: `ReviewResponse` đã cập nhật.

### Tạo hoặc sửa seller response

```http
PUT /api/reviews/{reviewId}/response
Content-Type: application/json

{
  "content": "Cảm ơn bạn đã phản hồi.",
  "version": null
}
```

- `version = null` chỉ hợp lệ khi chưa có response.
- Khi response đã tồn tại, client phải gửi version hiện tại.
- Response `200 OK`: `SellerReviewResponse` cho cả create và update để giữ semantics upsert/idempotent theo resource.

### List review công khai của seller

```http
GET /api/users/{sellerId}/reviews?page=0&size=10
```

- Không bắt buộc đăng nhập.
- `page` mặc định `0`, không âm.
- `size` mặc định `10`, hợp lệ từ `1` đến `50`.
- Sort cố định: `createdAt DESC`, sau đó `id DESC`.
- Chỉ trả review `VISIBLE`.

Response `200 OK`:

```json
{
  "sellerId": 7,
  "ratingAverage": 4.67,
  "reviewCount": 3,
  "content": [
    {
      "id": 31,
      "orderId": 12,
      "productId": 42,
      "productTitle": "Áo khoác denim",
      "productImageUrl": "https://cdn.example.com/product.jpg",
      "reviewerId": 9,
      "reviewerDisplayName": "nguyen-a",
      "sellerId": 7,
      "rating": 5,
      "criteria": ["DESCRIPTION_ACCURACY", "COMMUNICATION"],
      "content": "Sản phẩm đúng mô tả.",
      "moderationStatus": "VISIBLE",
      "editableUntil": "2026-12-06T04:00:00Z",
      "editableByCurrentUser": false,
      "respondableByCurrentUser": false,
      "sellerResponse": {
        "id": 8,
        "sellerId": 7,
        "content": "Cảm ơn bạn.",
        "createdAt": "2026-11-29T05:00:00Z",
        "updatedAt": "2026-11-29T05:00:00Z",
        "version": 0
      },
      "createdAt": "2026-11-29T04:00:00Z",
      "updatedAt": "2026-11-29T04:00:00Z",
      "version": 0
    }
  ],
  "page": 0,
  "size": 10,
  "totalElements": 3,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

`productTitle` và `productImageUrl` lấy từ snapshot trên `PurchaseOrder`, vì product có thể đã archive hoặc hard-delete.

## 6. Response integration

### `OrderResponse`

Các endpoint order participant bổ sung viewer state:

```json
{
  "reviewId": 31,
  "reviewed": true,
  "reviewEditableUntil": "2026-12-06T04:00:00Z",
  "reviewEditableByCurrentUser": true,
  "sellerResponded": false
}
```

- Order chưa có review: `reviewId = null`, `reviewed = false`, deadline `null`.
- `reviewEditableByCurrentUser` chỉ true với buyer, review `VISIBLE` và chưa hết deadline.
- Viewer state được assemble theo tập order ID, không query review từng order.

### `UserResponse`

User response bổ sung:

```json
{
  "ratingAverage": 4.67,
  "reviewCount": 3
}
```

### `ProductResponse`

Product response bổ sung aggregate của owner/seller:

```json
{
  "sellerRatingAverage": 4.67,
  "sellerReviewCount": 3
}
```

- Seller chưa có review: average là `null`, count là `0`.
- Frontend hiển thị “Chưa có đánh giá”; không thay `null` bằng `5.0`.
- Product list/detail/nearby/mine dùng chung assembler và batch aggregate theo tập seller ID.

## 7. Aggregate và hiệu năng

- Chỉ review `VISIBLE` tham gia `AVG(rating)` và `COUNT(*)`.
- Average trả về tối đa hai chữ số thập phân, làm tròn `HALF_UP`; UI có thể format một chữ số.
- Update rating được phản ánh ngay ở aggregate sau transaction commit.
- `HIDE_REVIEW` loại review khỏi aggregate ngay; không cập nhật counter thủ công.
- Seller response không ảnh hưởng rating/count.
- List response lấy aggregate bằng một projection/query, không tải toàn bộ review vào memory.
- Product list batch aggregate theo seller ID để tránh N+1.

Query budget đã được khóa ở Phase 3:

| Luồng | Phần query review bổ sung tối đa |
|---|---:|
| Product list/nearby/mine | 1 aggregate query theo tập seller ID |
| Product detail | 1 aggregate query; review page là request riêng |
| Order purchases/sales | 1 review-state query theo tập order ID |
| Seller review page | Tối đa 5 query review: page/count + batch response + batch criteria + aggregate; thêm 1 query xác nhận seller |

## 8. Concurrency và consistency

- Create review lock order bằng `findByIdForUpdate`; unique constraint `order_id` là lớp bảo vệ cuối.
- Hai create request đồng thời hội tụ về một review; một request thành công, request còn lại nhận `409`, không trả `500`.
- `Review` và `SellerReviewResponse` dùng `@Version`.
- Update với version cũ trả `409 Conflict` và không ghi đè dữ liệu mới.
- Eligibility, deadline và moderation status được kiểm tra lại trong transaction, không tin viewer state từ Frontend.
- Audit chỉ được ghi sau mutation thật; create/update cạnh tranh không tạo audit cho transaction thất bại.

## 9. Error contract

Lỗi dùng `ApiError` hiện có:

```json
{
  "timestamp": "2026-11-29T04:00:00Z",
  "status": 409,
  "error": "Conflict",
  "message": "The review edit window has expired",
  "path": "/api/reviews/31"
}
```

| Status | Trường hợp |
|---|---|
| `400` | Rating/criteria/content/version/page/size không hợp lệ |
| `401` | Endpoint bảo vệ không có JWT hợp lệ |
| `403` | Participant đúng order nhưng sai vai trò |
| `404` | Order/review/seller không tồn tại, caller ngoài giao dịch, hoặc review không public-visible |
| `409` | Order chưa `COMPLETED`, đã có review, edit window hết hạn, review bị ẩn, version conflict hoặc race unique constraint |

Không trả stack trace, email đầy đủ hoặc nội dung moderation nội bộ trong error response.

## 10. Report và moderation contract

Mở rộng report hiện có:

```json
{
  "targetType": "REVIEW",
  "targetId": 31,
  "reason": "HARASSMENT",
  "details": "Nội dung đánh giá có ngôn từ công kích.",
  "evidenceUrls": []
}
```

- Thêm `REVIEW` vào `ReportTargetType`.
- Review phải tồn tại và `VISIBLE`.
- Reviewer không được report review của chính mình.
- `reportedUserId` là `review.reviewerId`.
- `targetLabel` dùng snapshot không nhạy cảm, ví dụ `Review for order PD-00012`.
- Quy tắc một active report/reporter/target và quota hiện có tiếp tục áp dụng.

Admin bổ sung action:

- `HIDE_REVIEW`: chỉ hợp lệ với target `REVIEW`.
- Action chuyển review sang `HIDDEN`, giữ nguyên row/content cho admin/audit và làm aggregate công khai thay đổi.
- `WARN_USER`/`SUSPEND_USER` vẫn áp dụng cho `reportedUserId` theo policy hiện có.
- `NONE` và dismiss không thay đổi review.

## 11. Frontend contract

- Modal profile giữ `orderId`/`ApiOrder`, không dùng product title làm định danh.
- Modal phân biệt create và edit từ review state của order; edit preload dữ liệu server.
- Form có pending/error/retry; API lỗi không đóng modal hoặc làm mất input.
- Sau create/update/response/hide phải invalidate các query liên quan: orders, seller reviews, product list/detail, current user và admin reports.
- Nút order hiển thị `Đánh giá`, `Sửa đánh giá` hoặc `Đã đánh giá` theo viewer state/deadline.
- Seller thấy review/response form trong sales flow.
- Profile và product detail dùng aggregate thật; seller chưa có review hiển thị empty state.
- Review public có nút report; guest được đưa qua auth gate trước khi mutation.
- Phase 0 không yêu cầu optimistic update cho review; server response là nguồn chuẩn để tránh sai aggregate/deadline.

## 12. Audit contract

Phase 6 bổ sung:

- `AuditCategory.REVIEW`
- `AuditTargetType.REVIEW`
- `REVIEW_CREATED`
- `REVIEW_UPDATED`
- `REVIEW_RESPONSE_CREATED`
- `REVIEW_RESPONSE_UPDATED`
- `REVIEW_MODERATION_HIDDEN`

Metadata tối thiểu:

```json
{
  "orderId": 12,
  "productId": 42,
  "reviewerId": 9,
  "sellerId": 7,
  "ratingBefore": 4,
  "ratingAfter": 5,
  "reportId": 18
}
```

- Chỉ gửi key phù hợp từng event.
- Không copy `content`, seller response, email, token hoặc moderation note vào audit metadata.
- Report lifecycle vẫn ghi các event `REPORT_*` hiện có; `REVIEW_MODERATION_HIDDEN` ghi riêng cho mutation review.
- Request ID từ `AuditRequestFilter` phải được giữ nguyên.

## 13. Test matrix bắt buộc

### Backend

- Schema, named foreign key, unique constraints, indexes và optimistic version.
- Chỉ buyer của order `COMPLETED` có `completedAt` mới tạo được review.
- Chặn seller, admin, user ngoài giao dịch và self-transaction bất hợp lệ.
- Một review/order cho request tuần tự và đồng thời; race không trả `500`.
- Rating `1..5`, criteria enum/set và giới hạn content.
- Edit trước deadline thành công; tại/sau deadline, hidden review và stale version bị chặn.
- Seller response create/update đúng seller, unique và stale-version safe.
- Public list chỉ có `VISIBLE`, sort/pagination ổn định, không lộ email.
- Aggregate đúng khi create, update và hide; seller chưa có review trả `null/0`.
- Order viewer state đúng cho buyer/seller và được batch assemble.
- Product/User response có aggregate thật và không N+1.
- Create report review, chặn self-report/hidden review và active-report duplicate.
- `HIDE_REVIEW` chỉ dùng cho review; hide làm đổi public list/aggregate.
- Audit đúng actor/target/metadata/request ID và không chứa content.

Các test deadline phải dùng clock điều khiển được, không `sleep`.

### Frontend

- Review service gọi đúng method/path và map page/DTO.
- Modal create/edit dùng order ID, preload dữ liệu và validate rating/content.
- Pending chặn double submit; error giữ nguyên form và cho retry.
- Order button state đúng theo `reviewed`/deadline.
- Seller response form create/update và error state.
- Profile/product detail hiển thị aggregate/list thật, gồm loading/empty/error/pagination.
- Seller chưa có review không hiển thị rating `5.0` giả.
- Report review gọi report API với `targetType=REVIEW`.
- Admin panel filter/resolve `REVIEW` và `HIDE_REVIEW`.
- Mutation invalidate đúng orders/reviews/products/user/reports cache.

### Regression

- Auth, product lifecycle, order, chat, favorite, report và audit test hiện có vẫn pass.
- Không còn modal submit local hoặc hard-code rating/count làm nguồn dữ liệu nghiệp vụ.

## 14. Release gate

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

P0-05 chỉ hoàn thành khi toàn bộ release gate pass, `REVIEW_API.md` khớp implementation, progress log có bằng chứng kiểm thử và không còn review/rating mock trong luồng người dùng.

