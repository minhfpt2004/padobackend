# Kế hoạch seed dữ liệu đăng ký gói và giao dịch

## 1. Mục tiêu

Tạo một bộ dữ liệu demo có thể chạy lặp lại, mô phỏng đúng luồng người dùng đăng ký và thanh toán gói của PADO, với chỉ tiêu:

| Gói | Đơn giá chuẩn dùng cho seed | Số giao dịch thành công | Doanh thu |
|---|---:|---:|---:|
| FREE | 0 VND | 0 | 0 VND |
| BOOST | 9.000 VND | 50 | 450.000 VND |
| PLUS | 39.000 VND | 20 | 780.000 VND |
| PRO | 99.000 VND | 10 | 990.000 VND |
| **Tổng** |  | **80** | **2.220.000 VND** |

Phạm vi mặc định là 80 người dùng giả lập khác nhau, mỗi người có đúng một giao dịch thành công thuộc tập số liệu báo cáo trên. Không tạo thêm giao dịch `PENDING`, `FAILED` hoặc `CANCELLED` trong batch này để số lượng và doanh thu không bị nhập nhằng.

## 2. Kết quả khảo sát luồng hiện tại

### 2.1. Luồng đăng ký tài khoản

1. `POST /api/auth/register` tạo `pending_registrations` và OTP.
2. `POST /api/auth/register/verify` tạo `users` với role `USER` và gói `FREE`.
3. Backend lưu `display_name` từ đăng ký chờ sang tài khoản khi OTP hợp lệ.
4. Frontend ưu tiên `displayName` cho tên hiển thị và `username` cho tên tài khoản; dữ liệu cũ thiếu `username` tiếp tục dùng phần trước dấu `@` của email.

### 2.2. Luồng mua gói

1. Frontend lấy danh sách gói từ `GET /api/membership/plans`.
2. Người dùng chọn gói và frontend gọi `POST /api/membership/payments` với `planCode` và `paymentMethod=QR`.
3. Backend tạo đồng thời:
   - một `membership_payments` ở trạng thái `PENDING`;
   - một `financial_transactions` ở trạng thái `PENDING` và stage `AWAITING_PAYMENT_CONFIRMATION`;
   - event `TRANSACTION_CREATED`;
   - audit tương ứng;
   - notification `CREATED`.
4. Khi admin xác nhận tiền:
   - `membership_payments`: `PENDING -> PAID`, có `paid_at`;
   - `financial_transactions`: `PENDING -> SUCCEEDED`, có `completed_at`;
   - thêm event `PAYMENT_CONFIRMED`;
   - credit Boost đúng một lần vào `boost_ledger_entries`;
   - cập nhật `users.boost_balance`;
   - với PLUS/PRO, cập nhật gói hiện tại, `membership_started_at` và `membership_expires_at`;
   - với BOOST (`PER_USE`), người dùng vẫn ở gói FREE, chỉ tăng số dư Boost;
   - tạo audit và notification thành công.
5. Dashboard doanh thu chỉ cộng các `financial_transactions` có `status=SUCCEEDED` theo `completed_at`.

### 2.3. Bảng giá trước khi triển khai Phase 0

Chỉ tiêu trong ảnh dùng BOOST 9.000, PLUS 39.000 và PRO 99.000. Trước Phase 0, `MembershipPlanInitializer` khởi tạo:

- BOOST 39.000, quota 5;
- PLUS 29.000, quota 5;
- PRO 79.000, quota 15.

Với bảng giá cũ, 50/20/10 giao dịch có tổng 3.320.000 VND. Batch seed dùng bảng giá đã chốt để đạt 2.220.000 VND. `membership_payments.amount` và `financial_transactions.amount` lưu số tiền tại thời điểm tạo giao dịch.

## 3. Mô hình dữ liệu đích cho batch seed

Giả định triển khai: bảng chỉ tiêu trong ảnh là nguồn chuẩn cho batch báo cáo này.

