# API sổ giao dịch P0-07

Tất cả route cần `Authorization: Bearer <token>`. Buyer, seller và admin đọc cùng bản ghi ledger qua các API phù hợp với quyền của mình.

## Buyer và seller

| Method | Đường dẫn | Phạm vi |
|---|---|---|
| GET | `/api/transactions/purchases` | Order của buyer và các lần thanh toán membership hoặc Boost của payer hiện tại |
| GET | `/api/transactions/sales` | Order có seller là tài khoản hiện tại |
| GET | `/api/transactions/{id}` | Giao dịch mà tài khoản hiện tại tham gia |
| GET | `/api/transactions/{id}/events` | Timeline đã lược bỏ thông tin nội bộ của giao dịch |

`id` là ID của **financial transaction**. Với order, đọc `transaction.id` từ response order để mở chi tiết. Giá trị `transaction` có thể là `null` nếu dữ liệu order chưa có bản ghi ledger. `referenceType` và `referenceId` trỏ đến order hoặc lần thanh toán tương ứng.

Detail và timeline trả `404` cho cả hai trường hợp không tìm thấy giao dịch và giao dịch nằm ngoài quyền của người gọi. Danh sách và timeline của buyer/seller không trả lý do nhập tay, định danh nội bộ của actor, thông tin ngân hàng hay dữ liệu giao hàng. Các thao tác theo vai trò tiếp tục dùng [Order API](ORDER_API.md) và [Membership API](MEMBERSHIP_API.md).

## Admin

| Method | Đường dẫn | Kết quả |
|---|---|---|
| GET | `/api/admin/transactions` | Danh sách toàn bộ ledger, có lọc và tìm kiếm |
| GET | `/api/admin/transactions/{id}` | Snapshot ledger và dữ liệu đối soát gồm ID các bên, mã chuyển khoản nếu có và lý do kết thúc |
| GET | `/api/admin/transactions/{id}/events` | Timeline cùng actor ID, lý do và dấu hiệu dữ liệu legacy |
| GET | `/api/admin/transactions/summary` | GMV và doanh thu theo từng đơn vị tiền tệ |

Role khác admin nhận `403` ở namespace này. Admin dùng các route admin để đọc giao dịch ngoài phạm vi cá nhân. Danh sách admin trả ID các bên để tra cứu. Detail lấy thêm mã chuyển khoản từ payment nguồn của giao dịch.

### Thao tác admin

Gửi `POST /api/admin/transactions/{id}/{action}` với `Content-Type: application/json` và body có `reason` từ 1 đến 2000 ký tự. Có thể gửi `X-Request-ID` để đối chiếu audit.

| Action | Order | Membership/Boost |
|---|---|---|
| `confirm` | Chấp nhận order và giữ chỗ | Xác nhận đã nhận tiền và cấp benefit |
| `complete` | Hoàn tất order đang xử lý | Không áp dụng |
| `cancel` | Hủy order đang hoạt động | Hủy lần thanh toán đang chờ |
| `reject` | Không áp dụng | Từ chối payment đang chờ. `reasonCode` mặc định `ADMIN_REJECTED`, hoặc gửi `PAYMENT_MISMATCH` |

Ví dụ body từ chối payment:

```json
{"reason":"Số tiền sao kê khác số tiền cần thanh toán","reasonCode":"PAYMENT_MISMATCH"}
```

Thao tác hợp lệ trả `200` cùng snapshot đã cập nhật. Gửi lại action với cùng lý do và mã phù hợp không tạo thêm quyền lợi, event hay audit. Action trái trạng thái hoặc quá hạn trả `409`. Backend ghi kết quả timeout khi xử lý thao tác trên giao dịch quá hạn. Refund chưa có route.

## Hết hạn

Backend tính giao dịch đến hạn khi `expiresAt <= now` theo UTC. Giao dịch hết hạn chuyển sang `FAILED/TIMEOUT`. Order liên kết chuyển sang `CANCELLED` và giải phóng giữ chỗ nếu đang xử lý. Payment chuyển sang `FAILED` và giữ nguyên quyền lợi của người dùng.

