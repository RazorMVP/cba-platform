# External Integrations — Credential-Flip Runbook

> How to take each external integration from its dev/simulated default to a real, live
> connection. The platform is built so that **going live is a config flip + credentials**,
> not a code change — every integration has a pluggable provider whose default is a
> no-op/simulator that needs no external system.

**Golden rule:** the default of every integration below is safe for dev/demo/CI (simulated
or pointed at a local container). Setting the `*_PROVIDER`/`*_GATEWAY` env var to a real
value **and** supplying its credentials is what activates the real path. Leave a provider on
its default and the app runs fully with no external dependency.

Legend for **State**:
- 🟢 **Adapter built** — real code path exists behind a flag; flip + credentials to go live.
- 🟡 **Credential-ready** — real client already wired; supply connection details only.
- 🔴 **Contract-gated** — needs a vendor/scheme relationship and/or certification before it can work at all.

---

## Quick reference — every env var

| Integration | Activate with | Credentials / connection vars |
|-------------|---------------|-------------------------------|
| SMS gateway | `SMS_PROVIDER=HTTP` | `SMS_HTTP_URL`, `SMS_HTTP_API_KEY`, `SMS_HTTP_SENDER` |
| Credit bureau | `CREDIT_BUREAU_PROVIDER=HTTP` | `CREDIT_BUREAU_URL`, `CREDIT_BUREAU_API_KEY`, `CREDIT_BUREAU_MIN_SCORE` |
| External payments | `EXTERNAL_PAYMENT_GATEWAY=HTTP` | `EXTERNAL_PAYMENT_URL`, `EXTERNAL_PAYMENT_API_KEY`, `EXTERNAL_PAYMENT_CALLBACK_SECRET` |
| Push notifications | `PUSH_PROVIDER=HTTP` | `PUSH_HTTP_URL`, `PUSH_HTTP_API_KEY` |
| Email / SMTP | (always real) | `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD` |
| Object storage (images) | `app.image.storage=S3` | `app.image.s3.{bucket,region,access-key,secret-key,endpoint-override}` |
| Keycloak / OIDC | `app.auth-bypass=false` | `KEYCLOAK_HOST`, `KEYCLOAK_PORT`, `KEYCLOAK_ISSUER_URI`, `KEYCLOAK_ADMIN_USERNAME/PASSWORD` |
| Redis | (always real in prod) | `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` |
| PostgreSQL | (always real) | `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD` |
| Field encryption | (always real) | `ENCRYPTION_KEY` |
| card-service ↔ backend | (always real) | `CARD_SERVICE_BASE_URL` (or `CARD_SERVICE_HOST`/`PORT`); service token: `CBA_BACKEND_SERVICE_SECRET`, `CARD_SERVICE_OAUTH_URI` |
| Card settlement export (×5 schemes) | `card.settlement.export.schemes.<s>.enabled=true` | per-scheme SFTP/HTTPS creds (see below) |
| HSM (fep-service) | `fep.hsm.provider=THALES` | `HSM_HOST`, `HSM_PORT` + LMK ceremony |
| Card scheme ISO 8583 links | n/a (network) | leased line/VPN + scheme certification |

---

## 1. SMS gateway 🟢

- **What / where:** `com.cba.notification.sms.SmsProvider`; dispatch via `com.cba.social.SmsDispatchService`; used by `POST /api/v1/smscampaigns/{id}/send`.
- **Default:** `SMS_PROVIDER=NONE` → `NoOpSmsProvider` logs and simulates a successful send (message rows become `SENT`, no SMS billed).
- **Go live:**
  1. `SMS_PROVIDER=HTTP`
  2. `SMS_HTTP_URL=` your gateway's send endpoint (e.g. Africa's Talking / a Twilio-compatible gateway / an in-house aggregator).
  3. `SMS_HTTP_API_KEY=` bearer token (omit for open/dev gateways).
  4. `SMS_HTTP_SENDER=` sender id / short code.
- **Body posted:** `{ "to", "from", "message" }` JSON + `Authorization: Bearer <key>`. A gateway with a different shape needs a sibling `SmsProvider` behind a new `havingValue` — no change to the dispatch layer.
- **Verify:** `POST /api/v1/smscampaigns/{id}/send` with one recipient → response `provider` reads `HTTP` and `sent=1`.

## 2. Credit bureau 🟢

- **What / where:** `com.cba.system.bureau.CreditBureauProvider`; policy in `com.cba.system.CreditBureauCheckService`; `POST /api/v1/creditbureaus/check`.
- **Default:** `CREDIT_BUREAU_PROVIDER=SIMULATED` → deterministic 300–850 score, no external call.
- **Go live:**
  1. `CREDIT_BUREAU_PROVIDER=HTTP`
  2. `CREDIT_BUREAU_URL=` bureau lookup endpoint (TransUnion / Metropol / CRC / etc.).
  3. `CREDIT_BUREAU_API_KEY=` bearer token.
  4. (optional) `CREDIT_BUREAU_MIN_SCORE=` pass threshold (default 600).
