# Restyle wave 3c — GL, cards, reports, treasury (fix the contracts first, then convert)

> **Status:** approved 2026-12-24 (user: "plan wave 3c"; decisions taken as recommended, 3c-D1a–D7a). **3c-0 (webhook secret) merged** (#425, `64a7962`). **3c-1a (accounting contracts) merged** (#426, `13a0597`). **3c-1b (accounting restyle) merged** (#427, `8f2ef82`). **3c-2a (liquidity contracts, found while starting 3c-2) merged** (#428, `500ab4f`). **3c-2b (treasury restyle) in review.** Parent: `docs/plans/2026-12-16-restyle-phase-3-screens.md` (wave 3c row, ≈ 4–5 wk; rules 1–8; D1a money screens skin only, D2a every screen in the suite before it is touched, D3a cut-over after 3d).
> Committed with 3c-0. Worktrees go under `CoreBanking-worktrees/`, branched off main `f0e2172`.

## Context

- Wave 3b is finished (#420–#424): the eight money screens are skinned and their 58 writes are pinned.
- Wave 3c holds the next 22 screens. Accounting rules (2d), journal entries and card settlement (3b) are already done.
  - **Accounting:** GL accounts, GL closures, financial activity, provisioning, trial balance.
  - **Treasury:** placements, interbank, liquidity.
  - **Reports:** list, CoB, mailing.
  - **Cards:** list, detail, products, fraud rules, disputes, terminal, API keys, webhooks, BINs, schemes, interchange.
- These are not money screens, so phase 3 rule 3 converts them to the building blocks: grid, `app-dialog`, `app-sheet`, Material fields, `app-date-input`, `app-combobox`.
- **The audit changes the plan.** Before planning, every 3c write was checked against its backend request record. Waves 3a and G.1 had each found screens that never worked against their backend. Here **12 of the 22 screens send at least one write that fails or damages data**, and one card-service endpoint leaks secrets.
  - Restyling a screen whose save is a 400 would put a new look on a broken flow.
  - So each area gets its **contract fixes first**, proven by integration tests, and is restyled afterwards: the 3a-4a / 3a-4b pattern.

## What I found (main `f0e2172`)

| Area | Hard-coded colours | Hand-written modals | In the visual suite | Writes | Broken / damaging writes |
|---|---|---|---|---|---|
| Accounting (5) | 119 | 4 | 2 (GL accounts, trial balance) | 12 | GL account create / edit / enable / disable; provisioning list + saves; GL closures list |
| Treasury (3) | 150 | 9 | 1 (placements) | 13 | none |
| Reports (3) | 126 | 5 | 2 (list, CoB) | 10 | mailing saves switch the job off |
| Cards (11) | 94 | 12 | 3 (list, disputes, terminal) | ~30 | see below |
| **Total** | **489** | **30** | **8 of 22** | **~65** | **12 screens** |

Only one 3c write has a request test today: the placement create (`e2e/visual/currency.spec.ts`).

### Contract findings (verified against the code)

**Security (card-service)**
- `GET /card-api/v1/webhooks` serialises `Webhook.secret`, the HMAC signing secret (plain `@Getter`, no `@JsonIgnore`, stored in clear).
  - `WebhookService.listActive()` returns **every** webhook, and the endpoint admits any `API_KEY`. One partner can read the others' secrets and forge deliveries to their endpoints.

**Accounting (backend)**
- **GL accounts:** only `GET /glaccounts` and `GET /glaccounts/{id}` exist (`GlAccountingController.java:32,39`).
  - Create, Edit, Enable and Disable are all 405.
  - The list returns enabled accounts only.
- **Provisioning:** `GET` returns a `Page`, which the web reads as an array.
  - The response is the entity, and `ProvisioningCriteriaDefinition.criteria` points back to its parent with no `@JsonIgnore`, so it very likely fails with a 500. No integration test calls it.
  - Save never sends `active`, and the request record takes a primitive `boolean active`. **Editing the seeded "CBN Prudential" criteria switches it off**, and the nightly `loanImpairmentJob` needs exactly one active criteria (CLAUDE.md module 43).
- **GL closures:** the list returns the entity with a lazy `Office`, which likely fails with a 500. The web reads `officeName` / `closedBy`.
- **Financial activity:** the writes are right. But the GL code and name columns are blank (the response nests `glAccount`), and Edit opens with no account.

**Reports (backend)**
- **Mailing jobs:** the web sends and reads `isActive`; the record is `boolean active`. Every save sets the job inactive, and the list always says "Inactive".

**Cards (card-service, web)**
- **Issue Card** posts `{customerId, productId, linkedEntityId, virtual}` to the staff `POST /api/v1/cards`, which requires `pan`, `expiryDate` and `currencyCode`. **Always 400.**
  - The BaaS `POST /card-api/v1/cards` admits ADMIN/TELLER, generates the PAN, and takes `currencyCode`.
  - The form asks for three pasted UUIDs.
- **Edit Limits** sends `perTxnLimit`; the record field is `perTransactionLimit`.
  - The limits are never loaded, so the dialog opens at 0 / 0 / 0 / 0 and **Save writes zero daily and monthly limits** onto the card.
- **Card products:** Create never sends `features` (NOT NULL), so it is a 500. Edit works.
- **BINs:** the request takes a primitive `boolean active`, so **every create or edit saves the range inactive**, and the range drops out of FEP routing.
  - UnionPay is sent as `UNIONPAY`, while the enum is `UNION_PAY`: 400.
- **Interchange rates:** the same primitive `active` problem. A new rate never appears and is never quoted, and **editing a rate switches it off**.
- **Disputes:**
  - Chargeback sends `{}` and needs `reasonCodeId`; Representment sends `{}` and needs `acquirerReason`. Both are 400.
  - Raise and Resolve take a typed UUID for `raisedBy` / `resolvedBy`.
- **API keys:** the screen reads `.key`, while the response is `{apiKey, rawKey}`. **The one-time key is never shown**, and Copy writes "undefined".
- **Webhooks:** the typed secret is ignored, and the secret the server generates and returns once is thrown away.
- **Terminal simulator:**
  - A reversal sends no original STAN or RRN, so it can never match its original.
  - The hex panel reads `hexDump`; the response has `requestHex` / `responseHex`.

The remaining writes are right:
- card commands, controls and wallet load / unload;
- fraud rules;
- PD rates;
- reports create, enable, delete, run and export;
- CoB run;
- every treasury write.

### Money on these screens
- **Card detail's wallet Load / Unload moves money:** DR deposit / CR GL 2500, the prepaid liability (CBN stored-value guidelines 2012 §4; cont. 62). Phase 3's skin-only list predates it.
- **Treasury** creates and commands record deals but **post nothing to the GL yet** (CLAUDE.md: "Not posting yet: shares, treasury").
- **CoB "Run now"** starts posting jobs, but its body is empty.

### Grid rule (rule 4) applied
- **Grid** (a list over ~20 rows, or one that grows; the route moves to `loadComponent`):
  - GL accounts, financial activity;
  - card list, disputes (its panel becomes an `app-sheet`), BINs, interchange rates;
  - placements, interbank.
  - The grid also fixes the placements action column, which runs past the card at 1440 px.
- **Styled `.data-table` kept:**
  - trial balance and liquidity, which have grouped subtotals;
  - provisioning bands, GL closures, card products, fraud rules, API keys, webhooks, schemes, reports, CoB jobs, mailing jobs, reserves, snapshots.

## Decisions (my recommendation first)

**3c-D1. Order: contracts before looks.**
- **a (recommended):** each area starts with a contract PR (backend / card-service fixes with integration tests that fail on unchanged code, and web body fixes with request tests). Its restyle follows.
  - Why: a restyle PR is reviewed on screenshots, and a save that is a 400, or that quietly switches a BIN off, looks fine in a screenshot.
  - The dangerous defects here are silent ones: an inactive BIN stops card routing, a deactivated rate stops fee income, zero limits block a customer's card, and an inactive provisioning criteria breaks the nightly ECL run.
  - Each deserves its own reviewed diff.
- b: fix each contract inside its restyle PR (fewer PRs, mixed reviews).

**3c-D2. Webhook secret leak: its own PR, first.**
- **a (recommended):** `@JsonIgnore` on `Webhook.secret`, with an integration test that lists webhooks and finds no secret.
  - The screen shows the secret returned once at registration, with Copy; the typed secret field goes away.
  - Runbook note: a partner who suspects exposure rotates by deregistering and registering again.
  - Why: this is a cross-tenant secret exposure (OWASP API3:2023, excessive data exposure). It shouldn't wait four weeks behind a restyle, and the fix is about 30 lines.
- b: fold it into the cards contract PR (3c-4a).

**3c-D3. GL account create / edit / enable / disable.**
- **a (recommended): add the endpoints** (Mifos/Fineract parity): `POST /glaccounts`, `PUT /glaccounts/{id}`, `POST /glaccounts/{id}/enable|disable`, and `GET /glaccounts?includeDisabled=true`. ADMIN only, audited.
  - Rules:
    - the GL code is unique;
    - the type can't change once the account has journal lines;
    - a header account takes no postings;
    - Disable is refused while the account has a balance or is mapped by a financial activity or a product GL link (`409 GL_ACCOUNT_IN_USE`).
  - Why: changing the type of an account with postings reclassifies amounts already reported. IAS 1 §29–30 presents classes separately, and IAS 8 §41–49 makes a misclassification a prior-period error, not an edit.
  - An account with a balance that disappears from selection still sits in the trial balance.
- b: make the screen read-only and keep the chart of accounts in migrations. That needs no backend change, but every new GL account needs a deploy.

**3c-D4. Card detail is skin only.**
- **a (recommended):** treat card detail like the 3b money screens.
  - Colours, typography and the rule-6 rows change; markup does not.
  - Every card write is pinned **exact on commit A and after the skin**.
  - The Limits fix is a contract fix in 3c-4a with its own test.
- b: convert it fully. That changes markup on a money flow during the programme, which phase 3 D1a rules out.

**3c-D5. Issue Card (web only).**
- **a (recommended):** send `POST /card-api/v1/cards {productId, customerId, linkedEntityId, virtual, currencyCode}`.
  - Customer: `app-combobox` with `serverSearch`, as in 3a-4b.
  - Product: active card products.
  - Linked account: the customer's ACTIVE savings / current accounts.
  - `currencyCode`: the linked account's currency, read-only (a debit card is in its account's currency; C.4 refuses a missing one).
  - The backend's refusal is shown as sent.
- b: add PAN / expiry generation to the staff endpoint. Two endpoints would then do one job.

**3c-D6. Disputes `raisedBy` / `resolvedBy`.**
- **a (recommended):**
  - Raise takes the customer from the card.
  - card-service records the resolver from the JWT and ignores the body.
  - Chargeback picks a reason code (`GET /cards/disputes/reason-codes?scheme=`); Representment has a required reason field.
  - Why: the maker-checker lesson (M.1). An identity the user types is not an identity.
- b: keep typed UUIDs, made into pickers.

**3c-D7. Treasury creates and commands.**
- **a (recommended):** convert fully (rule 3; nothing posts today). Pin create, update and every command **exact**, so the future treasury-posting PR starts with before-evidence.
- b: freeze them as money screens now.

**Not in 3c (written down):** the interchange Scheme Fees editor (a new feature), API key `tier` (no backend support).

## PR split (rule 8: about 2–6 screens, ≤ ~1,500 changed lines without PNGs)

| PR | Content | Effort |
|---|---|---|
| **3c-0** | Webhook secret (D2): card-service `@JsonIgnore` + integration test; the screen shows the one-time secret | ≈ 0.5 day |
| **3c-1a** | Accounting contracts (backend):<br>• GL account endpoints (D3);<br>• provisioning: DTO, `Page` read right, `active` kept when omitted (`Boolean`, null = unchanged);<br>• GL closures DTO (`officeName`, `closedBy`);<br>• financial activity `glAccountCode` / `glAccountName`.<br>Integration tests for each; web services follow | ≈ 3 days |
| **3c-1b** | Accounting restyle (5): GL accounts + financial activity on the grid, Material dialogs, GL pickers as `app-combobox`, `app-date-input`; trial balance keeps its grouped table | ≈ 3 days |
| **3c-2a** | Liquidity contracts (backend, found while starting 3c-2 — the audit had checked request bodies, not queries): position / forecast / snapshot read a column that doesn't exist (500 every call); forecast's loan repayments in every currency and gross of payments; a deleted reserve rule stays in force. `LiquidityContractsIT` | ≈ 1 day |
| **3c-2b** | Treasury restyle (3): placements / interbank on the grid, liquidity tables kept, 9 modals → `app-dialog`, every write exact (D7) | ≈ 3 days |
| **3c-3** | Reports (3): mailing `active` fix; list / CoB / mailing restyled; parameter forms on Material fields | ≈ 2–3 days |
| **3c-4a** | Card contracts (card-service + web):<br>• BIN and interchange `active` kept when omitted (true on create);<br>• `UNIONPAY` accepted;<br>• products `features` defaults to `{}`;<br>• limits field + loaded first (`GET /api/v1/cards/{id}/limits`);<br>• disputes (D6);<br>• API key `rawKey`;<br>• terminal original STAN / RRN + hex fields.<br>Integration tests for each | ≈ 3 days |
| **3c-4b** | Cards restyle 1: list (Issue Card D5, grid), detail (**skin only**, D4), products, API keys, webhooks | ≈ 3–4 days |
| **3c-4c** | Cards restyle 2: fraud rules, disputes (grid + sheet), terminal, BINs, schemes, interchange | ≈ 3–4 days |

**≈ 21–23 working days (4–5 weeks)**, matching the roadmap. 3c-0 merges on its own. Within an area the PRs go in order; treasury needs no contract PR, so it can run while 3c-1a is in review.

## How each PR is built

**Contract PRs (3c-0, 3c-1a, 3c-4a):**
- First, an integration test that fails on unchanged code: Testcontainers for the backend, `AbstractCardIntegrationTest` for card-service.
- Then the fix:
  - a primitive `boolean active` becomes `Boolean`, where missing means "unchanged" (create: `true`) — the `instalmentReminderDays` rule from N;
  - response DTOs replace entities (the cont. 32 / 3a-4a rule);
  - web body fixes, each with an `expectRequest` test.
- Docs gate: api-reference, Postman, OpenAPI snapshots, cba-log, CLAUDE.md module rows.

**Restyle PRs (3c-1b, 3c-2, 3c-3, 3c-4b, 3c-4c): commit A → B1 → B2, as in 3b.**
- **Commit A (unchanged code):**
  - routes and fixtures for the 14 screens not yet in the suite (card-service fixtures under `e2e/fixtures/api/card/`);
  - v1 + v2 baselines (amd64 Docker);
  - known-list entries for the new routes only;
  - a request test per write (`exact` for card detail and treasury);
  - whole suite green.
- **B1:** `colour-to-token.mjs --write`, then `--check --base origin/main`.
- **B2:**
  - rule 3 conversions: grid with `col.*`; `app-dialog` / `app-sheet`; Material fields with `provideFormFieldDefaults()`; `app-date-input`; `app-combobox` for GL accounts and customers;
  - chips → `app-status-badge`; rule-6 rows; hand-picked colours to role tokens;
  - amounts through `money` / `col.money`;
  - ratchet `--update`; grid routes move to `loadComponent`.
- **Reuse:**
  - `web/src/app/shared/ui` (data-grid, overlay, form-field, combobox, status-badge, money);
  - `e2e/visual/request.ts` `expectRequest`, `e2e/visual/screen.ts` `openScreen` / `settleAnimations`;
  - `toIsoDate`;
  - `web/scripts/colour-to-token.mjs`, `colour-ratchet.mjs`;
  - `BankCurrencyService.fillIfEmpty`.

## Verification (every PR)

- **Contract PRs:**
  - the new integration tests fail before the fix and pass after;
  - `./mvnw clean verify -Pfull-integration` green (Docker);
  - OpenAPI snapshot regenerated and diffed.
- **Restyle PRs:**
  - request tests green on A and after B2 (card detail and treasury: the same exact test, no edit in between);
  - the visual suite green in Docker, every PNG diff reviewed, then green **3× in CI on the head SHA**;
  - v2 known list for every 3c route at 0, and the `label` / `select-name` findings gone from both lists (terminal 4 + 2, card list 2, disputes 1, reports list 1);
  - ratchet at 0 for the screens' files;
  - `ng test`, `npm run build` (initial < 500 kB), `check:change-detection`, `tokens:check`, lint unchanged (7 errors), `test:scripts`.
- At 1440 px, no placements or interbank column runs past its card.
- All 8 required checks green; merge only on "merge N". Docs gate per PR (cba-log from cont. 165).

## 3c-0 as built (cont. 165)

- **The secret:** `@JsonIgnore` on `Webhook.secret`. It is still stored, because it signs every delivery, and is still returned once by `POST /card-api/v1/webhooks` as `{webhook, secret}`.
- **Deliveries:** `GET …/webhooks/{id}/deliveries` nested the whole webhook, secret included. Each delivery now carries `webhookId` instead (`WebhookDeliveryLog.webhook` is `@JsonIgnore`).
  - The derived query became `findByWebhook_IdOrderByCreatedAtDesc`: once a `getWebhookId()` getter exists, Spring Data reads `findByWebhookId…` as a property of that name and the context fails to start.
- **Found while building, fixed here:** the webhook endpoints were global. Any API key listed every key's webhooks and could **delete another key's**.
  - `created_by` already holds the registering key's id. An API key now lists, deletes and reads deliveries of its own webhooks only; another key's webhook is `404 WEBHOOK_NOT_FOUND`, like a missing one. Staff (ADMIN) see all.
- **Found, not fixed (backlog item 26):** card-service has **no tenant model**.
  - Any API key reads every card and every authorization, and `WebhookService.publishEvent` sends every event to every webhook.
  - So this PR protects one integration's webhooks from another, not one tenant's card data from another's. Isolating card data per client is a design task of its own.
- **Web:** the webhooks screen no longer asks for a secret (card-service never read it). After Register the dialog shows the one-time secret with Copy, and a refusal shows card-service's message. Full restyle in 3c-4b.
- **Tests:**
  - NEW `WebhookSecretExposureIntegrationTest` (2), failing on unchanged code at both points (secret inside the webhook; another key sees the webhook); card-service `-Pfull-integration` **437/437**; OpenAPI snapshot: `Webhook` loses `secret`, a delivery `webhook` → `webhookId`.
  - NEW `e2e/visual/cards-webhooks.spec.ts` (register body exact, secret shown, refusal); unit tests +2.

## 3c-1a as built (cont. 166)

- **GL accounts (D3a):** `POST /glaccounts`, `PUT /glaccounts/{id}`, `POST /glaccounts/{id}?command=enable|disable`, `GET /glaccounts?includeDisabled&usage` (`GlAccountService`, `GlAccountRequest`, `GlAccountResponse`). Enable/disable is `?command=` (as the web already called it), not `/enable|/disable`.
  - Rules: code unique (`409 GL_CODE_EXISTS`); a parent is a HEADER account of the same type, never itself or one below it (`400 INVALID_PARENT`).
  - Type and usage are locked once the account has journal lines (`409 GL_ACCOUNT_HAS_POSTINGS`), and on a parent while it has children (`409 GL_ACCOUNT_HAS_CHILDREN`).
  - Disable is refused with a balance in any currency (`409 GL_ACCOUNT_HAS_BALANCE`) or while anything points at the account (`409 GL_ACCOUNT_IN_USE`). The foreign keys to `gl_accounts` are read from `information_schema`, so a GL link added later counts without a code change.
  - Audited `GL_ACCOUNT` CREATED / UPDATED / DISABLED / ENABLED. There is still no DELETE: the API matrix had documented one that never existed.
- **Provisioning:** `ProvisioningCriteriaResponse` (a page) replaces the entity. The list had answered broken JSON, because each band pointed back at its criteria.
  - `active` is a `Boolean`: left out = inactive on create, unchanged on edit; `true` switches every other criteria off (audited `DEACTIVATE`); the one in force can't be switched off or deleted (`409 PROVISIONING_CRITERIA_REQUIRED`).
  - Why: `LoanImpairmentService.activeCriteria` fails every loan with zero or two active criteria.
  - Name unique (`409 CRITERIA_NAME_EXISTS`); bands: at least one, from ≤ to, 0–100 %, no overlap (`400 INVALID_PROVISIONING_BAND`; the seeded CBN bands 0–90 / 91–180 / … pass).
- **GL closures:** `GlClosureResponse` (`officeName`, `closedBy`) on list and create.
- **Financial activity:** `FinancialActivityAccountResponse` (`glAccountId`, `glCode`, `glAccountName`, `glAccountType`). The endpoints moved into `FinancialActivityAccountService`; writes are now audited.
- **Web:** provisioning read as a page and `active` on its types; the GL accounts screen lists disabled accounts (`includeDisabled=true`). No request body changed.
- **Docs:** api-reference gains a chart-of-accounts table; the matrix's non-existent `DELETE /glaccounts` is replaced. Postman: Create/Update GL account sent `type` (the field is `accountType`), and Close accounting period sent a JSON body (the endpoint reads query parameters) — both fixed, with examples.
- **Tests:** NEW `AccountingContractsIT` (8, all failing on unchanged code); `ProvisioningCriteriaServiceTest` rewritten for the rules (9); `-Pfull-integration` **1454/1454**.
- **Found, for 3c-1b:** the web's `FinancialActivityType` list is missing the newer backend activities (external payment, card, prepaid, time deposits, interest payable, WHT…), so those mappings can't be picked on screen.

## 3c-1b as built (cont. 167)

- **Commit A (unchanged screens):** NEW `web/e2e/visual/accounting.spec.ts`, 12 tests — every write of the five screens byte for byte (GL account create / edit / disable; financial activity add / edit / remove; close period, its query; provisioning create / edit / delete; PD table) and the trial balance's opening query. Routes `accounting-provisioning`, `accounting-financial-activity`, `accounting-gl-closures` with fixtures in the 3c-1a shapes. Whole suite **490/490** on it.
- **B1:** `colour-to-token.mjs` on the five stylesheets (86 colours to role tokens; v1 identical by `--check`).
- **B2:**
  - **GL accounts / financial activity** on `app-data-grid` (`loadComponent`); a row opens its record in an `app-dialog` — one tab stop per row. GL account: Material fields, parent = an enabled HEADER account of the same type (the backend's rule), never itself; **Disable / Enable from the dialog, the backend's refusal shown** (a refused disable used to vanish silently, and since 3c-1a the backend refuses one with a balance or a reference).
  - **Financial activity:** all **38** backend activities named (12 were missing — external payments, cards, prepaid, time deposits, interest payable, WHT — and showed raw enum names); "N of 38 mapped"; the activity `mat-select` grouped by type offers only unmapped ones; GL account `app-combobox`; Remove in an `alertdialog` (was `confirm()`).
  - **Found while building:** opening the mapping of an account not in the DETAIL list **hung the page** — the template called `pickerOptions()`, which built a new array on each change detection, and the combobox took each as new options. Worked out once when the dialog opens (`dialogOptions`), unit-tested.
  - **GL closures:** the screen said a closure stops manual entries of that office. **It locks the whole ledger** — every posting, manual and system, every office (`GlAccountingService.write` checks any closure; journals carry no office) — and nothing reopens it. Text corrected; the date starts empty (it defaulted to today, which would lock tonight's close of business out of the ledger) and a date of today or later is called out; office `app-combobox`, date `app-date-input`.
  - **Provisioning:** the criteria in force is badged and can't be deleted; **Put in force** on the others sends `{criteriaName, active: true, definitions}` (no criteria could be put in force from the screen; the backend switches the old one off in the same transaction, 3c-1a). Saving never sends `active`. Bands and the PD table as rows of Material fields; categories in words; the open band "361 or more" (it showed 99999).
  - **Trial balance:** dates `app-date-input`, badges `app-status-badge`, amounts in their currency's decimals (3b-D4); its borders used the undefined `--color-border` and never rendered.
  - Backend reasons shown as sent on every save, delete and command.
- **Pins:** the 12 bodies of commit A unchanged after B2 (only the steps reaching the buttons moved); +3 tests (Put in force exact, in-force not deletable, activities named) and 4 dialog tests (screenshot + axe, zero findings).
- Colour ratchet 1,223 → 1,104 (the five screens at 0).

## 3c-2a as built (cont. 168)

Found while reading the treasury screens before their restyle. The plan's audit had compared each write's body with its request record — all right — but not the SQL behind the reads, so the liquidity screen looked sound and had never worked against the backend.

- **Position, forecast, snapshot:** `LiquidityService` summed `treasury_placements.principal_amount`; the column is `principal` (V37). Every `GET /positions`, `/positions/{ccy}` and `/cashflow` answered 500, and the nightly snapshot (23:50) and "take snapshot now" failed the same way, so the history was always empty. The unit test mocked the `JdbcTemplate`, so the SQL never ran.
- **Forecast's loan repayments:** no currency filter (every loan's dues added into the currency asked for — the C.2 rule: amounts in different currencies are never added), only `PENDING` instalments (partly paid ones missed) and their whole `total_due` (paid parts counted). Now `LoanRepaymentSchedule.unpaid()` in SQL — principal, interest net of waivers, fees — of instalments not `PAID` / `WAIVED`, loans `ACTIVE` / `DISBURSED` / `IN_ARREARS`, joined to the loan product's currency.
- **Reserve requirements:** delete set `active = false` and nothing read it — the list still showed the rule, the position still measured the currency against it (BREACH / WARN), and the currency could never be given a rule again (`RESERVE_EXISTS`). Now: list = rules in force; position = the rule in force; re-create reuses the deleted row (`currency_code` is unique); PUT / DELETE of a deleted rule 404; a rule's currency is fixed (`400 RESERVE_CURRENCY_FIXED` — moving it would retire its old currency's rule, which is the ADMIN-only delete, while PUT is open to tellers; found by the commit security review).
- **Not fixed — raised with the user:** "cash on hand" is the sum of customer deposit balances (a liability, not the bank's cash), and `minimumRatioPercent` is stored but never used. A liquidity measure the CBN or Basel would recognise is a feature, not a contract fix.
- `LiquidityContractsIT` (6) — all failing on unchanged code; docs: the position and forecast response fields were wrong in api-reference and Postman (names the backend never sent) — now the DTOs.

## 3c-2b as built (cont. 169)

- **Commit A (unchanged screens):** NEW `e2e/visual/treasury.spec.ts` — 16 writes pinned **exact** (3c-D7a): placement create / edit / activate / mature / cancel / delete; interbank create (with and without a maturity) / edit / settle / cancel / delete; reserve add / edit / deactivate; take snapshot. Routes `treasury-interbank`, `treasury-liquidity` with fixtures that add up as the backend computes (NGN net = cash + borrowing − lending − placements, WARN against a 3bn requirement at 15 %). Whole suite 544/544.
- **B1:** codemod, 115 colours → role tokens, v1 identical.
- **B2:**
  - **Placements, interbank:** `app-data-grid` (lazy routes); a row opens its record in an `app-dialog`; its footer carries the lifecycle commands and Delete — the action column that ran past the card at 1440 px (found by the 3b-2 harness fix) is gone. The first Docker baselines still showed columns cut off at 1440 px in v1 (20 px cell padding): expected return (placements), start date (interbank) and the BIC line moved to the dialog, the placement type is plain text, and the rest are sized to their content. Commands are "Cancel placement" / "Cancel position" and confirms say "Back", so no button shares a name with the dialog's own Cancel (commit A's pins had to pick the last of two "Cancel" buttons). Delete isn't offered while ACTIVE — the backend refuses it (INVALID_STATE). Material fields, `app-date-input`, amounts in their currency's decimals (`col.money`; the old `Intl` formatter wrote `$1,000,000.00`). The status in a dialog is text: v1's `app-status-badge` colours are under 4.5:1 and a dialog must add no axe finding.
  - **Liquidity:** tables kept (rule 4 — grouped figures, subtotals); tabs and currency picks `aria-pressed`, the alert dot also read out; **the forecast follows the currency picked** (it had its own currency select and kept the previous currency's figures when the top pick changed); reserve save / deactivate and take-snapshot refusals show the backend's reason (all three failed silently — `RESERVE_EXISTS`, a teller's 403 on deactivate); the reserves table loses Status (since 3c-2a the list is the rules in force); amounts through `money` (whole units with a `$` before).
- **Pins after B2:** the 16 bodies unchanged; + 3 dialog screenshots with axe (0 findings), the cash flow / reserves / history tabs, the forecast following the currency.