| Nhóm | Users sau thanh toán | Payment plan | Transaction type | Boost credit/người | Số dòng |
|---|---|---|---|---:|---:|
| BOOST | FREE | BOOST | BOOST_PURCHASE | 1 | 50 |
| PLUS | PLUS | PLUS | MEMBERSHIP_PAYMENT | 5 | 20 |
| PRO | PRO | PRO | MEMBERSHIP_PAYMENT | 15 | 10 |

Số dòng tối thiểu cần đồng bộ:

- `users`: 80;
- `membership_payments`: 80 dòng `PAID`;
- `financial_transactions`: 80 dòng `SUCCEEDED`;
- `transaction_events`: 160 dòng, mỗi transaction có `TRANSACTION_CREATED` và `PAYMENT_CONFIRMED`;
- `boost_ledger_entries`: 80 dòng credit;
- `transaction_notifications`: 160 milestone notifications, hoặc số lượng tương đương với chính sách notification được giữ lại;
- `audit_events`: các event đăng ký, tạo payment, tạo/succeed financial transaction, xác nhận payment, credit Boost và kích hoạt membership tương ứng.

Trạng thái cuối:

- 50 người mua BOOST vẫn có `membership_plan_code=FREE`, `boost_balance=1`, không có kỳ hạn membership;
- 20 người mua PLUS có `membership_plan_code=PLUS`, `boost_balance=5`;
- 10 người mua PRO có `membership_plan_code=PRO`, `boost_balance=15`;
- `membership_started_at = paid_at`;
- `membership_expires_at = paid_at + 30 ngày` cho PLUS/PRO;
- `financial_transactions.completed_at = membership_payments.paid_at`;
- mọi payment và transaction phải tham chiếu cùng người dùng, gói, số tiền và phương thức thanh toán.

## 4. Nguyên tắc dữ liệu giả lập

- Chỉ dùng danh tính hư cấu; không sao chép dữ liệu cá nhân thật.
- Dùng đúng 80 mã khách hàng, họ tên, tên tài khoản và email trong danh sách khách hàng đã được duyệt.
- Email trong danh sách dùng làm tên đăng nhập trên môi trường local; tên tài khoản được lưu riêng để hiển thị đúng dữ liệu nguồn.
- Mỗi người có tên, email và địa điểm nhất quán; phân bổ hợp lý giữa TP.HCM, Hà Nội, Đà Nẵng, Cần Thơ và Hải Phòng.
- Giao dịch phát sinh trong kỳ báo cáo cố định. Tài khoản được đăng ký trước khi tạo thanh toán từ 1 đến 21 ngày và `paid_at` sau `created_at` từ 2 đến 25 phút.
- Dùng seed ngẫu nhiên cố định để kết quả tái lập được giữa các máy.
- Mật khẩu demo lấy từ biến môi trường và chỉ lưu BCrypt hash.
- Mã payment và idempotency key có namespace riêng, ví dụ `PADOSEED202611...` và `SEED:MEMBERSHIP:2026-11:v1:...`.
- Không gọi OTP provider, VietQR hoặc dịch vụ ngoài trong quá trình seed.

## 5. Các phase thực hiện

### Phase 0 - Khóa hợp đồng dữ liệu và nguồn giá

Việc thực hiện:

1. Chốt ảnh là nguồn giá chuẩn của batch: BOOST 9K, PLUS 39K, PRO 99K.
2. Tách rõ `giá niêm yết`, `giá ưu đãi` và `amount thực thu`; không dùng chuỗi `firstMonthDiscount` để tính doanh thu.
3. Đồng bộ catalog backend theo lựa chọn đã chốt:
   - BOOST: price 9.000, quota 1, `PER_USE`;
   - PLUS: price 39.000, quota 5, `MONTHLY`;
   - PRO: price 99.000, quota 15, `MONTHLY`.
4. Sửa nội dung hiển thị frontend/backend để không còn mâu thuẫn giá lẻ và combo.

Đầu ra:

- một bảng giá canonical duy nhất;
- test xác nhận API `/membership/plans` trả đúng 9K/39K/99K;
- công thức tổng cho batch bằng đúng 2.220.000 VND.

