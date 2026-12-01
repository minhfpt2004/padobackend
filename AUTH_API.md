# Authentication and registration OTP

## Registration flow

1. `POST /api/auth/register` with `{ "email": "...", "password": "...", "displayName": "Nguyễn Mai Linh" }`.
   The backend stores a pending registration and sends a six-digit OTP. It does not create a user yet.
2. `POST /api/auth/register/verify` with `{ "email": "...", "otp": "123456" }`.
   A valid OTP creates the account and returns the normal JWT `AuthResponse`.
3. `POST /api/auth/register/resend` with `{ "email": "..." }` sends a new code after the cooldown.

OTPs expire after five minutes, have a 60-second resend cooldown, and allow five invalid attempts by default.

`displayName` is optional and supports up to 100 characters. The backend stores it with the pending registration, then saves it to the new user after OTP verification. Verification, login, and `GET /api/auth/me` return the stored name. The frontend uses the email handle for accounts with an empty or missing name.

## Email delivery

For local testing with the log provider, the frontend can display the generated OTP when explicitly enabled:

```properties
EMAIL_PROVIDER=log
AUTH_OTP_EXPOSE_CODE=true
```

The password and OTP are still hashed in the database. The account is created only after the returned OTP is verified. Do not use this mode for production.

### Gửi OTP bằng Gmail qua Google Apps Script

1. Đăng nhập [Google Apps Script](https://script.google.com/) bằng Gmail bạn muốn dùng để gửi OTP. Chọn **New project**, dán nội dung [RegistrationOtp.gs](scripts/google-apps-script/RegistrationOtp.gs) vào `Code.gs` và lưu.
2. Chạy lệnh dưới đây trong PowerShell để tạo khóa. Trong Apps Script, vào **Project Settings → Script Properties → Add script property**. Đặt tên `APPS_SCRIPT_OTP_SECRET` và dán giá trị vừa tạo.

   ```powershell
   node -e "console.log(require('node:crypto').randomBytes(32).toString('hex'))"
   ```

3. Chọn **Deploy → New deployment → Web app**. Đặt **Execute as** là **Me** và **Who has access** là **Anyone** (truy cập kể cả khi chưa đăng nhập Google) để backend có thể gọi endpoint. Cấp quyền gửi thư cho script và sao chép toàn bộ URL kết thúc bằng `/exec`. Nếu Google cấp URL có đoạn `/a/macros/<tên-miền>/` cho tài khoản Workspace, hãy giữ nguyên đoạn này. Script kiểm tra chữ ký từ backend trước khi gửi thư. [Hướng dẫn triển khai Web App của Google](https://developers.google.com/apps-script/guides/web)
4. Vào **Environment** của backend PADO trên Render và thêm các biến sau. Lưu cấu hình và triển khai bản build từ commit backend có tích hợp Apps Script.

   ```properties
   EMAIL_PROVIDER=apps-script
   APPS_SCRIPT_OTP_URL=https://script.google.com/macros/s/DEPLOYMENT_ID/exec
   APPS_SCRIPT_OTP_SECRET=<cùng giá trị trong Script Properties>
   AUTH_OTP_EXPOSE_CODE=false
   ```

5. Đăng ký trên web PADO bằng một địa chỉ chưa đăng ký mà bạn có thể mở hộp thư. Tìm email **[PADO] Mã xác minh đăng ký**, lấy mã sáu số và gửi xác minh. Để thử gửi lại, chờ hết 60 giây rồi bấm **Gửi lại mã**.

Khóa chỉ được lưu trong Render và Script Properties. Google công bố hạn mức Gmail cá nhân là 100 người nhận email mỗi ngày qua Apps Script. Mỗi lần gửi hoặc gửi lại mã tính thêm một lượt gửi đến người nhận. [Hạn mức Google Apps Script](https://developers.google.com/apps-script/guides/services/quotas)

Nếu web báo không gửi được mã, xem **Logs** trên Render và **Executions** trong Apps Script. Kiểm tra URL `/exec`, quyền truy cập **Anyone**, quyền gửi thư của Gmail và giá trị khóa ở cả hai nơi.

### Resend

Verify a domain you control in Resend. Set a sender under that verified domain and use these values in the backend environment. On Render, add the key and sender in **Environment** and select **Save and deploy** once both are set.

```properties
EMAIL_PROVIDER=resend
RESEND_API_KEY=re_...
EMAIL_FROM=PADO <verify@your-verified-domain.com>
AUTH_OTP_EXPOSE_CODE=false
```

Keep the Resend API key in the backend environment. Real email sends always use generated OTPs and the JSON response omits the OTP even if demo settings are enabled. When Resend rejects a send, the API returns `503` and rolls back the pending change, so a resend failure preserves the previously issued code.

Resend's shared `onboarding@resend.dev` sender is for testing with the Resend account's own address. Production requires an address on a verified sending domain. [Resend sender requirements](https://resend.com/docs/knowledge-base/403-error-resend-dev-domain)
