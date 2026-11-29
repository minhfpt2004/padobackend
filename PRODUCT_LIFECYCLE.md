# Vòng đời tin đăng sản phẩm

Tài liệu này là domain contract của P0-03. Schema, API và giao diện phải tuân theo contract này; client không được gửi một trạng thái đích tùy ý.

## 1. Hai trục trạng thái

Trạng thái thương mại và quyết định kiểm duyệt được tách riêng để không làm mất thông tin. Ví dụ, một tin `RESERVED` hoặc `SOLD` vẫn có thể bị từ chối bởi moderation.

### ListingStatus

```text
DRAFT --publish--> PUBLISHED --order confirmed--> RESERVED --order completed--> SOLD
                         |
                         +--pause--> PAUSED --republish--> PUBLISHED

DRAFT / PUBLISHED / PAUSED --archive--> ARCHIVED
RESERVED --confirmed order cancelled--> PUBLISHED
```

- `DRAFT`: bản nháp của chủ tin, không công khai và không thể đặt mua.
- `PUBLISHED`: tin đang bán công khai và có thể đặt mua nếu moderation đã duyệt.
- `PAUSED`: chủ tin tạm dừng bán; có thể đăng lại.
- `RESERVED`: seller đã chọn một order; không nhận thêm order.
- `SOLD`: order đã hoàn tất; trạng thái kết thúc.
- `ARCHIVED`: chủ tin lưu trữ; trạng thái kết thúc.

### ProductModerationStatus

```text
APPROVED --admin moderation--> REJECTED
```

- `APPROVED`: không bị moderation chặn.
- `REJECTED`: bị ẩn/từ chối bởi admin; lý do được lưu riêng.
- P0-03 chưa cung cấp thao tác tự khôi phục từ `REJECTED`. Một luồng admin review/reapprove phải được thiết kế riêng nếu cần.

## 2. Transition và thẩm quyền

| Command | Từ | Sang | Thẩm quyền |
|---|---|---|---|
| `PUBLISH` | `DRAFT` | `PUBLISHED` | Owner |
| `PAUSE` | `PUBLISHED` | `PAUSED` | Owner |
| `REPUBLISH` | `PAUSED` | `PUBLISHED` | Owner |
| `ARCHIVE` | `DRAFT`, `PUBLISHED`, `PAUSED` | `ARCHIVED` | Owner |
| `RESERVE` | `PUBLISHED` | `RESERVED` | Order service |
| `COMPLETE_SALE` | `RESERVED` | `SOLD` | Order service |
| `RELEASE_RESERVATION` | `RESERVED` | `PUBLISHED` | Order service |

Các trạng thái `SOLD` và `ARCHIVED` là terminal. Moderation là trục độc lập và chỉ admin mới được chuyển sang `REJECTED`.

## 3. Khả năng hiển thị và đặt mua

Một tin chỉ được hiển thị trên feed/search/nearby và được tạo order khi đồng thời:

```text
listingStatus = PUBLISHED
moderationStatus = APPROVED
```

- Owner và admin có thể xem trạng thái không công khai qua API có xác thực.
- Detail công khai của `DRAFT`, `PAUSED`, `ARCHIVED` hoặc moderation `REJECTED` phải trả về như tài nguyên không tồn tại.
- `RESERVED` và `SOLD` không xuất hiện trên feed; quyền xem detail trực tiếp sẽ được chốt trong API implementation nhưng không được phép tạo order.

## 4. Quy tắc phối hợp với order

- Order mới chỉ được tạo cho tin `PUBLISHED + APPROVED`.
- Order `PENDING` không đổi trạng thái tin.
- Xác nhận một order chuyển tin sang `RESERVED` và hủy các ứng viên `PENDING` khác.
- Hoàn tất order chuyển `RESERVED` sang `SOLD`.
- Hủy order đã xác nhận chuyển `RESERVED` về `PUBLISHED` nếu moderation vẫn `APPROVED`.
- Owner không được edit, pause hoặc archive khi có order `PENDING`/`CONFIRMED`.
- Moderation reject phải xử lý các order chưa hoàn tất trong cùng transaction; quy tắc chi tiết được kiểm thử ở bước tích hợp Order–Moderation.