Triển khai Phase 0 đã cập nhật bảng giá mặc định và giao diện thanh toán. Khi backend khởi động, migration `MEMBERSHIP_CATALOG_PRICING_V1` cập nhật catalog hiện có một lần. Giao dịch đã tạo giữ số tiền ban đầu. Payment BOOST đang chờ giữ quota hiện có tại thời điểm migration và payment mới lưu quota khi tạo. Giá dùng cho seed được đọc từ catalog backend.

### Phase 1 - Hoàn thiện profile tên người dùng

Việc thực hiện:

1. Thêm `display_name` vào `users` với migration an toàn.
2. Bổ sung field vào entity, registration DTO, admin DTO và `UserResponse`.
3. Sửa frontend ưu tiên `displayName`, chỉ fallback về email handle cho dữ liệu cũ.
4. Không bắt buộc lưu số điện thoại cho batch vì luồng auth hiện chưa có model và đây là dữ liệu nhạy cảm không cần thiết cho báo cáo gói.

Đầu ra:

- tên người dùng được lưu và hiển thị đúng, thay vì suy từ email;
- migration tương thích với user cũ;
- test đăng ký và `/api/auth/me` có `displayName`.

Phase 1 bổ sung hai cột nullable `users.display_name` và `pending_registrations.display_name`. Backend thêm các cột khi khởi động với cấu hình `ddl-auto=update` của dự án. Admin có thể nhập tên khi tạo tài khoản và cập nhật qua `PATCH /api/admin/users/{id}`. Bỏ qua `displayName` khi PATCH sẽ giữ tên hiện tại. Gửi chuỗi trống sẽ đưa tài khoản về cách hiển thị theo email. Danh sách 80 tên Việt được chốt trong fixture ở Phase 2.

### Phase 2 - Tạo fixture 80 người dùng xác định trước

Việc thực hiện:

1. Tạo fixture Java/CSV chứa 80 hồ sơ và metadata batch.
2. Phân nhóm cố định 50 BOOST, 20 PLUS, 10 PRO.
3. Sinh email, địa điểm, thời gian đăng ký, thời gian tạo payment và thời gian xác nhận từ một seed cố định.
4. Validate fixture trước khi ghi DB:
   - đủ 80 email duy nhất;
   - đủ 80 tên không rỗng;
   - đúng phân bổ 50/20/10;
   - tổng tiền đúng 2.220.000;
   - `registeredAt < paymentCreatedAt < paidAt`;
   - PLUS/PRO chưa hết hạn tại mốc demo mong muốn.

Đầu ra:

- fixture dễ review bằng mắt và có thể tái sử dụng trong integration test;
- unit test cho toàn bộ invariant của fixture.

`MembershipSeedFixture.scenarios()` cung cấp batch `membership-2026-11-v1` với đúng 80 mã khách hàng, họ tên, tên tài khoản và email trong danh sách đã duyệt, cùng địa điểm cấp thành phố và thời điểm tái lập được. Kỳ báo cáo bắt đầu từ 0 giờ ngày 01/11/2026 và kết thúc ngay trước 0 giờ ngày 01/12/2026 theo giờ Việt Nam. Các gói PLUS và PRO còn hiệu lực tại mốc kết thúc kỳ nếu tính hạn 30 ngày từ thời điểm thanh toán.

Mã khách hàng và tên tài khoản được lưu riêng trong `users.customer_code` và `users.username`. Hai cột này để trống đối với tài khoản thường chưa có dữ liệu tương ứng, nhưng phải duy nhất khi có giá trị. Cột số điện thoại không được nhập vì toàn bộ danh sách nguồn đang để trống.

Fixture kiểm tra số lượng, tổng tiền, tính duy nhất của mã khách hàng, tên tài khoản và email, cùng thứ tự và khoảng cách giữa các mốc thời gian trước khi trả dữ liệu cho runner. Họ tên có thể trùng nếu danh sách nguồn có nhiều khách hàng cùng tên. Giá và quota trong fixture là chỉ tiêu để đối chiếu với catalog khi tích hợp runner ở Phase 3.

