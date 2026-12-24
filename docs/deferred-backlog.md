# Deferred Backlog — Known Future Work

> Durable record of features that are **intentionally deferred**, with enough context to pick up
> cold. Each was scoped and consciously left because it's a proper design task, a compliance
> decision, lacks a clean trigger, or is a documented dev-simplification — *not* because it was
> forgotten. First written Session 121 cont. 10 (items 1–3) after item C closed everything
> reasonably contained (CONSENT.EXPIRED, PAYMENT.REVERSED, AUTHORIZATION.REVERSED, RATE_LIMIT.*,
> FEP↔card-service contract). **Expanded cont. 11 (2026-07-21)** with a full-codebase sweep for
> every remaining deferral marker (items 4–7 + the roadmap section). **Items 8–9 added Session 125
> cont. 10 (2026-09-23)**: the CI secrets and variables that deployment and SonarCloud need. **Item 10 added
> Session 125 cont. 32 (2026-10-14)**: user-defined (custom) reports, withdrawn on security review. **Items 11–13 added
> cont. 33**: found while wiring the backend → card-service service token. **Items 14–17 added cont. 35**. **Item 18 added cont. 37; items 19–20 added cont. 42 (2026-10-19)**: the partner portal has no reachable API; card-service's rate limiter keys on unverified identity. **Item 21 added cont. 46; item 22 added cont. 53 (2026-11-02)** when 21 was closed: what an issuer sends the schemes (chargebacks, retrieval requests, fee collections).
>
> **Not in this list** (deliberately): intentional dev features that are correct as-is —
> `DevAuthBypassFilter` (prod uses Keycloak), fraud/3DS last-resort scalar guards, Stitch
> `*.prototype.html` design refs, demo-data plaintext markers. And the whole external-integration
> go-live set (HSM hardware, scheme network links, real vendor adapters) lives in
> `docs/integration-runbook.md` — see the Roadmap section at the bottom.

Legend — **Effort**: S / M / L. **Risk**: what makes it non-trivial.

---

## 1. ✅ DONE (cont. 60) — Async external-payment settlement lifecycle

> **Done in backlog set 2 PR A** (plan `docs/plans/2026-11-09-backlog-set-2.md`; decisions D1–D4 "a"). Debit first under
> the withdrawal rules + DR deposit / CR new GL 2400 Outgoing Payments in Transit, then submit; 4xx rolls back, 5xx/timeout
> keeps the debit (`submit_outcome=UNKNOWN`); `PROCESSING` until the HMAC-signed callback
> (`POST /api/v1/payments/external/callbacks`, `EXTERNAL_PAYMENT_CALLBACK_SECRET`, unset → 503) or ops
> (`POST /api/v1/payments/{id}/external-outcome`, not the initiator) settle it (DR 2400 / CR nostro, default 1002) or return it
> (credited back, status `RETURNED`). `network_reference` has its own column. Reversing an external payment is refused (it
> was an NPE). Still not built: a return **after** settlement (an incoming credit — no incoming payments yet), fees
> (OUR/SHA charges), cross-currency external payments. The text below is the original scoping.


**Effort: L · Risk: money path + external contract**

### What it is
External payments (SWIFT/SEPA/ACH) currently settle **synchronously**: `PaymentService.initiateExternalPayment`
submits to the pluggable `ExternalPaymentGateway`, and on an ACCEPTED ack sets the `Payment` status to
`COMPLETED` immediately. Real cross-border/interbank settlement is **asynchronous** — a submit is only an
acknowledgement; final settlement (or a return) arrives later, out of band.

### Current state (as built, Session 121 cont. 0)
- `com.cba.payment.gateway.ExternalPaymentGateway` — `submit(instruction)` → `GatewayResult` (ACCEPTED / REJECTED).
- `SimulatedExternalPaymentGateway` (default): accepts + returns a synthetic `networkReference`, settles now.
- `HttpExternalPaymentGateway` (`app.payments.external.gateway=HTTP`): real POST; ACCEPTED → treated as final.
- `PaymentService.initiateExternalPayment`: **submits BEFORE debiting** (a REJECT rolls back — no phantom debit),
  then sets `COMPLETED`. Stores `networkReference` in `externalReference` when the caller gave none.
- `PaymentStatus` enum already has `PENDING, PROCESSING, COMPLETED, FAILED, REVERSED` (no `RETURNED`).

### What's needed
1. On ACCEPTED, set status **`PROCESSING`** (not `COMPLETED`) for the HTTP gateway path. (Simulated gateway may
   still settle immediately for dev.)
2. A **status-callback receiver** the PSP/gateway calls with the final outcome, keyed on `networkReference`:
   e.g. `POST /api/v1/payments/external/callbacks` with `{networkReference, status, reason}`.
   - **Idempotent** (same callback may arrive twice) + **authenticated** (HMAC signature / shared secret /
     mTLS — do not trust an unauthenticated status flip on the money path).
3. Transition on callback: `PROCESSING → COMPLETED` or `→ FAILED` (add a `RETURNED` status if you want to
   distinguish a bank return from an outright failure).
4. On FAILED/RETURNED: **credit the source back** (reverse the debit) — mirror the rollback semantics already
   in `reversePayment`.
5. Move the partner webhook firing to the **terminal** callback: today `PispController` fires
   PAYMENT.COMPLETED/FAILED off the *synchronous* response; with async, PAYMENT.INITIATED fires on submit and
   the terminal event fires from the callback handler.

### Seams / files
`com.cba.payment.gateway.*`, `PaymentService.initiateExternalPayment`, `Payment` (status), a new callback
controller, `PispController` event firing, `PaymentReversedEvent`/reversal for the return path.

### Gotchas
- Money path — every state transition needs tests + audit.
- The callback must be idempotent and signed; a spoofed "COMPLETED" must not be possible.
- Reconciliation: payments stuck in `PROCESSING` past an SLA need a sweep/timeout (a `@Scheduled` job).

---

## 2. ✅ DONE (cont. 67–69) — Full-PAN decrypt in card settlement export: PR A (API), PR B (encrypt at rest), PR C (full PAN in the file)

> **Found while scoping this item (2026-11-16): card-service's PAN, CVV and DPAN columns were never encrypted,
> and the PAN and CVV were returned by the card APIs.** `cards.pan_encrypted`, `cards.cvv_encrypted` and
> `token_vault.dpan_encrypted` are plain `String` columns — card-service has no JPA `AttributeConverter` at all;
> `@EnableEncryptableProperties` (which the code comments relied on) only decrypts `ENC(...)` *config* values. And
> `Card` is returned as JSON with no `@JsonIgnore`, so `GET /api/v1/cards…` and `/card-api/v1/cards…` (API-key
> partners too) carried `panEncrypted` / `cvvEncrypted` — the clear values (PCI DSS 4.0 §3.5.1, §3.4.1, §3.3.3).
> Plan agreed with the user ("A now / B, then C"):
> - **PR A ✅ (cont. 67):** both fields (and `TokenVault.dpanEncrypted`) `@JsonIgnore`; the ADMIN
>   `GET /api/v1/tokens/detokenize?dpan=` (full PAN out, DPAN in the URL, no caller) removed — fep-service uses
>   `POST /api/v1/internal/detokenize` (a GET there now matches only `DELETE /api/v1/tokens/{tokenRef}`, so it
  answers 405); unknown paths 404 / wrong methods 405 instead of 500.