## 5. Invariant kỹ thuật

- Request tạo/sửa sản phẩm không nhận `sold`, `listingStatus` hoặc `moderationStatus` từ client.
- Mọi thay đổi trạng thái đi qua command và policy ở Backend.
- Transition nghiệp vụ dùng khóa product và phát hiện cập nhật xung đột.
- Mọi transition ghi audit gồm trạng thái cũ/mới và correlation ID; không ghi nội dung nhạy cảm của tin.
- Migration từ dữ liệu cũ phải idempotent và giữ khả năng rollback trong giai đoạn tương thích.

## 6. Migration dữ liệu cũ (P0-03 bước 2)

Backend bổ sung bốn cột trên `products`:

- `listing_status`: mặc định `PUBLISHED`, không null.
- `moderation_status`: mặc định `APPROVED`, không null.
- `status_changed_at`: thời điểm trạng thái gần nhất thay đổi, không null.
- `version`: optimistic locking, mặc định `0`, không null.

Migration `P0_03_PRODUCT_LIFECYCLE_V1` chạy một lần khi Backend khởi động và ghi marker vào `app_schema_migrations`. Thứ tự ưu tiên khi backfill `listing_status` là:

1. Có order `COMPLETED` → `SOLD`.
2. Có order `CONFIRMED` → `RESERVED`.
3. `products.sold = true` → `SOLD`.
4. Còn lại → `PUBLISHED`.

`moderation_hidden = true` được chuyển thành `moderation_status = REJECTED`; các bản ghi còn lại là `APPROVED`. Order `COMPLETED` được ưu tiên hơn `CONFIRMED` nếu dữ liệu cũ đang không nhất quán.

Trong giai đoạn tương thích, Backend tiếp tục dual-write `sold`/`moderation_hidden` cùng trạng thái mới để có thể rollback về phiên bản cũ. Không xóa hai cột legacy trước khi API, FE và dữ liệu production đã chuyển đổi hoàn toàn.

Có thể tắt runner bằng `PRODUCT_LIFECYCLE_MIGRATION_ENABLED=false`. Với Supabase, cần backup trước khi deploy; sau khi khởi động kiểm tra marker, phân bố trạng thái và audit `PRODUCT_STATUS_MIGRATED` trước khi cho phép traffic mutation.

## 7. API vòng đời dành cho chủ tin (P0-03 bước 3)

| Method | Endpoint | Kết quả |
|---|---|---|
| `POST` | `/api/products` | Tạo tin `PUBLISHED` để tương thích client hiện tại |
| `POST` | `/api/products/drafts` | Tạo tin `DRAFT` |
| `PATCH` | `/api/products/{id}/publish` | `DRAFT → PUBLISHED` |
| `PATCH` | `/api/products/{id}/pause` | `PUBLISHED → PAUSED` |
| `PATCH` | `/api/products/{id}/republish` | `PAUSED → PUBLISHED` |
| `PATCH` | `/api/products/{id}/archive` | `DRAFT/PUBLISHED/PAUSED → ARCHIVED` |

- Client không được gửi `sold`, `listingStatus` hoặc `moderationStatus` để điều khiển trạng thái. Trường `sold` chỉ còn trong response để tương thích FE cũ.
- Chỉ owner được gọi các command; đăng nhập sai owner trả `403`, tài nguyên không tồn tại trả `404`, transition sai hoặc có order `PENDING/CONFIRMED` chặn thao tác trả `409`.
- Transition khóa bản ghi product, cập nhật `statusChangedAt`, dual-write `sold` và ghi audit gồm trạng thái cũ/mới.
- Product response trả `listingStatus`, `moderationStatus`, `statusChangedAt` và `version`.
- Draft/paused/archived không đọc được qua public detail và draft không thể tạo order. Feed/nearby chỉ lấy `PUBLISHED + APPROVED`; owner vẫn xem mọi trạng thái qua `/api/products/mine`.

