# Membership and VietQR payment API

Base URL: `http://localhost:8080/api`.

The backend persists plans, membership state, Boost balance, and payment history. Creating a QR payment returns a VietQR image URL containing the receiving account, exact amount, and a unique transfer reference.

Production configuration:

```properties
PAYMENT_MOCK_ENABLED=false
PAYMENT_WEBHOOK_SECRET=<random secret with at least 32 bytes>
VIETQR_BANK_ID=970436
VIETQR_BANK_NAME=Vietcombank
VIETQR_ACCOUNT_NUMBER=your_account_number
VIETQR_ACCOUNT_NAME=YOUR ACCOUNT NAME
VIETQR_TEMPLATE=compact2
```

Keep all receiving-account configuration on the backend. Mock confirmation remains available only when `PAYMENT_MOCK_ENABLED=true`, such as in automated tests. Configure the same `PAYMENT_WEBHOOK_SECRET` in the bank-statement bridge/payment provider and never expose it to the browser.

## Public plans

`GET /membership/plans`

Returns active plans only. No authentication is required.

The built-in catalog starts with FREE at 0 VND, BOOST at 9,000 VND per credit, PLUS at 39,000 VND per month, and PRO at 99,000 VND per month.

## Current membership

`GET /membership/me`

Returns the signed-in user's current plan, Boost balance, activation time, and expiry.

## Create a pending payment

`POST /membership/payments`

Send an optional `Idempotency-Key` header to safely retry creation. The same payer, key, plan and method return the existing attempt. Reusing the key with a different plan or method returns `409`.

```json
{
  "planCode": "PLUS",
  "paymentMethod": "QR"
}
```

Only `QR` is available when mock mode is disabled. `FREE` cannot be purchased. The response includes `qrImageUrl`, `transferContent`, and the receiving-bank display fields. `PLUS` and `PRO` activate a membership after confirmation; `BOOST` only adds Boost credits.

Each new payment captures the catalog price and Boost quota at checkout. Existing pending Boost purchases retain the catalog quota captured during the pricing upgrade.

## Mock confirmation (tests/local only)

`POST /membership/payments/{id}/mock-confirm`

Confirmation is idempotent. Calling it twice does not grant benefits twice.

## Admin reconciliation

`POST /admin/membership/payments/{id}/confirm`

After verifying the bank statement's amount and transfer content, an administrator confirms the payment. Confirmation is idempotent and activates the associated membership or Boost balance exactly once.

## Automatic bank-transfer callback

`POST /payment-webhooks/bank-transfer`

The bank-statement bridge/payment provider calls this endpoint after verifying an incoming transfer. Send the configured secret in `X-Payment-Webhook-Secret` and this JSON body:

```json
{
  "transferContent": "PADO0123456789ABCDEF",
  "amount": 39000,
  "providerTransactionId": "bank-transaction-unique-id"
}
```

The callback is rejected unless the secret, exact transfer content, and exact amount match a pending payment. Retrying with the same provider transaction ID is safe: the payment and benefits are applied exactly once. Reusing the payment with a different provider transaction ID returns `409`.

For the current Render deployment, configure the provider callback URL as `https://padobackend.onrender.com/api/payment-webhooks/bank-transfer`. A VietQR image only encodes transfer instructions; automatic confirmation still requires a bank-statement bridge or payment provider to send this callback.

The default confirmation window is 30 minutes. An action at or after the deadline returns `409` and records the attempt as `FAILED`. An expired attempt grants no benefits. Create a new attempt with a new idempotency key if another payment is needed.

Payment reads and the timeout scheduler also mark overdue attempts as `FAILED`. Failed attempts omit the QR image and transfer instructions.

## Payment history and cancellation

- `GET /membership/payments`
- `GET /membership/payments/{id}`
- `DELETE /membership/payments/{id}` — cancels a `PENDING` payment only.

## Admin

- `GET /admin/membership/plans`
- `POST /admin/membership/plans`
- `PUT /admin/membership/plans/{code}`
- `DELETE /admin/membership/plans/{code}` — hides the plan instead of deleting payment history.
- `GET /admin/membership/payments`
- `POST /admin/membership/payments/{id}/confirm`