- **Body posted:** `{ "nationalId", "fullName", "country" }`; expects a numeric `score` (and optional `reference`) in the 2xx body. Different bureau contract → sibling provider.
- **Note:** each real bureau usually needs its own adapter (different auth, field names, sandbox). Add one `HttpXxxCreditBureauProvider` per bureau behind distinct `havingValue`s; the `CreditBureauIntegration.implClass` column can label which bureau an admin registered.
- **Contract:** 🔴 a bureau membership agreement + sandbox credentials are required before the HTTP path returns real data.

## 3. External payments — SWIFT / SEPA / ACH 🟢

- **What / where:** `com.cba.payment.gateway.ExternalPaymentGateway`; wired into `PaymentService.initiateExternalPayment`; `POST /api/v1/payments/external`.
- **Default:** `EXTERNAL_PAYMENT_GATEWAY=SIMULATED` → accepts and returns a synthetic network reference (external payments settle immediately in dev).
- **Go live:**
  1. `EXTERNAL_PAYMENT_GATEWAY=HTTP`
  2. `EXTERNAL_PAYMENT_URL=` PSP / correspondent-bank submit endpoint.
  3. `EXTERNAL_PAYMENT_API_KEY=` bearer token.
  4. `EXTERNAL_PAYMENT_CALLBACK_SECRET=` a random shared secret (≥ 32 bytes) agreed with the PSP. **Unset → every callback answers `503 CALLBACK_NOT_CONFIGURED`**, so payments stay `PROCESSING` until ops resolve them by hand.
  5. Give the PSP the callback URL `https://<api-host>/api/v1/payments/external/callbacks` and the signing scheme below; route it through the ingress (it needs no user token).