### Phase 3 - Xây seed runner an toàn và idempotent

Việc thực hiện:

1. Tạo runner riêng, không nhồi thêm vào `MvpDataInitializer` đang seed sản phẩm/đơn hàng.
2. Bảo vệ bằng flag mặc định tắt, ví dụ `MEMBERSHIP_SEED_ENABLED=false`.
3. Chỉ cho chạy ở local/demo profile; production phải từ chối nếu flag bị bật nhầm.
4. Dùng batch/version key cố định để chạy lần hai không tạo trùng.
5. Hash một mật khẩu demo lấy từ `MEMBERSHIP_SEED_PASSWORD`, yêu cầu tối thiểu 12 ký tự.
6. Không xóa hoặc sửa user/giao dịch ngoài namespace của batch.
7. Khi gặp dữ liệu seed đã tồn tại nhưng khác invariant, fail-fast và báo rõ record sai thay vì ghi đè âm thầm.

Đầu ra:

- `MembershipTransactionSeedInitializer` hoặc service tương đương;
- cấu hình mẫu trong `.env.example`;
- log tóm tắt số user/payment/transaction/doanh thu đã tạo hoặc đã bỏ qua.

Runner tạo hoặc kiểm tra 80 tài khoản theo marker `SEED:membership-2026-11-v1:ACCOUNTS`. Tài khoản mới bắt đầu ở FREE. Phase 4 tiếp tục xử lý giao dịch trên chính các ID tài khoản đó.

Để chạy trên database demo cục bộ, dùng profile Spring `local` hoặc `demo`, đặt `MEMBERSHIP_SEED_ENABLED=true` và cung cấp `MEMBERSHIP_SEED_PASSWORD` qua biến môi trường. Mật khẩu cần ít nhất 12 ký tự và tối đa 72 byte UTF-8. Runner kiểm tra endpoint JDBC là PostgreSQL loopback hoặc H2 in-memory và từ chối profile `prod` hay `production`. Dùng một database demo riêng khi chạy. Tắt cờ sau khi seed hoặc dùng cùng mật khẩu khi chạy kiểm tra lại batch.

### Phase 4 - Ghi dữ liệu theo đúng lifecycle giao dịch

Ưu tiên trích một domain use-case dùng chung cho payment lifecycle thay vì chèn SQL rời rạc. Seed mode được phép truyền timestamps xác định trước nhưng phải dùng cùng rule với luồng thật.

Thứ tự mỗi scenario:

1. Tạo user ở FREE và audit đăng ký đã xác minh.
2. Tạo `membership_payments` với snapshot plan name, amount và `QR`.
3. Tạo `financial_transactions` PENDING, event CREATED, audit và notification.
4. Xác nhận payment tại `paidAt`:
   - payment -> PAID;
   - transaction -> SUCCEEDED;
   - event PAYMENT_CONFIRMED;
   - credit Boost bằng ledger idempotent;
   - cập nhật `users.boost_balance`;
   - kích hoạt PLUS/PRO hoặc giữ FREE cho BOOST;
   - audit và notification thành công.
5. Đánh dấu notification lịch sử là đã publish/đã đọc nếu batch được dùng để demo báo cáo thay vì demo unread inbox.

Các thay đổi kỹ thuật cần cân nhắc:

- các entity đang tự dùng `Instant.now()` trong `@PrePersist`; đổi sang cơ chế chỉ gán mặc định khi timestamp chưa được cung cấp, hoặc đưa thời gian qua một factory dùng `Clock`;
- tuyệt đối không tạo payment rồi chỉ sửa trực tiếp user plan, vì cách đó sẽ thiếu ledger, event, audit và Boost credit;
- amount trong payment và financial transaction phải là cùng một snapshot, không phụ thuộc giá plan bị sửa về sau.

Điều kiện hoàn thành: mọi record seed có thể đi qua API history/detail/summary mà không bị lỗi reconciliation.