Detail và timeline xử lý hết hạn sau khi xác thực quyền. Danh sách chỉ cập nhật các giao dịch quá hạn trên trang được đọc. Bộ lọc `PENDING` và `PROCESSING` loại giao dịch đã đến hạn. Bộ lọc `FAILED` tính chúng vào số lượng và trả trạng thái đã cập nhật cho các dòng trên trang. Scheduler xử lý phần còn lại mỗi phút theo batch. Tắt `TRANSACTION_TIMEOUT_ENABLED` chỉ dừng scheduler, còn hạn vẫn được áp dụng khi đọc hoặc thao tác.

## Phân trang, lọc và tìm kiếm

- Danh sách và timeline trả `content`, `page`, `size`, `totalElements`, `totalPages`, `first` và `last`. Mặc định `page=0`, `size=20` và tối đa `size=100`.
- Danh sách hỗ trợ `status`, `type`, `from`, `to` và `sort`. Giá trị `sort` gồm `NEWEST` (mặc định), `OLDEST`, `AMOUNT_ASC`, `AMOUNT_DESC`. ID được dùng để giữ thứ tự ổn định khi trùng khóa sắp xếp.
- `from` và `to` là thời điểm ISO-8601 có múi giờ. Khoảng lọc `[from, to)` áp dụng trên `createdAt` khi đọc danh sách. Timeline sắp xếp theo thời điểm và ID tăng dần.
- `query` dành cho danh sách admin. Tìm một phần mã ledger, mã đơn `PD-...`, mã chuyển khoản nguyên vẹn hoặc ID giao dịch/tham chiếu. Chữ hoa và chữ thường được xử lý như nhau.
- Summary dùng cùng cú pháp ngày nhưng lọc trên `completedAt`. Mỗi phần tử `currencies` báo GMV từ order `SUCCEEDED`, doanh thu nền tảng từ membership và Boost `SUCCEEDED`, cùng số lượng tương ứng. Các đơn vị tiền tệ được báo riêng. Nếu khoảng lọc không có giao dịch hoàn tất, `currencies` là mảng rỗng. Báo cáo phản ánh ledger của môi trường đang chạy, kể cả dữ liệu demo trong môi trường test.
- `currencies[].revenueTrend` chứa các điểm doanh thu nền tảng `{ date, amount }` theo giờ Việt Nam, sắp theo ngày tăng dần. `trendGranularity` là `DAY` khi gửi đủ hai mốc cách nhau tối đa 32 ngày, và là `MONTH` cho các khoảng còn lại. `date` có định dạng `YYYY-MM-DD`. Điểm theo tháng dùng ngày đầu tháng. Mảng chỉ gồm các kỳ có giao dịch doanh thu thành công.

## Thông báo trong ứng dụng

| Method | Đường dẫn | Kết quả |
|---|---|---|
| GET | `/api/transaction-notifications?page=0&size=10` | Hộp thư của tài khoản đang đăng nhập, gồm `notifications` theo định dạng phân trang ledger và `unreadCount` của cả hộp thư |
| PUT | `/api/transaction-notifications/{id}/read` | Đánh dấu mục đã đọc. Trả `204` cả khi gọi lại. Mục chưa được giao, không tồn tại hoặc thuộc người khác trả `404` |

Mỗi mục trả `id`, `transactionCode`, `transactionType`, `recipientRole`, `kind`, `createdAt`, `deadlineAt` và `readAt`. Danh sách sắp mới nhất trước theo `createdAt`, rồi `id`. `size` tối đa 50. Người nhận được xác định bằng phiên đăng nhập, kể cả khi người gọi là admin. Payload chỉ chứa dữ liệu dùng để hiển thị thông báo và điều hướng.

`sourceType` nhận giá trị `TRANSACTION` cho các mục từ sổ giao dịch. Lượt áp dụng Boost tạo một mục `sourceType=BOOST_LEDGER`, `kind=BOOST_APPLIED` cho chủ tin. Mục này trả `boost.productId`, `boost.productTitle` và `boost.boostedUntil` từ bản ghi trừ lượt Boost. Các trường liên quan đến giao dịch thanh toán nhận `null`. Gửi lại cùng khóa idempotency dùng lại lượt Boost và thông báo đã tạo.