>   `CardPanExposureIntegrationTest`.
> - **PR B ✅ (cont. 68; plan `docs/plans/2026-11-16-backlog-2-card-secrets.md`, D1a + D2a):** `card.CardSecrets`
>   encrypts the PAN and DPAN on write as `ENC1:` + Jasypt AES-256 (random IV) and decrypts only where the clear
>   value is needed (de-tokenize; PR C's file) — explicit, not a JPA converter, so card loads never decrypt; anything
>   without `ENC1:` is refused. `V24__EncryptCardSecrets` (a Spring-bean Flyway Java migration) encrypted the existing
>   rows; lookups use `pan_hash` / `dpan_hash`, unaffected. The CVV is no longer stored (V23 drops the column; it was a
>   random number nothing read — the HSM derives the real one). card-service refuses to start with a blank, short or
>   publicly known key unless `CARD_ALLOW_DEV_ENCRYPTION_KEY=true` (local/test only). **Still manual:** `VACUUM FULL`
>   and expiring backups taken before the deploy (`docs/integration-runbook.md` §9).
>   The plan's PR C is done too (cont. 69): `SettlementFileExportService.filePan` decrypts each record's PAN into the
>   file body **only under `card.settlement.export.role=ACQUIRER`** (empty under the default `ISSUER`, which exports
>   nothing — item 21); the masked PAN stays in logs and transmission rows; `SettlementExportRecord.toString()` omits
>   it. **What remains is not code:** switching to ACQUIRER brings cardholder-data transmission into PCI scope and
>   still needs the compliance decision below.

**Effort: M · Risk: PCI-DSS scope — requires compliance sign-off before building**

### What it is
Scheme settlement files (Visa BASE II, Mastercard IPM, NIBSS, PAPSS, CUPS) generally require the **full PAN**.
~~The export currently emits **masked PAN only**~~ — since cont. 69 the file body carries the full PAN under ACQUIRER (see above).

### Current state (card-service)
- `SettlementFileExportService.buildExportRecords` uses a **pure JdbcTemplate SQL** path.
  `card-service/.../settlement/SettlementFileExportService.java:279` →
  `"",  // pan — masked-only; full PAN decrypt deferred (Gap 7 decision)`.
- ~~The PAN is stored **encrypted** (`cards.pan_encrypted`, Jasypt/`FieldEncryptor`) — **cannot be decrypted in SQL**.~~
  Wrong: it is stored in clear (see the note above); once PR B encrypts it, SQL can't decrypt it.
- The 5 exporters already carry a `pan` field on `SettlementExportRecord`; they'd receive the real value.

### What's needed
1. Decrypt the PAN per record. The SQL path can't; options:
   - (a) Load each card via **JPA** (`FieldEncryptor` decrypts on read) for the PAN field, keeping the rest of
     the join in SQL; or
   - (b) A dedicated decrypt step in the serializer that resolves `card_id → full PAN` via the card repository.
2. Keep the masked PAN for logs/audit; only the **file body** gets the full PAN.

### ⚠️ Why this is gated, not "cleanup"
Putting full PANs into generated files **widens PCI-DSS scope** (storage + transmission of cardholder data) —
the masking was a deliberate control. Do **not** implement this as a silent change. It needs:
- An explicit compliance decision (scope, retention, encryption-at-rest of the export files, secure transmission).
- The settlement files themselves treated as CHD: encrypted at rest, access-controlled, short retention.

### Seams / files
`card-service` `SettlementFileExportService.buildExportRecords` (line ~279), `SettlementExportRecord`,
`Card.panEncrypted` / `FieldEncryptor`, the 5 `*Exporter` classes.

---

## 3. ✅ DONE (cont. 56) — ACCOUNT.ACCESS_GRANTED / ACCOUNT.BALANCE_UPDATED partner webhooks

> **Done in backlog set 1, PR A.** ACCESS_GRANTED: once per consent on authorise (decision D3a — the consent's account list). BALANCE_UPDATED: a JPA entity listener on `Transaction` (every balance change writes one) → AFTER_COMMIT notifier upserts `partner_balance_notifications(org, account)` for each usable `balances_read` consent → a scheduled dispatcher sends a signal-only event (D2a) at most once per 60 s window, trailing edge, re-checking the consent (V65). Bank accounts only — card balances (card-service) have no consent index. The text below is the original analysis.

**Effort: ACCESS_GRANTED S–M · BALANCE_UPDATED M–L · Risk: event volume + missing linkage**

### What it is
Two of the 17 partner webhook events never fire — there's no clean domain trigger for either.

### ACCOUNT.ACCESS_GRANTED
- **Candidate trigger:** AISP consent authorization. When an `accounts`-scoped consent is **authorised**, the
  TPP now has account access → fire ACCESS_GRANTED (per granted account, or once with the account list).
- **Seam:** `ConsentService.authoriseConsent` (already fires CONSENT.AUTHORISED; add ACCESS_GRANTED for
  account-scoped consents, resolving the accounts in scope).
- **Open question:** semantics vs CONSENT.AUTHORISED — is it per-account or per-consent? Decide before building.

### ACCOUNT.BALANCE_UPDATED
- **Candidate trigger:** any balance change (deposit / withdrawal / transfer / interest posting) on an account
  a TPP has an active consent for.
- **Why it's hard (the real blocker):**
  1. **No account → consenting-orgs lookup.** Consents are keyed by customer/TPP, not indexed by account. Need a
     query "which partner orgs have an active AISP consent covering account X."
  2. **Balance changes happen in many places** — `PaymentService` (transfer/external/reversal), `AccountService`
     (deposit/withdraw/hold), interest-posting CoB, teller cash. No single choke point. Would need a domain
     event on balance change (e.g. published from `Account` mutation or `Transaction` persist) + a listener.
  3. **High volume** — every transaction on a consented account fans out a webhook. Needs throttling/coalescing
     (e.g. debounce per account per window) to avoid a storm, plus the RATE_LIMIT-style dedup.
- **Seams:** a new balance-change domain event + `@TransactionalEventListener(AFTER_COMMIT)` listener (mirror
  `PaymentReversalPartnerNotifier`), a consent-by-account query, `PartnerWebhookDeliveryService`.

### Gotchas
- BALANCE_UPDATED is effectively a fan-out subscription system — treat it as such (volume, dedup, ordering),
  not a one-line wire. This is why it was deferred.

---

## 4. FEP EMV cryptogram + TLV handling is simplified for dev — TLV half ✅ DONE (cont. 59), HSM half open

> TLV half closed in Session 125 cont. 59 (decision D8a): `emv/tlv` `BerTlvParser` / `BerTlvBuilder` (EMV Book 3
> Annex B — multi-byte tags, `81`/`82` lengths, padding, nested templates); `EmvDataParser` and the UnionPay QPBOC
> parser use it (first occurrence wins, malformed → nothing). The 0110 DE55 is now only tag 91 = ARPC ‖ ARC, ARC =
> DE39, for approvals and declines whenever the request had an ARQC; responses no longer echo the request's ICC
> data. **Still open: point 1 below** — the ARPC/ARQC crypto still uses the hardcoded dev key, not HSM session keys.

**Effort: M · Risk: EMV correctness / crypto — real schemes reject malformed cryptograms & TLV**

### What it is
The fep-service EMV path validates/generates cryptograms and parses/builds DE55 (ICC data) with
**dev-simplified** algorithms and a hardcoded key, sufficient for the software HSM + tests but not
scheme-correct for production.

### Current state (fep-service)
- `emv/ArqcValidator.java:47` — "Uses a **hardcoded dev IMK**. Production retrieves the [issuer master key from the HSM]."
- `emv/ArpcGenerator.java:56,82` — "**simplified** MAC … in a real implementation the session key [derivation]"; "Simplified 3DES MAC for ARPC (dev mode)."
- `scheme/AbstractSchemeAdapter.java:46,62` — ARPC is appended "as raw bytes"; "**simplified append** — production code would use a proper **TLV builder**."
- `scheme/UnionPaySchemeAdapter.java:149` — "**simplified BER-TLV parser** targeting the CUP proprietary tags."

### What's needed
1. Real EMV session-key derivation and ARQC/ARPC via the **HSM** (the IMK never lives in code) — ties
   into the HSM go-live (`docs/integration-runbook.md`, Tier 1).
2. A proper **BER-TLV builder/parser** for DE55 construction and CUP/scheme private-tag parsing (this part
   is a code-correctness item independent of the HSM).

### Notes
`FepSocketRoundTripTest` / `PackagerFieldSpecTest` exercise ISO 8583 field *packaging*; the EMV *crypto* is
dev-simplified and not covered end-to-end. `ArqcValidatorTest` proves the dev derivation is self-consistent
(not a no-op), but it validates the dev IMK path, not production HSM derivation.

---

## 5. ✅ DONE (cont. 54) — Card controls (contactless / CNP / international) are advisory, not enforced

> Closed in Session 125 cont. 54 (plan `docs/plans/2026-11-02-card-controls.md`, defaults D1a + D2a). The three
> switches are stored on `cards` (V15, default true) and checked in `CardAuthorizationService.authorize` right after
> the fraud decision and before any funds call — RC 57. Contactless = DE22 07x/91x, card-not-present = DE22 not
> 02/05/07/80/90/91 (`PosEntryModes`, shared with interchange); international = DE19 (fep-service now forwards it)
> ≠ the card's BIN-range `country_code`, through an ISO 3166 numeric → alpha-3 table (`CountryCodes`), failing
> closed when DE19 is missing; turning it off for a card whose BIN range has no country is `400
> CARD_COUNTRY_UNKNOWN`. New event `CARD.CONTROLS_CHANGED`. Also found: fep-service's 0200 handler never sent DE22,
> MCC or merchant name, so every ATM withdrawal looked card-not-present (fixed). Kept below for history.

**Effort: S–M · Risk: authorization decision path**

### What it is
`PUT /card-api/v1/cards/{id}/controls` only enforces **freeze** (→ card block/unblock). The
`contactless` / `cnp` / `international` toggles are **returned as-is and never enforced**.

### Current state (card-service)
- `openbanking/CardApiController.java:150` — "contactless / CNP / international flags are stored in
  card_limits / product features … **For now these are advisory flags returned as-is**; full
  implementation wires to card product config."

### What's needed
1. Persist the control flags (on `Card` or `card_limits` / product features).
2. Enforce them in `CardAuthorizationService.authorize` — decline CNP when disabled (DE22 entry mode /
   card-not-present), contactless when disabled (DE22 contactless), international when disabled (currency /
   country vs card home), with the right ISO response codes.
3. Fire the existing webhook events on control change.

### Seams / files
`card-service` `CardApiController` (controls endpoint), `CardAuthorizationService.authorize`, `Card` /
`CardLimit` (where flags live).

---

## 6. ✅ DONE (cont. 43) — Backend rate-limit tier is always BASIC (no per-partner tier resolution)

> Closed in Session 125 cont. 43 (with item 16): the backend limiter runs after authentication and keys on
> the verified login — partner org at its organisation's tier (sandbox orgs BASIC), Keycloak `azp`/`sub` at
> BASIC, anonymous per client IP at SANDBOX; `X-Rate-Tier` removed; `forward-headers-strategy: native`.
> The tests also found that partner API keys never authenticated outside dev bypass (lazy organisation in a
> servlet filter) and that the 429 body threw. Kept below for history.

**Effort: S–M · Risk: low**

### What it is
The **backend** `RateLimitFilter` (covering `/api/v1/**` + `/open-banking/v3.1/**`) applies **BASIC**
(100 rpm) to every caller unless an `X-Rate-Tier` header is present — it does not resolve the partner's
actual tier (PRO/ENTERPRISE) from their API key or JWT. (card-service's own filter *does* read
`api_keys.tier`; only the backend filter is behind.)

### Current state (backend)
- `config/RateLimitFilter.java:140` — "Partner Management … will inject a tier header after API key lookup.
  **For now all callers use BASIC.**"

### What's needed
Resolve the tier in the backend filter from the partner API key (`PartnerApiKey.tier`) or the JWT `tier`
claim — the exact request-side resolution `RateLimitEventNotifier` (cont. 9) already does for the orgId can
be reused (JWT claim / `PartnerApiKeys.hash` → key → tier). Then a PRO/ENTERPRISE partner gets its real limit.

### Seams / files
`config/RateLimitFilter.resolveTier`, `config/RateLimitEventNotifier` (reuse the org/key resolution),
`PartnerApiKey.tier`.

---

## 7. CDP file format, bureau transport, and encryption

**Effort: M · Risk: cardholder data leaving the platform — needs the bureau's actual spec before building**

> **Transport hardening (SFTP host-key pinning + HTTPS mTLS) is DONE — Session 125.**
> `SettlementFileTransmitter` now pins the scheme host key (`sftp-known-hosts-path` /
> `-entry`, `StrictHostKeyChecking=yes`) and fails closed when unpinned, and supports
> optional per-scheme mutual TLS via `SettlementTlsClientFactory`. Verified by
> `SettlementFileTransmitterSftpIntegrationTest` (an impostor host key is refused) and
> `SettlementFileTransmitterMtlsTest` (real handshake against a `needClientAuth` server).
> What remains below is the *bureau* side, which was mis-scoped as "Effort: S" alongside it.

### What it is
Card personalization data (CDP) is generated but **never serialised, encrypted, or transmitted**.

### Current state (card-service) — verified Session 125
- **`BureauFileTransport` does not exist.** It is named only in a comment at
  `bureau/BureauService.java:107` ("not implemented in dev stub"). `submitJob` generates a
  `CdpRecord`, stores its hash, sets `productionRequestDate`, and stops. Nothing turns CDP
  into bytes and nothing sends it anywhere — so there is no "before transmission" to encrypt at.
- **`panEncryptedForBureau` is mislabelled.** `CdpGenerator.java:101` sets it to
  `card.getPanEncrypted()`, while the adjacent comment claims "bureau HSM decrypts using shared ZMK".
  ~~It is Jasypt ciphertext under card-service's own key~~ — **corrected 2026-11-16: it is the clear PAN**,
  because `cards.pan_encrypted` was never encrypted (item 2). Nothing transmits it yet (no
  `BureauFileTransport`) and the CDP preview endpoint strips it, but any transport built on this today would
  send raw PANs. Since item 2 PR B (cont. 68) it is card-service's `ENC1:` ciphertext, which a bureau still can't decrypt —
  the key wrapping below is still needed.

### What's needed
1. The bureau's actual CDP file specification (Thales / Idemia / HID each publish their own).
2. CDP serialisation to that format.
3. Real key wrapping — PAN under a **shared ZMK** as the comment claims, or the bureau's public
   key — replacing the current Jasypt-ciphertext passthrough. Fix the misleading comment either way.
4. A `BureauFileTransport` (SFTP, reusing the now-pinned transmitter pattern).

### Why this is gated, not "cleanup"
An encryption scheme invented without the bureau's spec is likely to be rebuilt on onboarding,
and it cannot be meaningfully tested — there is no counterparty to decrypt it. Pick this up
when a named bureau and its spec exist.

---

## 8. Kubernetes deployment — cluster credentials not provisioned

**Effort: M · Risk: needs a cluster decision and a one-time bootstrap. The workflow bugs that
would have blocked it are FIXED (cont. 10) — what remains is infrastructure and credentials.**

> Logged 2026-09-23 (Session 125 cont. 10) at the owner's request, right after images started
> building on main again for the first time since July 2026.

### What it is
`backend-ci.yml` and `card-service-ci.yml` each end in `deploy-staging` and `deploy-production`
jobs that `kubectl apply` the manifests in `infrastructure/k8s/`. **Neither has ever deployed
anything** — no cluster is wired to the repo.

### Current state — verified 2026-09-23
- **Images DO build and push.** First successful main run: `ad374f9`. Both
  `ghcr.io/razormvp/cba-platform/cba-backend` and `…/cba-card-service` are tagged `sha-ad374f9` + `main`.
- **Secrets missing:** `KUBE_CONFIG_PROD`, `KUBE_CONFIG_STAGING`. Each deploy job's first real step
  is `echo "${KUBE_CONFIG}" | base64 -d > /tmp/kubeconfig.yml`, which would write an empty file.
- **Variables missing:** `API_STAGING_URL`, `API_BASE_URL_STAGING`, `KEYCLOAK_URL_STAGING` — the repo
  has **no variables at all**. `API_STAGING_URL` is also the target of the weekly `zap-api-scan` in
  `security-scan.yml`, which therefore has nothing to scan.
- **GitHub environments:** `production` exists; **`staging` does not**. It would be auto-created on
  first use, but without the required-reviewers protection the CLAUDE.md setup checklist calls for.

### ✅ Seven workflow bugs — FIXED (Session 125 cont. 10, before any credentials exist)
The deploy jobs could never have deployed. All four (`backend-ci.yml` / `card-service-ci.yml` ×
staging / production) were rewritten from one template; the reasoning is in the comment block above
the jobs in each workflow.

| # | Bug | Fix |
|---|---|---|
| 1 | **Skip propagation.** `api-doc-check` is PR-only, so it is *skipped* on a push; `deploy-*` had a plain `if`, whose implicit `success()` saw that skip through `docker` and skipped the deploy even though `docker` succeeded (run `35896354660`) | `if: always() && needs.docker.result == 'success' && github.ref == …` |
| 2 | `sed` edited `…/deployment.yaml`, which does not exist | targets `<svc>/<svc>-deployment.yaml` |
| 3 | searched for `cba/<svc>:latest`; the manifest says `ghcr.io/razormvp/cba-platform/cba-<svc>:latest` | regex matches the real `image:` line |
| 4 | wrote the full 40-char SHA; metadata-action pushes the 7-char one (`sha-ad374f9`) | `sha-${GITHUB_SHA::7}` |
| 5 | used mixed-case `github.repository` (`RazorMVP/…`) — not a valid OCI reference | `${GITHUB_REPOSITORY,,}` |
| 6 | (backend) `kubectl apply -f infrastructure/k8s/` is not recursive → applied only `namespace.yaml` | applies **only** `infrastructure/k8s/<svc>/` — deliberately NOT `-R` on the tree, which would push `secrets/` with its `<CHANGE_ME>` placeholders over real cluster secrets |
| 7 | rollout waited on `deployment/cba-<svc>`; the Deployments are named `backend` / `card-service` | `deployment/<svc>` |

**Plus two safety properties the rewrite adds:**
- **The image step fails closed.** After rewriting, it `grep`s for the exact expected image line and
  exits 1 (`refusing to deploy :latest`) if it isn't there — so a future manifest change can never
  make a rollout silently keep `:latest`.
- **A missing cluster no longer turns main red.** Fixing bug 1 means the deploy jobs now actually run
  on every push to main/develop. Each first checks for its `KUBE_CONFIG_*` secret; if it is absent it
  emits a `Deploy skipped` notice and skips the remaining steps, so the job reports green instead of
  failing on an empty kubeconfig.

**Verification:** `actionlint` clean on both workflows. The image-pin step was run in an `ubuntu:24.04`
container (GNU sed + bash, as on the runner) against copies of the real manifests with
`GITHUB_REPOSITORY=RazorMVP/cba-platform`: backend → `ghcr.io/razormvp/cba-platform/cba-backend:sha-ad374f9`,
card-service likewise — **exactly the tags that exist in GHCR** — and a manifest without a matching
line exits 1. **Not verifiable without a cluster:** `kubectl apply` and `rollout status` themselves.
The first real deploy is still the test of those two steps.

### What's needed
1. **Decide the target cluster** (managed EKS/GKE/AKS or other) for staging and production.
2. **Bootstrap the cluster once, by hand** — the deploy jobs deliberately apply only their own service
   directory: `namespace.yaml`, then `secrets/` (via Sealed Secrets or Vault, with every `<CHANGE_ME>`
   replaced — **never real values in git; this repo is public**), `configmaps/`, and the data stores
   (`postgres/`, `redis/`, `keycloak/`).
3. Create each kubeconfig with a **namespace-scoped service account** limited to `cba-platform`, not a
   cluster-admin credential. Add as secrets: `base64 < kubeconfig` → `KUBE_CONFIG_STAGING` / `KUBE_CONFIG_PROD`.
4. Set variables `API_STAGING_URL`, `API_BASE_URL_STAGING`, `KEYCLOAK_URL_STAGING`.
5. Create the `staging` environment and add **required reviewers** to `production` — once the secret is
   set, every push to main deploys to production.
6. Push to `develop` first and confirm `kubectl rollout status` completes and the pods run the
   `sha-<short>` image, not `:latest`.

> **cont. 107 (H.1):** the manifests have now been booted once — in a local kind cluster, all 8 workloads Ready
> under Pod Security "restricted". That first boot found nine Kubernetes-only defects (no `ENCRYPTION_KEY`,
> Keycloak `--optimized` on the stock image, card-service without `REDIS_HOST` and crashing on Kubernetes'
> injected `REDIS_PORT`, `FEP_HOST` naming a Service that doesn't exist, SMTP pointing at MailHog, file-system
> image storage, `:latest` tags, …), all fixed (CLAUDE.md → Kubernetes Deployment Flow). The bootstrap in step 2
> now also needs the `cba-keycloak` image (built by `keycloak-image.yml` on main) and real values for
> `ENCRYPTION_KEY`, `MAIL_*` and `MAIL_HOST`. Images for fep-service and web: built and pushed by their CI since cont. 108 (H.1 PR B).
> **Pin images at bootstrap:** the manifests say `:main` (a moving tag) so a first `kubectl apply` finds an image; for
> Keycloak, fep-service and web — which have no deploy job yet — rewrite each `image:` to its `sha-<7>` tag or
> `@sha256:` digest before applying, as the backend/card-service deploy jobs do (commit security review, cont. 107).

### Seams / files
`.github/workflows/backend-ci.yml` + `card-service-ci.yml` (`deploy-staging`, `deploy-production`),
`infrastructure/k8s/backend/backend-deployment.yaml`, `infrastructure/k8s/card-service/card-service-deployment.yaml`,
repo Settings → Secrets / Variables / Environments.

---

## 9. ✅ DONE (cont. 72) — SonarCloud dropped; the 70% backend coverage rule enforced by JaCoCo instead

> **Resolved 2026-11-17 (Session 125 cont. 72), owner's choice "option 2":** SonarCloud was never set
> up, so it was removed (`sonar` job, `sonar-project.properties`, the `SONAR_*` entries) instead of
> provisioned. The 70% rule already existed as a JaCoCo `check` in `backend/pom.xml` but had **never
> run**: it sits in `verify`, `mvn test` stops before it, and CI's integration run passed
> `-Djacoco.skip=true` (`b7ccb71`). CI now runs it on the full-integration build (unit + integration
> tests) and blocks under the backend gate; the HTML report is the `backend-coverage-report` artifact.
> JaCoCo 0.8.12 → 0.8.15, which instruments Java 25, so the rule runs locally too. Measured at switch-on:
> 82.4% under the rule's excludes (74.3% with none). Not replaced: Sonar's smells/duplication.
> Plan: `docs/plans/2026-11-17-backlog-9-coverage-gate.md`. The text below is the original record.

**Effort: S · Risk: none to the product; the job is already non-blocking**

> Logged 2026-09-23 (Session 125 cont. 10) at the owner's request.

### What it is
`backend-ci.yml`'s `sonar` job fails on every run in ~15 s. It is `continue-on-error: true`, so it
blocks nothing — but it is permanent red noise on every backend PR and main push, and **the 70%
coverage quality gate CLAUDE.md describes is not enforced by anything**.

### Current state — verified 2026-09-23
- **Secret missing:** `SONAR_TOKEN`.
- **Variable missing:** `SONAR_ORG` (passed as `-Dsonar.organization`). Provisioning only the token
  would still fail — **both are required**.
- The job runs `mvn verify sonar:sonar` with project key `cba-platform_backend`; that project must
  exist in SonarCloud under the chosen organisation.

### What's needed
1. Create (or pick) a SonarCloud organisation bound to the `RazorMVP` GitHub account.
2. Create the project with key **`cba-platform_backend`**, or change the key in the workflow to match.
3. Generate a token (SonarCloud → My Account → Security) → repo secret **`SONAR_TOKEN`**.
4. Set repo variable **`SONAR_ORG`** to the organisation slug.
5. Re-run the backend workflow and confirm the job goes green.
6. **Then decide** whether the quality gate should block. With `continue-on-error: true`, even a
   failed gate passes CI — removing it is a policy call.

### Seams / files
`.github/workflows/backend-ci.yml` (`sonar` job), repo Settings → Secrets / Variables.

---

## 10. ✅ DONE (cont. 58) — Custom reports — user-defined SQL needs a sandbox first

> **Done in backlog set 1, PR C.** V66: `reporting` schema of explicit-column views (no PII, secrets or free text) + `cba_reporting` role (NOLOGIN in the migration; LOGIN and password from `REPORTING_DB_PASSWORD` set at startup via pgjdbc `alterUserPassword`; read-only, 30 s timeout, `search_path reporting`). `ReportingDatabase` (private pool, row cap, timeout), `ReportSqlValidator` (JSqlParser 5.4, D5a), bound typed parameters, the 7 core reports rewritten onto the views, `POST /api/v1/reports` (saved disabled) + `/enable` by another ADMIN (D6a), CSV formula neutralising, web create modal and blob export. `ReportSandboxIT` proves the role holds with the parser bypassed. The withdrawn PR #151 code was recovered from the local reflog (`f6bc8db`) — it was never on main. The text below is the original analysis.

**Effort**: M · **Risk**: security — any ADMIN could read the whole database

### What it is
Letting an ADMIN create reports with their own SQL (`POST /api/v1/reports`, the Mifos "stretchy
report" feature). The web had a "New Report" modal for it but the endpoint never existed.

### Current state (cont. 32)
- Built in PR #151, then **withdrawn before merge on security review**. The web modal was removed;
  `POST /api/v1/reports` returns 405 (`ReportApiIT.createIsNotExposed`).
- Report SQL comes **only from Flyway migrations** (the 7 seeded core reports).
- `ReportService.runReport` runs stored SQL through `JdbcTemplate` in a `@Transactional(readOnly = true)`
  transaction, after `validateSelectOnly` — a **keyword filter**, not a sandbox.

### Why it can't just be switched on
- `validateSelectOnly` checks `contains("DELETE ")` etc.: `DELETE` + newline/tab passes, and so does
  a data-modifying CTE (`WITH x AS (DELETE …) SELECT …`). The read-only transaction probably stops
  writes (unverified), but nothing stops reads.
- A clean `SELECT` reads **every table** the app's DB user can: users, API-key and partner-key hashes,
  encrypted webhook secrets, audit log, card PAN ciphertext. `pg_sleep` / huge cross joins tie up the DB.
- ADMIN through the API never had raw table access — this would widen it to "whatever the app user can see".

### What's needed
1. A dedicated **read-only DB role** (e.g. `cba_reporting`) with `SELECT` on an allow-listed
   **reporting schema of views only** (no base tables, no secret/hash/ciphertext columns);
   no `EXECUTE` on server-side functions beyond the safe set; `default_transaction_read_only = on`.
2. A second `DataSource`/`JdbcTemplate` that runs report SQL as that role, with
   `statement_timeout` (e.g. 30 s) and a row cap.
3. Parse instead of keyword-match: one statement only, `SELECT`/`WITH` with no data-modifying CTE
   (a SQL parser such as JSqlParser, or `EXPLAIN` under the role).
4. Run the 7 core reports through the same path (they read base tables today — add views for them).
5. Then reinstate `POST /api/v1/reports` (ADMIN, maker-checker recommended) + the web modal; the
   withdrawn implementation is in PR #151's history (`ReportRequest`, `ReportService.createReport`, `ReportApiIT`).

### Seams / files
`backend/.../report/ReportService.java` (`runReport`, `validateSelectOnly`), `ReportController`,
a new Flyway migration (role + reporting schema + grants — role passwords via secrets, never in git),
`infrastructure/` (docker-compose + k8s secret for the reporting role), `web/.../reports/reports-list.*`.

---

## 11. ✅ DONE (cont. 34) — card-service `/api/v1/internal/**` was unauthenticated and publicly routed

> Closed in Session 125 cont. 34: JWT with realm role FEP_SERVICE (client cba-fep-service) on the internal chain,
> fep-service sends a client_credentials token, ingress blackholes `/api/v1/internal` + `/actuator`, NetworkPolicy
> limits card-service callers, fep-service CI added. Kept below for history.

**Effort**: M · **Risk**: security — PAN de-tokenisation and authorization reachable from the internet

### What it is
card-service `SecurityConfig.internalChain` (`@Order(1)`, `/api/v1/internal/**`) is `permitAll`, commented
"network-isolation is the guard". fep-service's `CardServiceClient` calls it with no credential
(`/authorize`, `/advise`, `/detokenize`, `/reverse`). But `infrastructure/k8s/card-service/card-service-ingress.yaml`
routes `/` to card-service and there is **no NetworkPolicy** under `infrastructure/k8s` — so the isolation
doesn't exist. Found in cont. 33's exploration.

### What's needed
1. Authenticate fep-service → card-service: Keycloak client_credentials (same pattern as the backend's
   `cba-backend-service`/`CARD_READER`, cont. 33) with a dedicated role, or mTLS.
2. Ingress: exclude `/api/v1/internal/**` (and `/actuator/**` beyond health) from the public ingress.
3. NetworkPolicy: only fep-service pods may reach card-service on the internal paths.
4. Tests: an IT that an unauthenticated `/api/v1/internal/detokenize` is refused.

---

## 12. ✅ DONE (cont. 35) — card-service → backend calls: no token, and the endpoints didn't exist

> Closed in Session 125 cont. 35: client `cba-card-service` (role CARD_SERVICE) token on a backend-only
> `backendRestTemplate` (settlement split onto its own client); backend `GET /api/v1/accounts/{id}/balance`;
> DE4 minor units converted and currency checked (they were compared raw: a ×100 error); credit cards decline
> RC 57 until item 14. Kept below for history.

**Effort**: M · **Risk**: card debit/credit authorization balance checks always fail (fail-safe decline path)

`card-service` `RestClientConfig.backendRestTemplate` is a bare `RestTemplate` (no token), and
`CardAuthorizationService` calls `GET {backend}/api/v1/accounts/{id}/balance` and
`/api/v1/loans/{id}/credit-availability` — neither exists in the backend. Needs: the two backend endpoints
(service-role only), a card-service service account (client_credentials), and an IT across both.

---

## 13. ✅ DONE (cont. 55) — Open Banking AISP for TPP (`API_CLIENT`) tokens: customer from the consent

> **Resolved Session 125 cont. 55** (plan `docs/plans/2026-11-03-open-banking-consent-binding.md`). Worse than
> described: TPP calls were a 500 (the controller read a JWT an API key doesn't have), and consents were bound
> to nothing — any TPP could create one in another's name, read or revoke any consent, any customer could
> authorise any consent, and PISP/CBPII never checked the account belonged to the consent's customer. Now every
> TPP call goes through `ConsentService.requireUsableConsent`; AISP names the consent in `x-consent-id`.

**Effort**: M · **Risk**: TPPs see no accounts

`AccountInfoController.resolveCustomerId` takes a TPP token's `sub` as the customer id (CUSTOMER tokens were
fixed in cont. 33 via `customers.keycloak_id`). A TPP's `sub` is its own service account; the customer must come
from the authorised consent (`ConsentService`, consent id header), with the consent's scopes enforced per endpoint.

---

## 14. Credit cards: a revolving credit line in the backend

**Effort**: L · **Risk**: accounting — needs the IFRS 9 / CBN check before any recommendation

Credit-card authorizations decline **RC 57**, because the backend has no credit line. Loans are single-disbursement
amortising term loans (no credit limit, no draws). What's needed:
- a credit-line model (limit, drawn balance, draws and repayments);
- GL for draws (a credit-card draw is a loan disbursement);
- ECL on the **undrawn** commitment (IFRS 9 §2.1(g), §5.5.20, B5.5.31);
- the backend endpoint `GET /api/v1/loans/{id}/credit-availability` (or equivalent) with role `CARD_SERVICE`;
- the card-service credit branch.

---

## 15. Card settlement posts nothing to the GL (approvals now reserve funds — cont. 35) — 15a ✅ DONE (cont. 45); 15b ✅ DONE (cont. 46); 15c ✅ DONE (cont. 62); 15c wallet limits ✅ DONE (cont. 66), load fees won't do (D5a); 15d tolerance ✅ DONE (cont. 61); 15d partial refunds ✅ DONE (cont. 63); 15d cross-border/currency fees ✅ DONE (cont. 64); 15d reconciliation views ✅ DONE (cont. 65); the rest of 15d open

> **15a done in cont. 45** (plan `docs/plans/2026-10-22-backlog-15a-card-clearing-gl.md`; decisions "1a 2a 3a 4a" in memory
> `project_gl_posting_decisions`): approvals fill the settlement batch; batch close clears each debit purchase via backend
> `…/card-holds/{ref}/capture` (DR deposit / CR new GL 2300 Card Scheme Settlement Payable — IFRS 9 §3.3.1, IAS 32 §11);
> 0200 debits at once (`…/card-debits`); release of a completed debit refunds; late presentment never force-posted;
> CoB `holdExpiryJob` sweeps expired holds. Still open:
> - **15b ✅ done in cont. 46** (plan `docs/plans/2026-10-23-backlog-15b-card-interchange-settlement.md`; decisions
>   "1a 2a 3a 4a 5a" in memory `project_gl_posting_decisions`): interchange in the issuer direction (earned on a purchase
>   → GL 4005, paid on ATM cash → 5007) and scheme fees (→ 5006) post gross in the capture's / card-debit's journal
>   (IFRS 15 B35, B37; IAS 1 §32); refunds reverse them pro rata; 2300 is one net payable per scheme (IAS 32 §42);
>   operations record each scheme's settlement report and an exact match posts the cash leg DR 2300 / CR 1003
>   (`POST /api/v1/card-settlements`, card-service `…/cards/settlement/scheme-reports`), batch → SETTLED. Engine fixes:
>   issuer direction, DE22 channel codes, fixed fees in major units of the row's currency, ASSESSMENT + NETWORK only,
>   `UNIONPAY` canonical (V13).
> - **15c ✅ done in cont. 62** (backlog set 2 PR B; plan `docs/plans/2026-11-09-backlog-set-2.md`, D5a + D6a): wallets are
>   loaded from / unloaded to the cardholder's backend account (DR deposit / CR new GL 2500 Prepaid Card Liabilities, or the
>   reverse; CBN stored-value guidelines, IAS 32 §11, IFRS 9 §4.2.1); prepaid spend clears at batch close DR 2500 / CR 2300 with
>   interchange and fees and enters the scheme reports; refunds pro rata; expired items give the wallet back; PREPAID opening
>   scope. Not built: breakage (IFRS 15 §5(c): out of scope for an IFRS 9 liability).
>   - **Wallet limits ✅ done in cont. 66** (backlog set 3 PR D, decision D4a): loads are refused above the maximum balance
>     (`WALLET_BALANCE_LIMIT`: balance + pending loads + this load) or the daily load (`DAILY_LOAD_LIMIT`: today's pending or
>     completed loads, `Africa/Lagos` day), under a per-card advisory lock. Defaults per wallet currency in
>     `card.prepaid.limits` — **NGN 250,000 / 50,000 a day**, the CBN stored-value limits (*Revised Guidelines on Stored
>     Value/Prepaid Card Issuance and Operations*, 2012, §4.2/§4.3), which bind prepaid cards until full KYC (§5.2); other
>     currencies unlimited (§5.1). A card product overrides both (`max_wallet_balance`, `daily_wallet_load`, V22) — for a
>     full-KYC product. Money coming back (reversals, refunds, expired items, refused unloads) is never limited (§3.7). A KYC
>     tier on the customer (to lift the NGN cap per customer rather than per product) is not built.
>   - **Load fees — won't do (decision D5a, cont. 66):** CBN *Guide to Charges by Banks, Other Financial and Non-Bank
>     Financial Institutions* (effective 1 Jan 2020) §10.6.4 "Prepaid Card Loading/Unloading — **No charge**"; any charge not
>     in the Guide needs CBN's prior written approval (Preface). **Re-check against the final 2026 revised Guide** (exposure
>     draft April 2026, reported effective 1 May 2026; its prepaid row wasn't found) before revisiting.
> - **15d — clearing-file intake and what 15b left out.** Clearing still presents at the authorized amount: a scheme
>   clearing-file intake (amount differences, incremental presentments, presentment-driven refunds). ~~Cross-border and
>   international-service fees need the merchant's country (DE19/DE43).~~ **✅ Fees done (cont. 64, backlog set 3 PR B,
>   decision D2a):** `CROSS_BORDER` scheme fees apply when DE19 (stored as `authorization_log.acquiring_country`, V20)
>   isn't the card's BIN-range country (one rule, `auth.CardCountry`, shared with the international control);
>   `INTERNATIONAL_SERVICE` when DE49 isn't the card currency (DE51). Both are inside `schemeFeeAmount` (DR 5006 /
>   CR 2300 — no backend change), split on the settlement item (`cross_border_fee`, `currency_fee`, minor units); not
>   passed to the cardholder. Country unknown (no DE19, unknown code, BIN range without a country, or logged before V20)
>   → no cross-border fee, item flagged `country_unknown` (listed by the reconciliation view, cont. 65). ~~Scheme reports must match to the cent — a
>   configurable tolerance (and a suspense for small differences) needs its own accounting decision.~~ **✅ Tolerance
>   done (cont. 61, backlog set 2 PR C, decision D7a):** card-service sends reported + expected; the backend records a
>   difference within `app.cards.settlement.difference-tolerance` (per currency, default 0) — 2300 at the expected net,
>   1003 at the reported net, the rest to new GL 1004 Card Settlement Differences (IAS 1 §32; IFRS 9 §3.1.1, cleared by
>   manual journal, §5.4.4 write-off) — and refuses above it (`DIFFERENCE_OVER_TOLERANCE`). The rest of 15d stays
>   open: clearing-file intake and the items below. ~~A captured debit is
>   refunded only once on the backend, so a second partial reversal of the same cleared purchase is refused
>   (`ALREADY_REFUNDED`).~~ **✅ Partial refunds done (cont. 63, backlog set 3 PR A, decision D1a; plan
>   `docs/plans/2026-11-13-backlog-set-3.md`):** any number of refunds of a captured debit (backend V70
>   `card_hold_refunds`) or a cleared prepaid purchase (its REFUND movements) up to the captured / cleared amount, each
>   keyed by card-service's reversal reference (same key = repeat); interchange and fees reverse cumulatively, so the
>   shares add up exactly once fully refunded; the hold stays CAPTURED until fully refunded; each refund is its own
>   card-service `settlement_refunds` row (V19) counted on its own day's scheme report; a reversal finds its original by
>   DE90's STAN. Partial refunds of cleared debits made before V13 (15a) aren't in card-service's settlement
>   items — reconcile by hand. ~~Also a reconciliation view for declined authorizations whose compensating release couldn't
>   reach the backend (`authorization_log` rows with RC 91 and a `hold_reference`), and for items left `CLEARING` by a
>   close that died.~~ **✅ Reconciliation views done (cont. 65, backlog set 3 PR C, decision D3a):**
>   `GET /api/v1/cards/settlement/reconciliation` (ADMIN, optional `from`/`to`) lists unresolved holds (RC 91 + reference,
>   not resolved), items `CLEARING` on an earlier date (`claimedSince` = V21 `settlement_items.claimed_at`) and items
>   flagged `country_unknown`; `POST …/reconciliation/holds/{authorizationId}/release` retries the backend release with the
>   original amount and stamps `hold_resolved_at/by` + `hold_resolution` (RELEASED / REFUNDED / NOT_FOUND_TOMBSTONED /
>   ALREADY_INACTIVE) — 503 when unreachable, 409 on a refusal, nothing stamped. Web: Settlement → Reconciliation tab.
> - **15c — prepaid.** Wallets have no funding path (only seed data) and no GL; CBN treats prepaid balances as deposit
>   liabilities of the issuer (Guidelines on Stored Value/Prepaid Card Issuance). Needs a load path and a liability
>   account before wallet spend can post.
> Original description below.