- **Lifecycle _(cont. 59, backlog 1)_:** in one transaction the source is debited under the withdrawal rules and `DR deposit / CR 2400 Outgoing Payments in Transit` is posted, then the instruction is submitted with our `EXT-` reference.
  - **4xx** → `400 EXTERNAL_PAYMENT_REJECTED`, everything rolls back (no funds leave the account).
  - **2xx** → `PROCESSING` (`submitOutcome=ACCEPTED`, `networkReference` from the response's `networkReference`/`uetr`/`reference`/`id`/`trn`).
  - **5xx / timeout / connection error** → `PROCESSING` with `submitOutcome=UNKNOWN` and **the debit kept**: the payment may have gone out. Ask the PSP before recording an outcome.
- **Callback the PSP must send** (one per payment outcome, safe to retry):
  ```
  POST /api/v1/payments/external/callbacks
  Content-Type: application/json
  X-Gateway-Timestamp: <epoch seconds, within 5 minutes>
  X-Gateway-Signature: sha256=<hex(HMAC-SHA256(secret, timestamp + "." + rawBody))>
  (no Authorization header)

  {"reference":"EXT-4F2A91C0","networkReference":"<UETR>","status":"SETTLED|RETURNED|REJECTED","reason":"..."}
  ```
  `SETTLED` → DR 2400 / CR nostro (activity `ASSET_EXTERNAL_PAYMENT_NOSTRO`, default **1002 Cash at Bank** — remap it to the correspondent's nostro GL in Financial Activity Accounts). `RETURNED`/`REJECTED` → source credited back, DR 2400 / CR deposit. A repeat answers `REPEAT`; a different outcome once the payment left `PROCESSING` → `409`. Every signed callback is stored in `external_payment_callbacks` (result, remote address); an unsigned one only as a bare invalid-attempt row, at most once a minute per address.
- **Stuck payments:** `GET /api/v1/payments/external?status=PROCESSING` lists them; an ADMIN other than the initiator closes one with `POST /api/v1/payments/{id}/external-outcome {outcome, reason}`. **2400 must reconcile to the sum of PROCESSING external payments.**
- **Not built:** a return after settlement (an incoming credit), external-payment fees (OUR/SHA charges), cross-currency external payments.
- **Contract:** 🔴 needs a real PSP / correspondent-banking / SWIFT-service-bureau relationship.

## 4. Push notifications 🟢

- **What / where:** `com.cba.notification.push.PushSender`; fan-out via `com.cba.notification.PushDispatchService`; `POST /api/v1/notifications/push`; device registry `push_devices`.
- **Default:** `PUSH_PROVIDER=NONE` → `NoOpPushSender` logs (token-masked) and simulates.
- **Go live:**
  1. `PUSH_PROVIDER=HTTP`
  2. `PUSH_HTTP_URL=` your push relay / FCM proxy endpoint.
  3. `PUSH_HTTP_API_KEY=` bearer token.
- **Dead-token handling:** a 404/410 (or FCM `UNREGISTERED`) auto-deactivates the device — no manual cleanup.
- **Native FCM/APNs:** the HTTP relay is deliberately generic. A native FCM HTTP v1 client needs a Google service-account JSON + OAuth2 token minting; APNs needs a `.p8` key + JWT. Add each as a sibling `PushSender` behind a new `havingValue` (e.g. `FCM`, `APNS`). This becomes a hard dependency for the Flutter mobile app (Phase 3).

## 5. Email / SMTP 🟡

- **What / where:** Spring `JavaMailSender` (real — `spring-boot-starter-mail`); used by notifications and report-mailing.
- **Default:** dev/docker point at **MailHog** (`MAIL_HOST=localhost`, `MAIL_PORT=1025`), so mail is captured, not sent.
- **Go live:** set `MAIL_HOST`, `MAIL_PORT` (587), `MAIL_USERNAME`, `MAIL_PASSWORD` to a real provider (SES / SendGrid / Mailgun / corporate relay). `starttls` is already enabled in the prod profile. No code change.

## 6. Object storage — client images 🟡

- **What / where:** `com.cba.customer.storage.StorageProvider` — `FileSystemStorageProvider` (default), `DatabaseStorageProvider`, `S3StorageProvider`.
- **Default:** `app.image.storage=FILE_SYSTEM`.
- **Go live (S3/MinIO/GCS):** `app.image.storage=S3` + `app.image.s3.{bucket,region,access-key,secret-key}`; set `endpoint-override` for MinIO / GCS-S3 / LocalStack.

## 7. Keycloak / OIDC 🟡

- **Default:** dev/docker run with `app.auth-bypass=true` (`DevAuthBypassFilter` injects an ADMIN principal — no Keycloak needed).
- **Go live:** deploy Keycloak, import the `cba` realm, set `KEYCLOAK_HOST/PORT`, `KEYCLOAK_ISSUER_URI`, `KEYCLOAK_ADMIN_USERNAME/PASSWORD`, and set `app.auth-bypass=false`. The web/partner/mobile clients are defined in the realm export.

## 8. Redis 🟡

- Rate limiting + cache. Dev may use `spring.cache.type=simple` and skip Redis; prod uses Redis (`REDIS_HOST/PORT/PASSWORD`). card-service's `binLookup` cache also uses it.
- **Backend cache outage (cont. 99):** with Redis down, a backend cache read or write is treated as a miss (`config.CacheConfig`; logged as `Cache 'tenants' unavailable`) — tenant lookups go to the database instead of failing the request. An eviction still fails its request (the account-number algorithm update), so no stale tenant entry outlives the outage. Rate limiting is separate (`RateLimitService`).

## 9. PostgreSQL / encryption / card-service link 🟡

- **PostgreSQL:** `DB_HOST/PORT/NAME/USERNAME/PASSWORD` (two DBs: main + card).
- **Field encryption:** `ENCRYPTION_KEY` (AES-256; PII converter). Must be stable across restarts or existing ciphertext is unreadable.
- **The bank's currency — set it before the first posting** (C.1): global configuration `functional-currency` (System →
  Global Config) is the ledger's functional currency (IAS 21 §8) **and** the default currency of every new product,
  charge, teller session and treasury placement. It is seeded from the default tenant — **USD** in the demo data
  (V4/V54). A Nigerian bank sets it to `NGN` on day one, before any account, product or journal exists. Once
  `journal_entries` has a row it is **locked** (`409 FUNCTIONAL_CURRENCY_LOCKED`): changing it then is a change of
  functional currency, applied by translating every item at the rate on the date of change (IAS 21 §35–37) — an
  accounting project with its own journals, not a settings edit. Check:
  `curl -H "Authorization: Bearer $TOKEN" $BASE/api/v1/configurations/functional-currency`.
  Foreign-currency (domiciliary) accounts need a deposit product in that currency: an account always takes its
  product's currency (`400 CURRENCY_MISMATCH` otherwise).
- **Partner portal token signing** (cont. 73): `PARTNER_JWT_SECRET` (k8s `backend-secret`), HS256, ≥ 32 bytes —
  `openssl rand -base64 48`. The backend **refuses to start** without it, with one under 32 bytes, or with a known public
  value (the old code default, the test value, `<CHANGE_ME…>`); only the dev / docker / test profiles
  (`app.partner.allow-dev-jwt-secret`) fall back to the public dev secret. Anyone holding the secret can mint a token for
  any partner organisation, so treat it like a signing key: secret manager, never in git. Rotating it logs every partner
  out (tokens last 24 h), nothing else.
- **Audit log and personal data** (cont. 99): `audit_log` is append-only and kept ten years. Since cont. 99 it records
  facts only — ids, statuses, amounts, and the *names* of personal fields that changed, never their values
  (`com.cba.audit.AuditValues`). **Code before cont. 99 wrote whole entities**: a consent's customer with decrypted
  names, beneficiaries' names and account numbers, identifiers' document numbers, addresses, note text, report
  recipients, maker-checker commands, and **webhook secrets and URLs** (hooks). Before go-live, if any environment ran
  that code with real customers, decide with the DPO (NDPA 2023 s.24, data minimisation; s.34 erasure) whether those
  rows are erased — a legal decision, not a migration, since the log is otherwise never edited — and **rotate every
  hook secret** created there. Dev and demo databases only hold synthetic data.
- **Card webhook secrets** (wave 3c PR 0, cont. 165): until then `GET /card-api/v1/webhooks` returned every webhook's
  HMAC signing secret to any API key (and let any key delete any webhook). Since 3c-0 the secret is in the registration
  answer only, and a key sees its own webhooks. **Before go-live, and in any environment that ran the older code with
  more than one API key holder: deregister and register every card webhook again** — that issues a new secret — and give
  the new secret to the receiving system. Old secrets keep verifying until their webhook is deregistered.
- **Decision reasons** (cont. 102): the reasons staff type for decisions (loan reject / write-off / interest waiver /
  foreclosure, an external payment's outcome, partner suspension, consent revocation, account holds) are kept in
  `decision_reasons`, not in `audit_log`; the audit entry records `reasonId`. A data subject request or a DPO instruction
  is actioned with `POST /api/v1/decision-reasons/{id}/redact` (ADMIN; or **Redact** in the Audit Log detail sheet):
  the text goes, and so does the decision record's own copy where it still holds the same text; who gave it, when, and
  the redaction (who, when, basis, ticket reference) stay. Audit entries written **before cont. 102** still contain the
  reason text — they come under the go-live decision in the bullet above.
- **Old fixed / recurring deposit tables** (GL posting PR 3f, cont. 139): migration V82 drops `fixed_deposit_products`,
  `fixed_deposit_accounts`, `recurring_deposit_products`, `recurring_deposit_accounts` and `deposit_account_transactions`
  **only when they are empty**; otherwise it stops with `V82: <table> still has N row(s)` and the backend does not start.
  Nothing seeds them, so a row there was typed in through the old module. Re-create the product as a deposit product
  (FIXED_DEPOSIT / RECURRING_DEPOSIT), open the customer's deposit with `POST /api/v1/accounts`, delete the old rows,
  restart. The old module never moved money (its money commands answered 501), so there is no balance to carry over.
- **Old GLIM table** (G.1 G1a, cont. 150): migration V87 drops `glim_accounts` **only when it is empty**; otherwise it
  stops with `V87: glim_accounts still has N row(s)` and the backend does not start. Nothing could create a row (no
  endpoint, and its NOT NULL share columns were never mapped), so a row there was typed in by hand. A group loan is now
  the member's own loan taken through the group: re-create each share with `POST /api/v1/loans` and `groupId`, delete
  the old rows, restart. V87 also adds `loans.group_id`; existing loans keep no group (they were never linked to one).
- **Loan schedules in whole kobo** (L.1, cont. 153): loans disbursed before L.1 hold instalments to 4 decimal places,
  which no cash or account payment settles exactly (a borrower who pays the instalment in whole kobo stays partly paid
  and counts days past due). After deploying L.1, as an ADMIN and outside close of business: `POST
  /api/v1/loans/schedule-rounding` (dry run, the default) → review `loansChanged` and the per-currency `interestChange`
  (at most half a kobo per loan) and `accrualCorrection` → `POST /api/v1/loans/schedule-rounding?dryRun=false`. Any id
  under `failed` is listed in the log; fix it and run again (a loan already whole is unchanged). New loans need nothing.
- **Loan-fee caps** (L.4, cont. 158): V90 seeds the CBN Guide to Charges 2020 caps (management 1 %, facility
  enhancement 1 %, restructuring 0.5 %, commitment 1 %, total lending fees 2 %, penal 1 % / 0.25 % a month, 7 days'
  grace) and refuses any loan fee above the rule in force (`400 CHARGE_EXCEEDS_CAP`), at disbursement too. Before go-live:
  (1) `GET /api/v1/charge-caps` and confirm the rules are the ones the bank is held to — **a microfinance bank sets
  `graceDays` 3** (end the two penal rules today, add them again from tomorrow); (2) check every loan product's flat
  `originationFee` against 1 % of its **minimum** principal — a larger flat fee makes small loans refuse at disbursement
  (V90 brought the six demo products within it; a bank's own products are not changed); (3) tag loan charge definitions
  with `regulatoryCategory` where the default is wrong (a penalty counts as `PENAL_CHARGE`, a disbursement charge as
  `MANAGEMENT_FEE`, anything else only against the total). **When CBN revises the guide:** end each rule that changes
  (`PUT …/charge-caps/{id}` with `effectiveTo`) and add the new one from its start date — the revised guide issued as a
  draft in April 2026 has no separate fee caps (fees go into an APR), so if it is finalised the five fee rules end and
  only the penal rules stay.
- **Customer name search index** (cont. 98): `CUSTOMER_NAME_INDEX_KEY` (k8s `backend-secret`), ≥ 32 bytes, **its own
  value** — `openssl rand -base64 48`. Names are encrypted, so the backend keeps keyed hashes (HMAC-SHA256) of each name
  word and its 3–12-letter prefixes in `customers.name_index` to search them. With the key, anyone holding a database copy
  can test guessed names against it, so it is as sensitive as `ENCRYPTION_KEY` and must not be the same value (one leak
  would expose both). The backend **refuses to start** without it, with one under 32 bytes, or with a known public value;
  only the docker / dev / test profiles (`cba.encryption.allow-dev-name-index-key`) fall back to a public dev key.
  **Rotating it** is safe: at the next start `CustomerNameIndexRebuilder` sees a new key check value in
  `customer_name_index_state` and re-indexes every customer (one transaction, advisory lock — pods don't race) before the
  app reports ready; until then that pod's searches may miss customers, so roll pods one at a time. Each start also indexes
  customers left without an index (created by an older pod during a rolling deploy).
- **card-service card numbers at rest** (backlog 2 PR B, cont. 68): `cards.pan_encrypted` and `token_vault.dpan_encrypted`
  are `ENC1:` ciphertext under card-service's key (`JASYPT_ENCRYPTOR_PASSWORD`, k8s secret `platform-secrets`; or
  `ENCRYPTION_KEY`). card-service **refuses to start** with a blank key, one under 32 characters, or a known public value
  (`dev-encryption-key-change-in-prod`, `dev_encryption_key_at_least_32_chars`, `<CHANGE_ME_MIN_32_CHARS>`, the test key) —
  `CARD_ALLOW_DEV_ENCRYPTION_KEY=true` accepts them for local runs only; **never set it in Kubernetes**. The key can't be
  changed later without re-encrypting every row (no rotation tooling yet), and losing it makes every card number unreadable:
  keep it in the secret manager with a backup. The CVV is no longer stored (V23).
  - **The first deploy of PR B** runs `V24__EncryptCardSecrets`, which rewrites every clear card number in one transaction
    (logs counts only). Afterwards: (1) `VACUUM FULL cards, token_vault;` in a quiet window — PostgreSQL keeps the old row
    versions, with the clear values, until vacuumed (it locks both tables while it runs); (2) expire or re-encrypt backups,
    dumps and WAL archives taken before the deploy — they still hold clear card numbers and CVVs (PCI DSS 4.0 §3.2.1, §3.5.1).
    Neither step can be done from the code.
  - **Settlement files carry the full PAN under `CARD_SETTLEMENT_EXPORT_ROLE=ACQUIRER`** (backlog 2 PR C): switching that on brings
    cardholder-data transmission to the schemes into PCI DSS scope — get the compliance sign-off first (`docs/deferred-backlog.md` item 2).
    An HTTPS scheme's `https-endpoint` must be an `https://` URL: anything else is refused and nothing is sent (PCI DSS 4.0 §4.2.1).
- **backend ↔ card-service:** `CARD_SERVICE_BASE_URL` (compose/k8s; `CARD_SERVICE_HOST/PORT` still honoured) (REST).
- **backend → card-service service token** (cont. 33): card-service accepts only Keycloak JWTs, so the backend uses the
  `client_credentials` grant of Keycloak client **`cba-backend-service`** (realm role **`CARD_READER`** only: list/get card,
  balance, authorization history).
  - **Secret:** one value, `CBA_BACKEND_SERVICE_SECRET`, given to **both** Keycloak (filled into `cba-realm.json` at import)
    and the backend. Generate with `openssl rand -base64 32`; k8s keys `keycloak-secret` + `backend-secret`.
  - **Token URI:** `CARD_SERVICE_OAUTH_URI`, on the **same Keycloak host as card-service's issuer**
    (`http://keycloak:8180/realms/cba/...` in compose/k8s), or card-service rejects the token's `iss`.
  - **Existing realm:** `--import-realm` skips a realm that already exists, so on an existing Keycloak create the client by
    hand (Clients → Create: client authentication ON, only "Service accounts roles" flow; Service account roles → assign
    realm role `CARD_READER`, after creating that role) and copy its secret.
  - **Rotate:** regenerate the client secret in Keycloak, update both secrets, restart the backend (the cached token
    expires within its lifetime, default 300 s).
  - **Verify:** `curl -u cba-backend-service:$SECRET -d grant_type=client_credentials $TOKEN_URI` returns a token whose
    `realm_access.roles` is `["CARD_READER"]`; AISP `/accounts` for a customer with cards lists them. Secret unset → the
    backend logs a WARN at startup and card data is omitted.
- **fep-service → card-service service token** (cont. 34): card-service's `/api/v1/internal/**` (authorize, advise,
  reverse, **PAN de-tokenisation**) and the BIN endpoints fep uses require a Keycloak JWT; the internal ones need realm
  role **`FEP_SERVICE`**, held only by client **`cba-fep-service`**.
  - **Secret:** `CBA_FEP_SERVICE_SECRET`, the same value for **Keycloak** (realm import placeholder) and **fep-service**.
    k8s keys `keycloak-secret` + `fep-service-secret`. Token URI `FEP_CARD_SERVICE_OAUTH_URI` (same Keycloak host as
    card-service's issuer). fep-service is on Spring Security 6.2, so the token is fetched by a small built-in client
    (`CardServiceTokenProvider`): shared, renewed 30 s before expiry.
  - **Existing realm:** not re-imported. Create role `FEP_SERVICE`, then client `cba-fep-service` (client authentication
    ON, only "Service accounts roles"), assign it `FEP_SERVICE`, copy the secret.
  - **Unset secret:** fep-service logs a WARN and calls without a token; a card-service without dev bypass refuses
    them, so every authorization declines with RC 96.
  - **Verify:** the client_credentials token's `realm_access.roles` is `["FEP_SERVICE"]`; `curl -X POST
    $CARD/api/v1/internal/detokenize` without a token → 401.
- **card-service → backend service token** (cont. 35): the backend's `GET /api/v1/accounts/{id}/balance`
  (debit-card funds check) admits realm role **`CARD_SERVICE`**, held only by client **`cba-card-service`**.
  - **Secret:** `CBA_CARD_SERVICE_SECRET` for both Keycloak and card-service (k8s `keycloak-secret` + `card-service-secret`).
  - **Token URI:** `BACKEND_OAUTH_URI`, on the same Keycloak host as the backend's issuer.
  - **Unset secret:** card-service logs a WARN and every debit-card authorization declines RC 91.
  - **Settlement isolation:** settlement HTTPS uses a separate `settlementRestTemplate` that never carries this token.
- **card-service edge (cont. 34):**
  - the public ingress sends `/api/v1/internal` and `/actuator` to `card-service-blackhole` (no endpoints → 503);
  - `card-service-networkpolicy.yaml` admits only fep-service, backend and the ingress controller on 8081. The
    controller's namespace is assumed to be `ingress-nginx`; change it to yours. It needs a NetworkPolicy-enforcing CNI.

### 9a. Before the first deploy — service-credential checklist

> **Tills belong to their cashiers (T.2, cont. 133):** before anyone opens a till, link every teller's user to their
> staff record (Admin → Users → Link staff, or `PUT /api/v1/users/{id}/staff`) and assign each cashier by choosing the
> staff member. A cashier assigned before T.2 with free text answers `403 CASHIER_NOT_LINKED` until it is assigned
> again; a user with no staff record gets `403 USER_NOT_LINKED`. Only the cashier's own user can put cash through a
> till — an ADMIN can open and close it but not post. **Local docker:** under the dev auth bypass every request is
> `dev-bypass-admin`, so link that name to the cashier's staff record to use a till locally:
> `INSERT INTO platform_users (username, email, first_name, last_name, staff_id) VALUES ('dev-bypass-admin',
> 'dev@example.com', 'Dev', 'Admin', '<staff id>');`

> **The bank's time zone (Z.1, cont. 127; card-service Z.2, cont. 128):** set **`BANK_TIME_ZONE`** to the same value in backend `backend-config` **and** `card-service-config` (default `Africa/Lagos`)
> to the zone of the bank's head office **before go-live**. It decides every business date, the nightly CoB (23:55 in that
> zone) and SQL `CURRENT_DATE`; an unknown zone refuses to start. Changing it later is a restart and moves the day boundary
> of everything dated afterwards — don't change it once the bank is live. In card-service it decides the settlement batch
> date and the 23:57 close / 23:58 export crons; the two services must agree, or a purchase and its clearing land on
> different days.

> **Renamed in cont. 106:** the token endpoints are `CARD_SERVICE_OAUTH_URI`, `BACKEND_OAUTH_URI` and
> `FEP_CARD_SERVICE_OAUTH_URI` (a ConfigMap key containing "TOKEN" trips Trivy KSV-0109). The old `*_TOKEN_URI`
> names are still read as a fallback, so an existing environment keeps working; the new name wins when both are set.
>
> **Kubernetes go-live values added in cont. 107 (H.1):** `backend-secret` now carries **`ENCRYPTION_KEY`** (customer
> PII; the backend refuses to start without it — it was missing, so the backend never started on Kubernetes) and
> **`MAIL_USERNAME` / `MAIL_PASSWORD`**; `backend-config` carries **`MAIL_HOST`** (placeholder) and `MAIL_PORT` 587 (§5 —
> MailHog isn't deployed there). Keycloak runs **`cba-keycloak`** (pre-built for PostgreSQL; the stock image with
> `--optimized` ignored `KC_DB`). Customer images are stored in the database (`APP_IMAGE_STORAGE: DATABASE`). The
> namespace enforces Pod Security "restricted" — every pod is non-root with a read-only root filesystem.
>
> **`KEYCLOAK_DB_PASSWORD` must be a real value in `postgres-main-secret`** before postgres-main first starts:
> the k8s init script (`postgres-main-init`) stops on an empty value or the `<CHANGE_ME>` placeholder — until
> cont. 106 it fell back to a password published in this repository.

Nothing here affects a local `docker compose` run: there, both secrets default to `local-dev-only-change-me`
for Keycloak and the service alike, and card-service runs with the dev auth bypass. Every item below fails
**quietly**: nothing crashes, but card authorizations decline with **RC 96** (fep-service) or Open Banking
card data comes back empty (backend), and the logs show `No card-service token …`.

**1. One secret per service client, given to both sides.**

| Variable | Keycloak (realm import) | Service | k8s secrets |
|---|---|---|---|
| `CBA_FEP_SERVICE_SECRET` | client `cba-fep-service` | fep-service | `keycloak-secret`, `fep-service-secret` |
| `CBA_BACKEND_SERVICE_SECRET` | client `cba-backend-service` | backend | `keycloak-secret`, `backend-secret` |
| `CBA_CARD_SERVICE_SECRET` | client `cba-card-service` | card-service | `keycloak-secret`, `card-service-secret` |

- Generate each with `openssl rand -base64 32`, and put the **same** value in both secrets of its row.
- Mismatch → Keycloak answers `401 invalid_client`. Unset in the service → a startup WARN, then calls go without a token.

**2. An existing realm is not updated.** `--import-realm` skips a realm that already exists (Keycloak
behaviour), so on a Keycloak that already has realm `cba`, create these by hand in the admin console:
1. Realm roles → create `FEP_SERVICE`, `CARD_SERVICE` (and `CARD_READER` if missing).
2. Clients → create `cba-fep-service`, with:
   - **Client authentication** ON;
   - every flow off except **Service accounts roles**;
   - default client scope `roles`.

   Do the same for `cba-card-service` and `cba-backend-service` if they're missing.
3. Each client's **Service account roles** tab → assign **only** its role (`FEP_SERVICE` / `CARD_SERVICE` / `CARD_READER`).
   `KeycloakRealmServiceClientTest` guards the realm *files*, not a live server.
4. **Credentials** tab → copy or set the secret, and use that value in both k8s secrets (item 1).

Then check: `curl -s -u cba-fep-service:$SECRET -d grant_type=client_credentials $KEYCLOAK/realms/cba/protocol/openid-connect/token`
returns a token whose `realm_access.roles` is exactly `["FEP_SERVICE"]` (`["CARD_READER"]` for the backend client).

**3. NetworkPolicy namespace and CNI.**
- `infrastructure/k8s/card-service/card-service-networkpolicy.yaml` admits only:
  - fep-service;
  - backend;
  - pods in the namespace whose `kubernetes.io/metadata.name` is `ingress-nginx` (Kubernetes sets this label on every
    namespace since 1.21).
- Find your controller's namespace with `kubectl get pods -A | grep -i ingress`, and change the policy if it differs
  (e.g. `kube-system` for k3s Traefik). If it's wrong, the **whole public card-service surface** fails with 502/504:
  card API, 3DS ACS, admin card screens. fep-service and backend still work, which hides the cause.
- The policy only works on a CNI that enforces NetworkPolicy (Calico, Cilium, …). Elsewhere it is silently ignored.
  You lose that layer, but the FEP_SERVICE token check and the ingress blackhole still protect `/api/v1/internal/**`.
- Kubelet probes come from the node and are normally allowed. If pods turn unready right after the policy lands,
  check the CNI first.

**4. What the pipeline applies, and what it doesn't.**
- Applied automatically: the card-service deploy job runs `kubectl apply -f infrastructure/k8s/card-service/`. That
  ships the NetworkPolicy and the blackhole Service, so item 3 must be right **before** the first deploy.
- Applied once by hand: Keycloak, fep-service, `secrets/` and `configmaps/` are the one-time cluster bootstrap
  (`docs/deferred-backlog.md` item 8). Items 1 and 2 belong there.

**5. Verify after deploying.**
1. `curl -s -o /dev/null -w "%{http_code}\n" -X POST https://card-api.<domain>/api/v1/internal/detokenize` → **503**
   (the ingress blackhole; the request never reaches card-service).
2. A test authorization through fep-service approves or declines on its merits, not RC 96.
3. AISP `/accounts` for a customer with cards lists them.

## 10. Card scheme settlement file export ×5 🟢🔴

- **What / where:** `com.cba.card.settlement.*` — real binary exporters (Visa BASE II, Mastercard IPM, NIBSS, PAPSS/JSON, CUPS) + SFTP/HTTPS transmitter, in **card-service**.
- **Default:** all 5 schemes `enabled: false`.
- **Go live per scheme:** `card.settlement.export.schemes.<scheme>.enabled=true` + its SFTP/HTTPS creds:
  - Visa: `VISA_SFTP_HOST/USER/KEY_PATH` + **`VISA_SFTP_KNOWN_HOSTS`**
  - Mastercard: `MC_SFTP_HOST/USER/KEY_PATH` + **`MC_SFTP_KNOWN_HOSTS`**
  - Verve: `VERVE_SFTP_HOST/USER/KEY_PATH` + **`VERVE_SFTP_KNOWN_HOSTS`**
  - Afrigo/PAPSS: `PAPSS_ENDPOINT` + `PAPSS_API_KEY` (HTTPS)
  - UnionPay: `CUP_SFTP_HOST/USER/KEY_PATH` + **`CUP_SFTP_KNOWN_HOSTS`**
- 🔒 **Host-key pinning is mandatory for SFTP schemes.** Set `*_SFTP_KNOWN_HOSTS` to an
  OpenSSH `known_hosts` file path, or `*_SFTP_KNOWN_HOSTS_ENTRY` to a literal line
  (`[host]:port ssh-rsa AAAA...`) where mounting a file is awkward. With neither set, an
  enabled scheme **fails closed** — `transmit()` throws before opening a connection, so no
  settlement file and no authentication attempt reaches an unverified host. Take the key
  from the scheme's onboarding pack; do **not** harvest it by connecting and trusting
  whatever answers.
- 🔒 **Optional mutual TLS for Afrigo/PAPSS:** `PAPSS_MTLS_KEYSTORE` +
  `PAPSS_MTLS_KEYSTORE_PASSWORD` (PKCS12; `PAPSS_MTLS_KEYSTORE_TYPE` to override), plus
  `PAPSS_MTLS_TRUSTSTORE`/`_PASSWORD` only if PAPSS uses a private CA. Unset = one-way TLS
  with bearer auth (server cert still verified). Set-but-unloadable **fails closed** rather
  than silently downgrading to bearer-only.
- **Contract:** 🔴 requires scheme membership + real interchange rate tables.

## 11. HSM — Thales payShield (fep-service) 🟢🔴

- **What / where:** `com.cba.fep.hsm.HsmAdapter` — `SoftwareHsmAdapter` (default, software crypto) vs `ThalesPayShieldAdapter` (stub).
- **Go live:** `fep.hsm.provider=THALES` + `HSM_HOST/PORT`; complete the ThalesPayShieldAdapter TCP command implementations.
- **Contract:** 🔴 real payShield 9000/10000 + an LMK/ZMK/ZPK key ceremony.

## 12. Card scheme ISO 8583 network links 🔴

- **What / where:** fep-service (Netty ISO 8583 :8583); today driven only by the card-service terminal simulator.
- **Go live:** leased line / VPN to each scheme switch (Visa/MC/Verve/Afrigo/UnionPay) + **end-to-end certification** per scheme. No dev shortcut — this is pure vendor/certification work. Related contract-gated items: **3-D Secure Directory Server** registration per scheme (`com.cba.card.threeds`) and **card personalization bureau** transmission (`com.cba.card.bureau` → Thales/HID/Idemia).

---

## Partner portal → backend (backlog 19)

- **How it reaches the API:** the portal calls the relative `/api/v1` on its own origin; whoever serves it forwards `/api/` to the backend. No CORS, CSP `connect-src 'self'`. `VITE_API_URL` (build time) still overrides it.
- **Docker image / compose:** nginx forwards `/api/` to `API_UPSTREAM` (default `http://backend:8080`, the compose service; set it to the backend's Service URL in Kubernetes). nginx resolves the name at start, so the backend's DNS name must exist when the portal starts.
- **`npm run dev`:** Vite forwards `/api` to `localhost:8080`.
- **Vercel — not live yet (needs a public backend, backlog 8):** add to `partner-portal/vercel.json` `rewrites`, **before** the SPA rule: `{ "source": "/api/(.*)", "destination": "https://<public-api-host>/api/$1" }`, redeploy, then log in on the live portal. Until then every portal API call on Vercel is a 404.
- The Sandbox page and `docs-site/docs/sdks-tools.md` show `sandbox.nubbank.com`, the planned public host; it has no DNS record yet. Update both if a different host is chosen.

---

## CI/CD & ops accounts (non-runtime)

| Purpose | Secret(s) |
|---------|-----------|
| Vercel deploys (web / partner-portal / docs) | `VERCEL_TOKEN`, `VERCEL_ORG_ID`, `VERCEL_PROJECT_ID_*` |
| Snyk | `SNYK_TOKEN` |
| OWASP NVD | `NVD_API_KEY` |
| Kubernetes deploy | `KUBE_CONFIG_STAGING`, `KUBE_CONFIG_PROD` |
| GHCR image push | `GITHUB_TOKEN` (built-in) |

---

## What's still real engineering (not just credentials)

- **Per-vendor adapters** for credit bureau, SMS, push, external payments — each real provider (TransUnion vs Metropol; Twilio vs Africa's Talking; FCM vs APNs; each PSP) may need its own `havingValue` sibling with vendor-specific auth and field mapping. The framework is done; each vendor is a small, isolated addition.
- **Async external-payment settlement** lifecycle (status webhooks).
- **Thales payShield** command implementations + HSM key ceremony.
- **Scheme ISO 8583 connectivity + certification**, 3DS DS registration, personalization-bureau file transmission — all vendor/certification-gated.
