---
id: card-api
title: Card API
sidebar_position: 5
description: Issue cards, manage limits and controls, view authorization history, and access spending analytics.
---

# Card API

The Card API is a full BaaS-grade card issuance and management API.

**Base path:** `https://sandbox.nubbank.com/card-api/v1/`

**Auth:** `Authorization: ApiKey cba_YOUR_KEY` for M2M operations.

---

## Card Types

| Type | Links to | Auth check |
|------|----------|------------|
| **Debit** | Bank account (savings/checking) | Real-time balance |
| **Prepaid** | Prepaid wallet | Wallet balance |
| **Credit** | Revolving loan line | `creditLimit - outstanding` |

---

## Issue a Card

```bash
curl -X POST https://sandbox.nubbank.com/card-api/v1/cards \
  -H "Authorization: ApiKey cba_YOUR_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "productId": "11111111-0001-0001-0001-000000000002",
    "customerId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
    "linkedEntityId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
    "virtual": true,
    "currencyCode": "NGN"
  }'
```

`currencyCode` is required: the card's currency, ISO 4217 (`NGN` or `566`). A request without it is refused with `400 CURRENCY_REQUIRED`, and one that isn't a currency with `400 INVALID_CURRENCY` — the platform never assumes a currency. `linkedEntityId` is the bank account a debit card spends from; `virtual: false` orders a physical card.

**Response:**

```json
{
  "data": {
    "id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
    "panPrefix": "42000012",
    "panSuffix": "4821",
    "expiryDate": "3012",
    "cardType": "DEBIT",
    "virtualFlag": true,
    "status": "ACTIVE",
    "customerId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
    "linkedEntityId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
    "createdAt": "2026-12-21T10:00:00+01:00"
  }
}
```

---

## Card Lifecycle

**Virtual card:**
```
ISSUED → ACTIVE → BLOCKED ↔ ACTIVE → EXPIRED
                  ↓
               CANCELLED
```

**Physical card:**
```
ORDERED → PRODUCED → DISPATCHED → ACTIVATION_PENDING → ACTIVE → BLOCKED ↔ ACTIVE → EXPIRED
```

### Commands

```bash
# Block
curl -X POST "https://sandbox.nubbank.com/card-api/v1/cards/{id}?command=block" \
  -H "Authorization: ApiKey cba_YOUR_KEY"

# Unblock
curl -X POST "https://sandbox.nubbank.com/card-api/v1/cards/{id}?command=unblock" \
  -H "Authorization: ApiKey cba_YOUR_KEY"

# Cancel
curl -X POST "https://sandbox.nubbank.com/card-api/v1/cards/{id}?command=cancel" \
  -H "Authorization: ApiKey cba_YOUR_KEY"
```

---

## Card Controls

Update card controls (freeze, contactless, CNP, international):

```bash
curl -X PUT https://sandbox.nubbank.com/card-api/v1/cards/{id}/controls \
  -H "Authorization: ApiKey cba_YOUR_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "freeze": false,
    "contactlessEnabled": true,
    "cnpEnabled": false,
    "internationalEnabled": false
  }'
```

The switches are stored on the card (all on by default) and checked at authorization, before any funds are reserved. A switched-off channel is declined with response code **57**:

| Switch off | Declined when |
|---|---|
| `contactlessEnabled` | the POS entry mode (DE22) is a tap: `07x` or `91x` |
| `cnpEnabled` | the card isn't present: e-commerce, manual entry, or no entry mode at all |
| `internationalEnabled` | the acquirer's country (DE19) isn't the card's home country, or the acquirer sent none |

A field you leave out is unchanged. Turning `internationalEnabled` off for a card whose BIN range has no country returns `400 CARD_COUNTRY_UNKNOWN`. Each change fires `CARD.CONTROLS_CHANGED`.

---

## Spending Limits

```bash
curl -X PUT https://sandbox.nubbank.com/card-api/v1/cards/{id}/limits \
  -H "Authorization: ApiKey cba_YOUR_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "dailyPurchaseLimit": 50000,
    "dailyWithdrawalLimit": 20000,
    "perTransactionLimit": 10000,
    "monthlyLimit": 200000
  }'
```

:::info
All amounts are in minor units (e.g. `50000` = £500.00 for GBP cards).
:::

---

## Authorization History

```bash
curl "https://sandbox.nubbank.com/card-api/v1/cards/{id}/authorizations?page=0&size=20" \
  -H "Authorization: ApiKey cba_YOUR_KEY"
```

**Response fields:**

| Field | Description |
|-------|-------------|
| `stan` | Systems Trace Audit Number (ISO 8583 DE11) |
| `rrn` | Retrieval Reference Number (DE37) |
| `amount` | Transaction amount in minor units |
| `responseCode` | `00`=approved, `51`=insufficient funds, `05`=declined |
| `entryMode` | `CHIP`, `CONTACTLESS`, `SWIPE`, `CNP` |
| `fraudScore` | 0–100 risk score |
| `decision` | `APPROVE`, `STEP_UP`, or `DECLINE` |

---

## Spending Analytics

```bash
# Spend by MCC category
GET /card-api/v1/cards/{id}/analytics/by-category?from=2026-01-01&to=2026-04-30

# Top merchants
GET /card-api/v1/cards/{id}/analytics/by-merchant?from=2026-01-01&to=2026-04-30

# Monthly summary (all cards in org)
GET /card-api/v1/analytics/summary?from=2026-01-01&to=2026-04-30
```

---

## API Key Management

```bash
# Issue a new API key
POST /card-api/v1/api-keys

# List active keys
GET /card-api/v1/api-keys

# Revoke a key
DELETE /card-api/v1/api-keys/{id}
```

---

## Webhook Management

Register webhooks to receive card events in real time:

```bash
curl -X POST https://sandbox.nubbank.com/card-api/v1/webhooks \
  -H "Authorization: ApiKey cba_YOUR_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "My Card Events",
    "callbackUrl": "https://yourapp.com/webhooks/cards",
    "events": ["AUTHORIZATION.APPROVED", "CARD.BLOCKED", "FRAUD.CARD_DECLINED_HIGH_RISK"],
    "secret": "your-webhook-secret"
  }'
```

See [Webhooks →](./webhooks) for the full event catalogue and signature verification.

---

## Terminal Simulator (Sandbox Only)

Simulate card transactions in the sandbox:

```bash
# Simulate a purchase
curl -X POST https://sandbox.nubbank.com/api/v1/simulate/purchase \
  -H "Authorization: ApiKey cba_YOUR_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "cardNumber": "4000000000001234",
    "expiryDate": "04/29",
    "amount": 2500,
    "currency": "840",
    "terminalId": "TERM0001",
    "merchantId": "MERCH001",
    "merchantName": "Test Merchant London",
    "entryMode": "CHIP"
  }'
```

**Response:**
```json
{
  "data": {
    "responseCode": "00",
    "responseDescription": "Approved",
    "authCode": "123456",
    "availableBalance": 250000,
    "stan": "000001",
    "rrn": "261234567890"
  }
}
```