## 8. Đồng bộ với Order (P0-03 bước 4)

Order không được gán `listingStatus` trực tiếp. Ba thay đổi trạng thái thương mại đều gọi cùng `ProductListingLifecycleService`:

| Order transition | Listing transition | Audit sản phẩm |
|---|---|---|
| `PENDING → CONFIRMED` | `PUBLISHED → RESERVED` | `PRODUCT_RESERVED` |
| `CONFIRMED → COMPLETED` | `RESERVED → SOLD` | `PRODUCT_SOLD` |
| `CONFIRMED → CANCELLED` | `RESERVED → PUBLISHED` | `PRODUCT_RESERVATION_RELEASED` |

- Order `PENDING → CANCELLED` không thay đổi trạng thái tin.
- Product được khóa bi quan trước khi reserve; chỉ một trong nhiều order cạnh tranh có thể chuyển tin từ `PUBLISHED` sang `RESERVED`.
- Order và Product thay đổi trong cùng transaction. Nếu một transition không hợp lệ, cả hai cùng rollback.
- Khi một order được xác nhận, các order `PENDING` còn lại của cùng sản phẩm được tự động chuyển sang `CANCELLED`.
- Audit của cùng request chứa cả sự kiện Product và Order, dùng chung request/correlation ID.

## 9. Tích hợp Moderation (P0-03 bước 5)

Khi admin resolve báo cáo bằng `HIDE_PRODUCT`, Backend khóa Product rồi xử lý moderation và order trong cùng transaction:

| Trạng thái order | Xử lý khi reject product | Trạng thái listing |
|---|---|---|
| `PENDING` | Chuyển `CANCELLED` | Giữ nguyên listing |
| `CONFIRMED` | Chuyển `CANCELLED`, chạy `RELEASE_RESERVATION` | `RESERVED → PUBLISHED` |
| `COMPLETED` | Không thay đổi lịch sử giao dịch | Giữ `SOLD` |
| `CANCELLED` | Không thay đổi | Không thay đổi |

- Sau xử lý, `moderationStatus = REJECTED`, `moderationHidden = true` và lý do được lưu từ resolution note.
- Product `PUBLISHED + REJECTED` vẫn không công khai và không thể tạo hoặc xác nhận order.
- `RESERVE` kiểm tra lại `PUBLISHED + APPROVED` dưới product lock, nên order được tạo trước moderation cũng không thể được xác nhận sau khi tin bị reject.
- Thứ tự khóa thống nhất là Product trước Order cho mọi transition đụng cả hai aggregate, giảm nguy cơ deadlock với confirm/complete/cancel.
- Mỗi order bị moderation hủy có audit `ORDER_CANCELLED` với lý do `PRODUCT_MODERATION_REJECTED`; release reservation và reject product cũng có audit tương ứng, cùng request ID của thao tác admin.

## 10. Tích hợp Frontend (P0-03 bước 6)

- Frontend không còn lưu trạng thái hủy/đăng lại trong `localStorage`; feed lấy trực tiếp từ `GET /api/products` và Tủ đồ lấy từ `GET /api/products/mine`.
- Màn đăng tin gọi `POST /api/products/drafts` khi lưu nháp hoặc `POST /api/products` khi đăng ngay. Payload không chứa `sold`, `listingStatus` hay `moderationStatus`.
- Tủ đồ chỉ gửi command hợp lệ: draft được publish/archive, published được pause/archive, paused được republish/archive; reserved/sold/archived là chỉ đọc.
- Sau command thành công, client invalidate cache feed, danh sách owner và detail của sản phẩm để UI lấy lại trạng thái từ Backend.
- Trang admin không được tự bật/tắt `sold`; `RESERVED` và `SOLD` chỉ thay đổi qua Order lifecycle.
- Trong cửa sổ deploy chuyển tiếp, mapper vẫn suy ra trạng thái từ `sold`/`moderationHidden` nếu response cũ chưa có trường mới. Fallback này chỉ dùng để đọc, không được dùng để phát command.