Khi tác vụ hết hạn dọn mốc Boost hiện hành, chủ tin nhận một thông báo `BOOST_EXPIRED` gắn với lượt Boost đã đặt mốc đó. Hạn cũ đã được gia hạn sẽ không phát sinh mục hết hạn. Với thanh toán hội viên hoặc mua lượt Boost đã xác nhận, `payment` gồm `planCode`, `planName` từ lần mua và `boostCredits` theo bản ghi cộng Boost. `boostCredits` là `null` khi chưa có bản ghi cộng để đối chiếu.

`referenceId` trỏ đến đơn hàng hoặc bản ghi thanh toán tương ứng với loại giao dịch. Với thông báo áp dụng hoặc hết hạn Boost, mở `GET /api/boosts/me/{entryId}` bằng `boost.ledgerEntryId`. Endpoint xác thực chủ sở hữu và trả `404` khi người dùng yêu cầu lượt Boost của tài khoản khác.

### Thông báo hoạt động

Thông báo `sourceType=ACTIVITY` trả `activity.targetId` và `activity.label`. Các trường dành cho giao dịch và Boost nhận `null`. Nội dung tin nhắn, đánh giá và ghi chú kiểm duyệt được đọc qua trang chi tiết có kiểm tra quyền.

| Kind | Người nhận | `activity.targetId` |
|---|---|---|
| `REPORT_RESOLVED`, `REPORT_DISMISSED` | Người gửi báo cáo | ID báo cáo |
| `PRODUCT_APPROVED`, `PRODUCT_REJECTED` | Chủ tin khi trạng thái kiểm duyệt thay đổi | ID tin đăng |
| `REVIEW_RECEIVED`, `REVIEW_REPLIED` | Người bán khi có đánh giá mới, người mua khi người bán phản hồi lần đầu | ID đơn hàng |
| `MEMBERSHIP_EXPIRING` | Hội viên sắp đến hạn | ID hội viên |
| `CHAT_MESSAGE` | Người còn lại trong hội thoại | ID hội thoại |

Mục mới xuất hiện sau khi nghiệp vụ ghi dữ liệu thành công. Đọc tin nhắn qua endpoint `PATCH /api/chats/conversations/{id}/read` đồng thời đánh dấu các mục tương ứng trong hộp thư. Nhắc hết hạn gửi một lần cho mỗi mốc hết hạn, trong cửa sổ mặc định 3 ngày. Có thể điều chỉnh qua `TRANSACTION_NOTIFICATIONS_MEMBERSHIP_REMINDER_DAYS`. Scheduler kiểm tra mỗi 300.000 ms theo `TRANSACTION_NOTIFICATIONS_MEMBERSHIP_REMINDER_DELAY_MS`.

Backend áp dụng migration PostgreSQL `P1_01_NOTIFICATION_ACTIVITY_V1` khi khởi động với migration giao dịch bật. Các hoạt động tạo thông báo từ thời điểm bản cập nhật hoạt động.

### Bổ sung thông báo lịch sử

Chạy `psql -X -v ON_ERROR_STOP=1 -f src/main/resources/db/p0-07/reconcile-notification-history.sql` để xem trước số mục đủ căn cứ. Thêm `-v apply=true` khi áp dụng migration và ghi dữ liệu vào PostgreSQL đã chọn. Script kiểm tra các bản ghi nguồn và bổ sung các mục lịch sử ở trạng thái đã đọc. Có thể chạy lại để kiểm tra còn mục nào thiếu.

- Đơn hàng gửi cho buyer và seller khi tạo, được chấp nhận, hoàn tất, hủy hoặc hết hạn. Thanh toán hội viên và mua Boost gửi cho payer khi tạo, xác nhận thành công, hủy, bị từ chối hoặc hết hạn. Xác nhận payment tạo một mục `SUCCEEDED`.
- Nhắc hạn cho seller trước khi hết hạn chọn đơn, buyer trước khi hết hạn xác nhận nhận hàng và payer trước khi hết hạn xác nhận thanh toán. Mặc định cửa sổ nhắc là 60 phút với order và 5 phút với payment. Backend kiểm tra lại deadline và stage ngay trước khi giao.
- Ý định giao thông báo vòng đời commit cùng event. Worker công bố vào hộp thư sau commit, mặc định mỗi 15 giây. Các lần thử lại dùng cùng bản ghi và không gọi lệnh nghiệp vụ. Bản ghi backfill được xét nhắc nếu đang hoạt động, không phát lại thông báo vòng đời từ lịch sử.