Runner hoàn tất batch và lưu marker `SEED:membership-2026-11-v1:PAYMENTS` trong cùng transaction. Payment có mã `PADOSEED202611V1…`, phương thức QR và cờ `mockPayment=true`. Xác nhận mô phỏng được ghi với vai trò người trả tiền. History của payment seed bỏ các trường hướng dẫn chuyển khoản. Hai notification của từng giao dịch được lưu ở trạng thái đã đọc tại mốc xác nhận. Lần chạy lại kiểm tra cả tài khoản, payment, ledger, event, Boost credit và notification.

Mốc đối soát admin từ `2026-10-31T17:00:00Z` đến trước `2026-11-30T17:00:00Z` cho kỳ tháng 11 theo giờ Việt Nam. Trên database demo chỉ chứa batch này, báo cáo trả 50 giao dịch Boost với 450.000 VND và 30 giao dịch membership với 1.770.000 VND.

### Phase 5 - Kiểm thử tự động

Test cần có:

1. Test fixture: số lượng, uniqueness, timeline và tổng tiền.
2. Integration test chạy seed trên DB sạch.
3. Integration test idempotency chạy seed hai lần.
4. Test reconciliation:
   - payment PAID <-> transaction SUCCEEDED;
   - đúng `reference_type/reference_id`;
   - đúng event sequence;
   - đúng Boost ledger và balance;
   - đúng current membership và expiry.
5. Test API:
   - admin list thấy đủ 80 transaction của batch;
   - summary trả membership revenue 1.770.000 và boost revenue 450.000;
   - platform revenue trả 2.220.000;
   - completed membership count 30;
   - completed boost count 50.
6. Test frontend/admin render đúng tên, gói, số tiền và thời gian.

Điều kiện hoàn thành: toàn bộ test mới và test membership/transaction/boost hiện có đều pass.

Phase 5 đối soát từng payment, ledger, timeline, Boost credit và kỳ hạn membership của 80 hồ sơ trên H2. API admin trả đúng 80 ID trên bốn trang. Trang admin được kiểm thử với tên tiếng Việt, gói PLUS, số dư Boost, số tiền và thời gian hiển thị theo giờ Việt Nam.

Kết quả toàn bộ suite gồm 133 test backend qua `mvn test` và 151 test frontend qua `npm.cmd test -- --maxWorkers=2`. Lệnh `npm.cmd run typecheck` cũng thành công. Đối soát trên PostgreSQL thuộc Phase 6.

### Phase 6 - Đối soát dữ liệu sau seed

Chạy [script SQL đối soát](src/main/resources/db/seed/reconcile-membership-2026-11.sql) trên PostgreSQL. Script chỉ đọc và trả các cột `check_name`, `expected`, `actual` và `ok`. Tất cả dòng phải có `ok=true`. Phạm vi kiểm tra được nhận diện qua hậu tố email, mã payment và tiền tố idempotency key của batch.

Trên PostgreSQL loopback có database riêng `pado_membership_seed_phase6` thuộc role `pado`, có thể chạy gate và đọc kết quả độc lập bằng `psql`:

```powershell
mvn test "-Dtest=MembershipSeedPostgresGate" "-Dpado.membership.seed.postgres.port=55436"
psql -X -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 55436 -U pado -d pado_membership_seed_phase6 -f src/main/resources/db/seed/reconcile-membership-2026-11.sql
```

Gate khởi động backend với profile demo và cấu hình database tường minh. Sau lần seed đầu, gate chạy lại batch để xác nhận không thêm dòng. Gate kiểm tra script phát hiện lệch số tiền trên dữ liệu thử và hoàn tác thay đổi đó trong transaction.

Kết quả mong đợi:

- BOOST_PURCHASE: 50 giao dịch, 450.000 VND;
- MEMBERSHIP_PAYMENT: 30 giao dịch, 1.770.000 VND;
- tổng: 80 giao dịch, 2.220.000 VND;
- mọi chỉ số mismatch có giá trị 0;
- mỗi transaction có đúng 2 lifecycle events;
- mỗi payment có đúng 1 Boost credit;
- không có email, payment code, transaction code, idempotency key hoặc ledger source bị trùng.

