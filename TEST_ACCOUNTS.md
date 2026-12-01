# Tài khoản test MVP

> Chỉ sử dụng cho môi trường local/demo. Không sử dụng các mật khẩu này ở production.

## Danh sách tài khoản

| Vai trò | Email | Mật khẩu | Mục đích test |
|---|---|---|---|
| Admin | `admin@pado.test` | `AdminLocalPassword123!` | Quản lý người dùng và sản phẩm |
| Người bán 1 | `seller.linh@pado.test` | `DemoPassword123!` | Chủ sở hữu 10 sản phẩm; có một đơn đã hoàn tất |
| Người bán 2 | `seller.minh@pado.test` | `DemoPassword123!` | Chủ sở hữu 10 sản phẩm; có một đơn chờ xác nhận |
| Người mua | `buyer@pado.test` | `DemoPassword123!` | Có lịch sử một đơn hoàn tất và một đơn đang chờ |

## API đăng nhập

```http
POST http://localhost:8080/api/auth/login
Content-Type: application/json
```

Ví dụ:

```json
{
  "email": "seller.linh@pado.test",
  "password": "DemoPassword123!"
}
```

JWT trả về trong trường `accessToken`. Gửi token trong các request yêu cầu đăng nhập:

```http
Authorization: Bearer <accessToken>
```

## Khởi tạo dữ liệu

Các tài khoản được tạo tự động khi `.env` có:

```properties
SEED_DATA_ENABLED=true
SEED_DATA_PASSWORD=DemoPassword123!
ADMIN_EMAIL=admin@pado.test
ADMIN_PASSWORD=AdminLocalPassword123!
```

Khởi động database và backend:

```powershell
docker compose up -d
.\mvnw.cmd spring-boot:run
```

Seed có tính idempotent: khởi động lại ứng dụng không tạo trùng tài khoản, sản phẩm hoặc đơn hàng.

Chi tiết endpoint và luồng trạng thái xem tại [ORDER_API.md](ORDER_API.md).

## Seed mua bán và dùng Boost

Batch `marketplace-2026-12-v1` dùng lại 80 tài khoản hội viên seed và số lượt Boost đã cấp. Batch tạo 25 đơn với cả giao hàng và hẹn gặp, gồm 18 đơn hoàn tất, 3 đơn đã xác nhận, 2 đơn chờ và 2 đơn đã hủy. Có 25 lượt dùng Boost, nằm trong lịch sử của chủ tin. 17 tin được Boost đang mở bán tại thời điểm tạo batch. Hạn Boost và hạn xử lý đơn áp dụng theo cấu hình backend.

Khi chạy với DB local và profile `demo` hoặc `local`, bật `MARKETPLACE_SEED_ENABLED=true`. Nếu DB local chưa có batch hội viên, bật thêm `MEMBERSHIP_SEED_ENABLED=true` và đặt `MEMBERSHIP_SEED_PASSWORD` cho tài khoản kiểm thử. Runner ghi nguyên batch trong một transaction và kiểm tra marker ở các lần khởi động sau.

Trên web local, dùng `mailinh.ng@gmail.com` để xem **Đơn bán** và **Lịch sử Boost**. Dùng `phamtoan95@gmail.com` để xem đơn tương ứng trong **Đơn mua**. Mật khẩu là giá trị `MEMBERSHIP_SEED_PASSWORD` đã đặt cho database local.

Với batch cũ trên database local, bật cả hai seed runner và dùng mật khẩu seed ban đầu khi khởi động lại backend. Email tài khoản và email lưu trên thanh toán được cập nhật ngay trên ID cũ. Mô tả tin và ghi chú đơn còn dùng nội dung gốc sẽ nhận nội dung mới. Số tiền, số lượt Boost và lịch sử giao dịch giữ nguyên.

Trên Supabase dùng chung, 18 đơn seed đã hoàn tất được ghi nhận vào tháng 11/2026, với GMV 5.130.000 ₫. [Script điều chỉnh ngày](src/main/resources/db/seed/move-marketplace-gmv-to-november.sql) mặc định chạy thử và rollback. Khi cần áp dụng cho bản sao dữ liệu của batch gốc, chạy bằng `psql -X -v ON_ERROR_STOP=1 -v apply=true -f src/main/resources/db/seed/move-marketplace-gmv-to-november.sql` trên bản sao đó.