## 11. Ma trận hiển thị end-to-end (P0-03 bước 7)

| Listing | Moderation | Feed/nearby/gợi ý | Detail công khai | Checkout | Profile owner |
|---|---|---|---|---|---|
| `DRAFT` | `APPROVED/REJECTED` | Ẩn | 404 | 404 | Hiển thị quản trị |
| `PUBLISHED` | `APPROVED` | Hiển thị | Hiển thị | Cho phép | Hiển thị công khai |
| `PUBLISHED` | `REJECTED` | Ẩn | 404 | 404 | Hiển thị lý do kiểm duyệt |
| `PAUSED` | `APPROVED/REJECTED` | Ẩn | 404 | 404 | Hiển thị quản trị |
| `RESERVED` | `APPROVED` | Ẩn | Hiển thị “Đang được giữ chỗ” | 404 | Hiển thị chỉ đọc |
| `RESERVED` | `REJECTED` | Ẩn | 404 | 404 | Hiển thị lý do kiểm duyệt |
| `SOLD` | `APPROVED` | Ẩn | Hiển thị “Đã bán” | 404 | Hiển thị lịch sử |
| `SOLD` | `REJECTED` | Ẩn | 404 | 404 | Giữ lịch sử và lý do kiểm duyệt |
| `ARCHIVED` | `APPROVED/REJECTED` | Ẩn | 404 | 404 | Hiển thị chỉ đọc |

- Frontend áp dụng lại policy sau khi map response để chống dữ liệu cache cũ hoặc response sai trạng thái làm lộ tin.
- Public detail cache chỉ được prime cho `PUBLISHED/RESERVED/SOLD + APPROVED`; cache của profile không thể vượt qua visibility guard trong route loader.
- Integration test Backend kiểm tra tin xuất hiện/biến mất khỏi feed theo từng transition và vẫn đọc được detail lịch sử cho `RESERVED/SOLD + APPROVED`.

## 12. Audit và release gate (P0-03 bước 8)

Mọi audit của vòng đời Product có `targetType=PRODUCT`, `targetId`, owner ở `subjectUserId`, source/actor đúng theo request và metadata tối thiểu gồm `listingStatus`, `moderationStatus`.

| Nhóm | Event | Metadata bổ sung |
|---|---|---|
| Owner lifecycle | `PRODUCT_DRAFT_CREATED`, `PRODUCT_PUBLISHED`, `PRODUCT_PAUSED`, `PRODUCT_REPUBLISHED`, `PRODUCT_ARCHIVED` | `previousStatus`, `newStatus`, `transition` đối với transition |
| Order lifecycle | `PRODUCT_RESERVED`, `PRODUCT_SOLD`, `PRODUCT_RESERVATION_RELEASED` | `previousStatus`, `newStatus`, `transition`, `orderId` |
| Migration | `PRODUCT_STATUS_MIGRATED` | `migrationVersion`, `productCount`, `listingCounts`, `moderationCounts` |

- Sự kiện Product và Order do cùng một HTTP request sinh ra phải dùng chung request/correlation ID; integration test bao phủ confirm/reserve, complete/sold và cancel/release.
- Audit migration có `source=SYSTEM`, không có actor, subject hay request ID, và chỉ phát một lần theo marker idempotent.
- Release gate local ngày 2026-11-28 đạt Backend 45/45 test, Frontend 93/93 test, typecheck và production build.
- Kết quả này xác nhận source và automated test. Migration/deploy lên Supabase chưa được chạy; rollout phải backup trước, kiểm tra marker và phân bố trạng thái sau khi Backend khởi động rồi mới cho phép mutation traffic và triển khai Frontend.