Kết quả chạy trên PostgreSQL 18.3 cục bộ với database thử nghiệm mới. Script trả `ok=true` cho cả 23 mục. Chạy lại batch xác minh đủ 80 giao dịch và tạo thêm 0 dòng. Phép thử tăng số tiền ledger thêm 1 VND cho một giao dịch làm `mismatch.payment_or_ledger` tăng lên 1. Sau rollback, toàn bộ kết quả trở về trạng thái khớp.

### Kết quả nhập Supabase ngày 01/12/2026

Đã áp dụng migration ledger P0-07, các cột hồ sơ và quota snapshot, cùng bảng giá BOOST 9.000đ, PLUS 39.000đ và PRO 99.000đ lên Supabase đang dùng chung. Batch `membership-2026-11-v1` đã commit đủ 80 tài khoản và 80 giao dịch mô phỏng. Đối soát độc lập trên Supabase trả `ok=true` cho cả 23 mục. Hai khoản PLUS đang chờ vẫn giữ mức 29.000đ và quota 5 Boost. Trạng thái và số tiền của các thanh toán cũ cùng các đơn hàng được kiểm tra trước và sau migration.

Khi dùng backend phiên bản hiện tại với Supabase này, chọn tháng `2026-11` tại mục Doanh thu và GMV để xem doanh thu nền tảng mô phỏng 2.220.000đ. Batch đã tồn tại trong database chung. Quy trình khởi động thông thường tiếp tục dùng cờ seed mặc định tắt. Gate nhập Supabase chỉ chạy khi được gọi riêng trong Maven, ngoài vòng đời khởi động của ứng dụng.

### Phase 7 - Tài liệu vận hành và bàn giao

Việc thực hiện:

1. Viết lệnh bật/tắt seed cho local/demo.
2. Ghi rõ tài khoản demo, mật khẩu lấy từ env và batch version.
3. Ghi rõ khoảng thời gian cần chọn trên admin dashboard để thấy đủ doanh thu.
4. Mô tả cách nâng version fixture nếu muốn tạo một kỳ báo cáo khác.
5. Không cung cấp script xóa rộng; nếu cần cleanup, chỉ xóa theo batch key đã xác minh và theo đúng thứ tự khóa ngoại.

Điều kiện hoàn thành: một thành viên khác có thể dựng DB sạch, chạy ứng dụng, đăng nhập tài khoản seed và đối soát đúng báo cáo mà không cần chỉnh tay trong DB.

## 6. Thứ tự triển khai đề xuất

1. Phase 0 chốt bảng giá và Phase 1 bổ sung nơi lưu tên.
2. Phase 2 để khóa bộ dữ liệu review được.
3. Phase 3 và Phase 4 để triển khai seed an toàn theo lifecycle.
4. Phase 5 chạy song song với từng thay đổi nhưng chỉ đóng phase sau khi regression pass.
5. Phase 6 đối soát trên PostgreSQL giống môi trường thật.
6. Phase 7 bàn giao cách chạy và phạm vi dữ liệu.

## 7. Tiêu chí Done tổng thể

- Có đúng 80 người dùng hư cấu với tên tự nhiên và email an toàn.
- Có đúng 50 BOOST, 20 PLUS và 10 PRO đã thanh toán thành công.
- Doanh thu tổng đúng 2.220.000 VND.
- Dashboard tách đúng 450.000 Boost revenue và 1.770.000 membership revenue.
- User, payment, transaction, events, Boost ledger, notifications và audit thống nhất.
- PLUS/PRO có kỳ hạn hợp lệ; BOOST không làm đổi membership khỏi FREE.
- Seed chạy lặp lại không tạo trùng và mặc định bị tắt ngoài local/demo.
- Không ảnh hưởng hoặc xóa dữ liệu người dùng hiện có.
- Integration test membership, transaction ledger, Boost và admin summary đều pass.