**Effort**: L · **Risk**: money — double-spend window; card spend never reaches the ledger

- ~~**No holds.**~~ **Done in cont. 35** (#154, after the commit security review): approvals reserve funds. Debit
  approvals place an atomic backend hold (`POST /api/v1/accounts/{id}/card-holds`, idempotent, 7-day expiry); prepaid
  approvals decrement the wallet under a lock; reversals give them back. **Still open:**
  - completing an approval at clearing (convert the hold into a debit);
  - completing 0200 (ATM cash, auth-and-capture), whose hold today just lapses;
  - a status sweep for expired holds (they already stop counting, but stay ACTIVE in the table).
- **No GL posting.** Settlement (`SettlementService`, scheme files) moves no backend money and posts no journal.
  That breaks the rule that every money movement posts a balanced GL journal.
- **Needs:**
  - a hold on approval (`AccountService.placeHold` via a CARD_SERVICE endpoint), released on reversal or expiry;
  - debit plus GL at clearing (card settlement clearing account vs customer account; interchange income);
  - the accounting treatment checked against IFRS/CBN first.

---

## 16. ✅ DONE (cont. 43) — Backend rate limiter takes the tier from an unverified header

> Closed in Session 125 cont. 43 (with item 6): the backend limiter runs after authentication and keys on
> the verified login — partner org at its organisation's tier (sandbox orgs BASIC), Keycloak `azp`/`sub` at
> BASIC, anonymous per client IP at SANDBOX; `X-Rate-Tier` removed; `forward-headers-strategy: native`.
> The tests also found that partner API keys never authenticated outside dev bypass (lazy organisation in a
> servlet filter) and that the 429 body threw. Kept below for history.

**Effort**: S · **Risk**: security — anyone can claim a higher limit

`backend/.../config/RateLimitFilter.java` resolves the tier from the client-supplied `X-Rate-Tier` header (and the
identity from an unverified JWT parse). Any caller can send `X-Rate-Tier: ENTERPRISE`. The tier should come from
server-side data (the partner's tier, or a role).

---

## 18. ✅ DONE (cont. 39) — Partner portal: React Router 6 → 7 (open-redirect advisory)

> Closed in Session 125 cont. 39: `react-router` 7.18.4 replaces `react-router-dom` 6.30.6; imports moved to
> `react-router` / `react-router/dom`; 78/78 tests, build, browser check; `npm audit` 0. Dependabot #163 and
> #164 close on merge. Kept below for history.

**Effort**: M · **Risk**: moderate — a same-origin redirect with a path `*` can leave the portal (GHSA in `@remix-run/router` 1.3.0–1.23.2 / `react-router` 6.0.0–7.17.0)

Every 6.x release is inside the advisory range; the fix ships only in React Router 7.18+. `partner-portal` is on `react-router-dom` 6.30.6 (cont. 37). Migrate to v7 (`react-router` package, future flags first), rerun the 78 tests, then close the two Dependabot alerts.

---

## 17. ✅ DONE (cont. 57) — Card authorizations in a foreign currency (DE6 cardholder billing amount)

> **Done in backlog set 1, PR B.** fep-service forwards DE6/DE51/DE10 (authorize, 0200, reversal); card-service moves the card's money in DE6/DE51 when sent — hold, 0200 debit, wallet, interchange quote, settlement item, reversal (DE6, or DE4 pro-rated onto the original's DE6) — and keeps DE4/DE49 as the merchant's transaction (V16 `authorization_log.billing_*`). DE6 without DE51 or the reverse → RC 30. Decision D4a: the scheme settles in the billing currency; the settlement currency (DE5/DE50) stays with 15d. DE6 is accepted only with DE10 and within 1% of DE4 × DE10. The fraud amount limit checks both amounts. The text below is the original finding.

**Effort**: M · **Risk**: cross-currency card spend declines

A transaction whose DE49 currency differs from the account's declines **RC 57** (no FX on the authorization path).
Schemes send the converted amount in DE6 (cardholder billing) with DE51 (its currency). fep-service and card-service
should authorize on DE6/DE51 when present.

---

## 19. Partner portal has no reachable API — same-origin `/api` path ✅ DONE (cont. 71); the live Vercel portal still waits on item 8

**Effort**: S once a backend URL exists (blocked on item 8) · **Risk**: the live partner portal can't log anyone in

> **cont. 71 (2026-11-17), user: "Can #19 be done now?"** — everything that needs no public backend is done (pick-up
> steps 3–4 below, step 4 resolved without failing the build): the portal calls the relative `/api/v1`
> (`VITE_API_URL || '/api/v1'`, the variable stays as an optional override); the Docker image's nginx forwards
> `/api/` to `API_UPSTREAM` (default `http://backend:8080`, `nginx.conf.template` filled in by the image's envsubst);
> `npm run dev` proxies `/api` to `localhost:8080`; CSP `connect-src 'self'`. The bundle no longer calls
> `sandbox.nubbank.com` (the Sandbox page still shows it in curl examples and Swagger links — the planned public host).
> **cont. 73 (2026-12-05):** run end to end locally (compose `--profile app`, images built for arm64, every port bound
> to `127.0.0.1` by a local-only `docker-compose.override.yml`). That found a backend bug the Vercel portal had hidden:
> **every partner call after login was 401** (Spring's resource server rejected the partner's HMAC token after
> `PartnerJwtFilter` had accepted it) — fixed with `SecurityConfig.partnerAwareBearerTokenResolver` + `PartnerPortalAuthIT`.
> The portal now works end to end on `localhost:3000`; going live still needs the rewrite below.
> **Left (needs item 8):** choose the public API host, add the Vercel rewrite
> `{ "source": "/api/(.*)", "destination": "https://<host>/api/$1" }` before the SPA rule in `partner-portal/vercel.json`,
> redeploy, log in on the live portal; fix the Sandbox page and `docs-site/docs/sdks-tools.md` if the host isn't
> `sandbox.nubbank.com`. Runbook: `docs/integration-runbook.md` → "Partner portal → backend". The text below is the
> original (cont. 42) analysis.

`partner-portal/src/app/api/apiClient.ts` uses `import.meta.env.VITE_API_URL ?? 'https://sandbox.nubbank.com/api/v1'`.
Vite inlines `VITE_*` **at build time**, and nothing sets it:

- **Vercel (production):** confirmed from the live bundle in cont. 41 — it compiles to
  `baseURL:"https://sandbox.nubbank.com/api/v1"` (the `??` folded to the fallback, so the variable was undefined when
  `vercel build` ran). `sandbox.nubbank.com` has **no DNS record** (checked 2026-10-19), so every portal API call —
  login, registration, keys, webhooks, usage — fails. The Dashboard crash this caused is fixed (#184); the calls still fail.
- **Docker image / compose `--profile app`:** the image is built from CI's `dist/` (no `VITE_API_URL`), and
  `partner-portal/nginx.conf` has no `/api` proxy, so the local stack's portal also calls the dead host, not the local backend.
- **Docs:** `docs-site/docs/sdks-tools.md` gives `sandbox.nubbank.com` as the sandbox host (curl, Swagger, OpenAPI links).
  It was a planned domain that was never provisioned.

**Why it's blocked:** there's no publicly reachable backend to point at until a deployment exists (item 8). Vercel
can't reach a laptop's `localhost:8080`.

**Pick-up:**
1. Decide the public API host (e.g. provision `sandbox.nubbank.com` → the backend's ingress, which keeps the docs
   correct; or a different host and update the docs). The backend's CORS already allows `*.vercel.app`.
2. Set `VITE_API_URL` (`https://<host>/api/v1`) in the Vercel project `partner-portal`, Production **and** Preview; redeploy.
3. Docker: either pass `VITE_API_URL` to the CI `npm run build` that produces the image's `dist/`, or (better, one
   image for every environment) make the portal call the relative `/api/v1` and add an nginx `location /api/` proxy
   to the backend — the compose stack then works with no build-time URL.
4. Consider failing the build when `VITE_API_URL` is unset in production, instead of silently falling back to a host
   that may not exist.
5. Verify from the live bundle (as in cont. 41) and with a real login.

## 20. ✅ DONE (cont. 44) — card-service rate limiter: identity from unverified input

> **Fixed in cont. 44** (plan `docs/plans/2026-10-21-backlog-20-card-rate-limit.md`): the limiter runs before
> `AuthorizationFilter` on chains 2 and 3 and buckets on the verified caller — API key → `key:<id>` at
> `api_keys.tier`, Keycloak → `jwt:<azp>:<sub>` BASIC, anonymous (incl. an unknown key) → `ip:<getRemoteAddr()>`
> SANDBOX; `server.forward-headers-strategy: native`; `OPTIONS` skipped. The 429 body (`Map.of` with a null) threw,
> as in the backend; it now uses `ApiResponse.error`. Original description below.

**Effort**: S–M · **Risk**: security — the `/card-api/v1/**` limit can be bypassed, or turned against another caller

Same class as backend item 16 (fixed in cont. 43), but card-service already reads the **tier** from the database
(`api_keys.tier`). The **identity** is the problem — `card-service/.../config/RateLimitFilter.checkLimit` runs before
authentication (`SecurityConfig` adds it before `UsernamePasswordAuthenticationFilter`, chains 2 and 3):

- **Bearer:** the bucket is the `sub` from an unverified JWT parse (`extractJwtSub`). A forged token with a new `sub`
  per request gets a fresh bucket; a victim's `sub` drains theirs.
- **ApiKey:** the bucket is the SHA-256 of whatever key was sent, valid or not. A random key per request gets a fresh
  bucket.
- **IP:** `resolveIp` trusts the first `X-Forwarded-For` value from anyone.

**Fix (mirror the backend):** run the limiter after authentication (before `AuthorizationFilter`) and key it on the
verified principal (API key id / JWT `azp`/`sub`), anonymous on `request.getRemoteAddr()` with
`server.forward-headers-strategy: native`; skip `OPTIONS`; integration test with a forged token and a random key.

---

## 21. ✅ DONE (cont. 53) — Card scheme settlement files: amounts, late batches and the issuer side

**Resolved** (plan `docs/plans/2026-11-02-scheme-settlement-files.md`, decision D1a):
- Every exporter writes whole minor units through `SettlementAmounts`. A fractional or over-wide amount, or a record with no currency, fails the file instead of being written. There are no `840`/`566`/`156` defaults.
- Records take interchange, fee and net from `settlement_items` (minor units), not `interchange_log`.
- No transaction spans an attempt and nothing sleeps:
  - inserting the PENDING row claims the file (V14 unique index on live rows);
  - a failed send goes back to PENDING with `next_retry_at`, picked up by a scheduled poller;
  - a send stuck in SENDING past its lease becomes FAILED and is never resent automatically.
- The nightly run covers CLOSED/SETTLED batches from the last `lookback-days` under their own date. A manual export refuses OPEN batches and other dates.
- **Issuer side:** `card.settlement.export.role` defaults to `ISSUER`, under which nothing is exported (`409 PRESENTMENT_REQUIRES_ACQUIRER_ROLE`). What an issuer *does* send is item 22.

Original finding, kept for the record. Found while building 15b (cont. 46); not changed there:
- **Amounts ×10⁴.** `VisaBase2Exporter`, `MastercardIpmExporter` and `UnionPayCupsExporter` write
  `grossAmount().toPlainString().replace(".", "")`. Amounts read from `NUMERIC(19,4)` carry four decimals, so 25.00 is
  written as `250000`, not `2500`. The tests build amounts with `BigDecimal.valueOf(long)` (scale 0), so they don't see it.
- **Late batches.** The nightly export takes only CLOSED batches whose `settlement_date` is today; a batch that closes a
  day late (backend unreachable at the first close) is never exported automatically.
- **`Thread.sleep` in a transaction.** `exportBatch` is `@Transactional` and sleeps between retries (300 s default),
  holding a connection.
- **Issuer vs acquirer.** The files are acquirer presentment formats keyed on `acquirer-bin`; as issuer the bank
  receives clearing files (15d) rather than presenting them. Decide what, if anything, the issuer sends.
- `interchange_log` rows before V13 are the acquirer view in DE4 minor units; from V13 the issuer view in major units —
  the export SQL reads `net_settlement_amount` (no exporter uses it yet).

---

## 22. Issuer outbound scheme files: chargebacks, retrieval requests, fee collections

**Effort**: L · **Risk**: money (chargebacks recover disputed funds) · **Blocked on**: the schemes' clearing specs, like item 7

### What it is
An issuer doesn't present transactions: it receives the acquirers' clearing records (incoming, item 15d). It sends the scheme:
- **chargebacks**: Visa BASE II chargeback records, Mastercard IPM 1442;
- **retrieval requests**: Mastercard 1644, function 603;
- **fee collections**: Mastercard 1740, Visa fee collection.

The schemes' rules: Visa Core Rules (the Acquirer submits clearing records; the Issuer may charge back); Mastercard *IPM Clearing Formats* and *Chargeback Guide*.

### Current state (cont. 53)
- The dispute module tracks chargebacks through their states and deadlines (`DisputeService`: retrieval → chargeback → representment → pre-arbitration). No file or message reaches a scheme.
- The 5 settlement exporters write acquirer presentments and are off under `card.settlement.export.role=ISSUER` (item 21).
- The transport layer is reusable as it is: `SettlementFileTransmitter` (SFTP with pinned host keys, HTTPS with optional mTLS), plus the claim/retry/lease pattern in `SettlementFileExportService`.

### What's needed
1. Each scheme's chargeback / retrieval / fee-collection record layout (spec documents, as for item 7).
2. An outbound queue fed by `DisputeService` state changes, one record per chargeback. Its amounts are minor units through `SettlementAmounts`.
3. Chargeback GL: a chargeback raised moves the disputed amount from the customer's provisional credit (if given) to a receivable from the scheme; representment and arbitration reverse or settle it. Check IFRS 9 / CBN treatment and cite it before designing.
4. Incoming side: chargeback responses and representments arrive in the clearing files (15d).

---

## Roadmap-level items (tracked elsewhere — listed here for completeness)

- **Mobile — Flutter Phase 3**: not started; the `mobile/` dir is empty. Backend is ready (push registry,
  `/api/v1/self/*`, `cba-mobile` Keycloak client). Full status in **CLAUDE.md → "Mobile Frontend … NOT YET BUILT"**.
- **External-integration go-live** (credential/vendor-gated): HSM (Thales payShield), card-scheme ISO 8583
  network links + certification, 3-D Secure Directory Server registration, card personalization bureau,
  settlement SFTP/HTTPS credentials, and the real per-vendor adapters for SMS / credit-bureau / external-payment
  / push. All catalogued with env vars + go-live steps in **`docs/integration-runbook.md`**.

---

## Cross-references
- Event mechanism + already-wired events: see **CLAUDE.md → Partner Module → "Partner/BaaS Hardening"**.
- External-integration credential/go-live steps: `docs/integration-runbook.md`.
- Full partner webhook event catalogue (17 events): CLAUDE.md Partner Module.

---

## 23. ✅ DONE (cont. 56) — Web Open Banking admin screen calls endpoints that don't exist

> **Done in backlog set 1, PR A** (with the TPP registry screen, decision D7b). Staff endpoints `GET /api/v1/open-banking/consents`, `GET …/{consentId}`, `POST …/{consentId}/revoke {reason}` (ADMIN, TELLER); the web consents screens use them. The TPP registry (`/admin/open-banking`, which called a non-existent `/openbanking/tpp`) now lists partner organisations with approve/reject and new `POST /api/v1/partners/{id}/suspend|reactivate`; suspension is enforced by both partner auth filters (it existed as a status but blocked nothing). The text below is the original finding.

**Effort**: S–M · **Risk**: the screen has never worked

`web/src/app/features/open-banking/open-banking.service.ts` lists consents with `GET /open-banking/v3.1/consents`
(no such endpoint) and authorises/revokes with `?command=authorise|revoke` (the endpoints are
`PUT …/consents/{id}/authorise` and `DELETE …/consents/{id}`). `/open-banking/**` also admits only CUSTOMER and
API_CLIENT, so a staff (ADMIN) screen can't reach it at all. A staff view needs its own endpoint under
`/api/v1/` (list by customer / TPP, revoke on a customer's behalf); authorising stays the customer's own step.
Found in cont. 55; not changed there.

---

## 24. ✅ DONE (cont. 56) — PISP consents carry no instructed amount or creditor

> **Done in backlog set 1, PR A.** A payment consent is `["payments"]` alone (D1a) with `initiation {instructedAmount, currency, creditorAccountId, debtorAccountId?, reference?}`; the payment must match it and consumes the consent under a row lock (status `CONSUMED`); the same payment again returns the original (200). V65. The text below is the original finding.

**Effort**: M · **Risk**: an authorised `payments` consent allows any payment from the customer's accounts

UK OB has a domestic-payment consent per payment (`InstructedAmount`, `CreditorAccount`); ours is a scope string.
Since cont. 55 the payment must come from the consent customer's account, but its amount and destination are
whatever the TPP sends, and the consent is reusable until revoked or expired. Needs the consent to store the
initiation (amount, currency, creditor), the payment to match it, and the consent to be used once.

---

## 25. Term deposits on the deposit-account engine (GL posting PR 3) — ✅ DONE (3a–3f, cont. 132–139)

**Effort**: L · **Risk**: money path — a term deposit's cash, interest, maturity and pre-closure must post balanced journals

**Decision (user, 2026-12-19, plan `docs/plans/2026-12-19-z1-z2-bank-day-a2-c4.md` D3a):** the bank's term deposit is
an `accounts` row of `account_type FIXED_DEPOSIT` on a deposit product — the engine that already has the balance,
deposits/withdrawals, holds, lock-in, daily interest accrual, GL posting, statements, teller cash, Open Banking and
screens. The term lives beside it, as in Apache Fineract (`FixedDepositAccount extends SavingsAccount`,
`@DiscriminatorValue("200")`; term and pre-closure in `m_deposit_account_term_and_preclosure`, keyed by
`savings_account_id`). Term deposits stay a product of their own — only the engine and storage are shared.
IFRS 9 §4.2.1: both are financial liabilities at amortised cost; CBN returns report time deposits apart from savings,
which is a product → GL mapping (a time-deposit liability account), not a second engine.

### Current state (after A.2)
- `fixed_deposit_accounts` / `recurring_deposit_accounts` (the separate module) take **no new applications**:
  `POST` → `410 OPEN_AS_FIXED_DEPOSIT_ACCOUNT` / `410 RECURRING_DEPOSIT_NOT_AVAILABLE`. Rows A.1 stored can still be
  listed, read, approved and rejected; `activate|mature|prematureClose` are `501 NOT_BUILT_YET` (A.1, D1a).
- `accounts` `FIXED_DEPOSIT` (`001-FXD-`) works as a deposit account but has **no term, maturity date, maturity
  instruction or pre-closure**, so it never matures.
- The module's product endpoints and the two web product screens (Fixed / Recurring Deposits under Products) remain;
  their term fields are the input PR 3 moves to deposit products.

### What's needed
1. A term side table on FIXED_DEPOSIT accounts (term, term type, maturity date, maturity instruction, pre-closure
   penalty), and its fields on FIXED_DEPOSIT deposit products; opening checks the term against the product
   (`deposit.AccountApplicationRules.requireTermWithin` / `requireAmountWithin` — kept for this).
2. Maturity in CoB: on the maturity date credit the interest and apply the maturity instruction (hold / transfer to
   savings / renew), each with its journal.
3. Pre-closure: the penalty **reduces the interest rate**, never the principal (the old module's "penalty" took a % of
   the deposit — removed in A.1).
4. A `RECURRING_DEPOSIT` account type with its instalment schedule.
5. A time-deposit liability GL (separate from 2001 Customer Deposits) mapped by product, for CBN returns.
6. Migrate any `fixed_deposit_accounts` / `recurring_deposit_accounts` rows (none in production), then drop the module,
   its endpoints and the two product screens.

### Progress (plan `docs/plans/2026-12-21-gl-pr3-term-deposits.md`, six PRs)
- **3a (cont. 132):** items 1 and 5 — term side table, product terms, funded activation, lock, nightly accrual to
  GL 2003, time deposits on GL 2002, GL 2600 for WHT; transfers now respect lock-in.
- **3b (cont. 134):** item 2 — nightly `termDepositMaturityJob`: interest paid (DR 2003), withholding tax at
  `withholding-tax-on-deposit-interest` (10 %, CR 2600; per-customer exemption), the four instructions, renewal at
  the product's rate; an instruction that can't be carried out falls back to HOLD; instruction changeable up to the
  day before maturity.
- **3c (cont. 135):** item 3 — pre-closure at the penal rate (booked − product reduction, floored at 0), over-accrual
  reversed to 5002 (IFRS 9 B5.4.6), principal in full, quote endpoint; `closed_on` / `paid_rate` on the term.
- **3d (cont. 136):** the screens — deposit product Term section (it had cleared an FD product's term rules on every
  web edit), term fields on New Account, funding choice at activation (own account or till), the account's Term card,
  Change instruction and Close early (quote first) dialogs; deposit/withdraw/close hidden while the term runs.
- **3e (cont. 137):** item 4 — `RECURRING_DEPOSIT` account and product type (instalment range + frequency); the first
  instalment at activation, then `?command=payInstalment`, a counter deposit or a transfer (standing orders), no more
  than the schedule; missed instalments derived, never stored; interest on each payment from the day it arrived
  (`term_deposit_contributions`, V81); HOLD / TRANSFER_TO_SAVINGS only; a payment into a running term deposit can't
  be reversed. Screens follow in 3e-2.
- **3e-2 (cont. 138):** the recurring-deposit screens — product frequency + instalment range, instalment amount at
  opening, the Term card's instalment summary, a Schedule tab with missed instalments, a Pay instalment dialog.
- **3f (cont. 139):** item 6 — the old module is removed: its 4 controllers, services and entities (paths now 404),
  `ReferenceKind.FIXED_DEPOSIT/RECURRING_DEPOSIT`, the FD/RD ownership checks, the two web product screens; V82 drops its
  5 tables and 2 sequences only when empty (none were seeded; no production rows), so no migration of rows was needed.
- Raised, not in PR 3: WHT on savings interest, periodic interest payout, rate charts (plan "Raised, not in PR 3"); **all four now planned in `docs/plans/2026-12-21-deposit-open-items.md` — WHT on savings interest built in PR W (cont. 141)**;
  instalment reminders (3e plan). The partner-docs Postman copy had drifted since #228 — 3f removed only the FD/RD
  requests there; a full re-sync is its own change.

## 26. card-service BaaS API keys have no tenant: every key reads every card, every event goes to every webhook

**Found:** wave 3c PR 0 (cont. 165), while fixing the webhook secret leak.

- **What:** a card-service API key (`Authorization: ApiKey cba_…`, issued by bank staff at `/card-api/v1/api-keys`) is not tied to any client, programme or BIN range.
  - With `ROLE_API_KEY` it can list every card (`GET /card-api/v1/cards`), read every card's authorizations and analytics, and issue cards for any customer.
  - `WebhookService.publishEvent` fans out every event (every authorization of every card) to every active webhook, whoever registered it.
- **Fixed in 3c-0:** only the webhooks themselves. The secret is never returned after registration, and a key sees and deletes only its own webhooks.
- **Why it matters:** today every key holder is a trusted integration of the bank. Once a second programme manager or fintech gets a key (BaaS), one client reads another's cardholders. That is a PCI DSS 4.0 §7.2 need-to-know failure and an NDPA 2023 s.24 data-minimisation one.
- **Pick-up:**
  - a `card_programmes` table (client, BIN ranges or card products);
  - `api_keys.programme_id`;
  - every `/card-api/v1` read filtered by the key's programme (cards, authorizations, analytics, issue);
  - webhooks receive only their programme's events;
  - ADMIN unchanged.
  - Same shape as the backend's partner org scoping (cont. 55: consent bound to the partner org, `PartnerSecurity.requireOrgAccess`).
- **Effort:** M · **Risk:** a key in use today loses access to cards outside its programme, so programmes must be assigned before switching it on.

