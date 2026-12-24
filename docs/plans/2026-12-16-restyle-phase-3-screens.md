> **Status:** approved 2026-12-16 (user approved the plan; decisions taken as recommended — D1a, D2a, D3a — pending any override). **3.0 merged** (#314, `7e8460b`, user: "go 3.0", "merge 314"). **3a-1 merged** (#317, `311709e`; user: "go 3a", "merge 317"). **3a-2 merged** (#318, `3a40b2e`; user: "go 3a-2", "both"). Wave 3a is split into 4 PRs: 3a-1 dashboard + customers list, 3a-2 customer detail, 3a-3 accounts / loans / teller lists, 3a-4 groups + open banking. **3a-3 is split again (user: "go 3a-3", then "1.1 2.1")**: starting it found that the backend ignored the list filters the screens sent (accounts list 400 without `customerId`; loans `status` / `customerId` ignored, so a customer's Loans tab showed every loan; customers `kycStatus` / `search` ignored). **3a-3a merged** (#320, `0dcbe68`; user: "merge 320") makes the filters work and shows real counts; customer search covers the customer number only, because names are encrypted — **the blind-index name search follows (decision 2.1): plan `2026-12-16-customer-name-blind-index.md`, in progress (user: "go blind-index")**; then **3a-3b** restyles the three lists. **The blind index merged** (#323). **3a-3b merged** (#375, `09f1309`; user: "1, go 3a-3b"; decisions D1a — new products' USD default is its own PR C.1 — and D2a — the loans list's dead Approve/Reject/Disburse buttons become links to the loan page; as built below). **3a-4 resumed 2026-12-22 and split again (user: "1, go 3a-4a")**: the groups screens had never worked against the backend (see 3a-4a as built). **3a-4a merged** (#406, `eff3988`) fixes the contract; then `PUT /groups/{id}` (#407, `f09d955`; user: "Do 1, then 2, then 3"); **3a-4b merged** (#408, `1fd4ac9`) restyles the six screens (groups list, group detail, centers list, center detail, consents list, consent detail) — as built below; **wave 3a complete.** **Wave 3b planned** (user: "plan wave 3b"): [`2026-12-23-restyle-wave-3b-money-screens.md`](2026-12-23-restyle-wave-3b-money-screens.md) — four PRs, skin only, every money write pinned byte for byte; **3b-1 (account detail) merged** (#420, `170b540`); **3b-2 (loan detail) merged** (#421, `e567178`); **3b-3 (payments) merged** (#422, `8bb2c4f`); **3b-4 merged** (#424, `f0e2172`) — **wave 3b complete.** **Wave 3c planned** (user: "plan wave 3c"): [`2026-12-24-restyle-wave-3c-gl-cards-reports-treasury.md`](2026-12-24-restyle-wave-3c-gl-cards-reports-treasury.md) — an audit found 12 of its 22 screens sending writes that fail or damage data, so each area's contracts are fixed first (8 PRs); **3c-0 (webhook secret) merged** (#425, `64a7962`); **3c-1a (accounting contracts) merged** (#426, `13a0597`); **3c-1b (accounting restyle) in review.**

# Restyle phase 3: screens by risk (skin every screen, convert the non-money ones to the phase 2 building blocks)

> Status: draft 2026-12-16. User: "plan phase 3". Parent: `docs/plans/2026-12-15-back-office-restyle.md` (roadmap row "3. Screens by risk", 12–16 wk). Phase 2 done: `app-data-grid` #310, `app-sheet`/`app-dialog` #311, Material fields + `app-date-input` #312, `app-combobox` #313.
> After approval, copy to `docs/plans/2026-12-16-restyle-phase-3-screens.md` and commit it with PR 3.0. That PR also fixes the stale "2d open / in review" status in the parent plan, the phase 2 plan and `docs/plans/README.md`.

## Context

Since 1e every screen reads `var(--cba-*)`, so v2 already reaches all of them. What still keeps screens looking the same, and failing accessibility, is the screens' own markup and styles. Counted on `main` (`9eeb4ef`) across ~95 screens in 112 templates:

- **Colours:**
  - 2,120 hard-coded hex values (111 distinct) plus 417 `rgba()`, and 31 templates with inline colour styles.
  - 1,851 of the 2,120 hex uses (87%) equal an existing token value exactly. The other 269 uses (68 values) don't.
  - One value can be several roles (`#f1f5f9` = `color-divider`, `color-button-secondary-bg`, `color-neutral-100`), so the right token depends on the CSS property. v2 overrides roles, so a wrong role is invisible in v1 and wrong in v2.
- **Hand-rolled controls:**
  - `.data-table` in 64 templates; prev/next paging in 21; 13 services use `getPage`.
  - `.modal-backdrop` in ~56 templates (account-detail and customer-detail have 13 each); slide-in panels in ~9.
  - 131 native `<select>`s, 49 date inputs, 505 `form-input`s.
  - Local chip/badge classes (`.status-chip`, `.type-chip`, …) in 61 stylesheets, next to `app-status-badge` (85 uses).
- **Known style debt:**
  - 341 component declarations that never apply (`docs/research/2026-12-15-restyle-overridden-component-styles.md`). Example: `td.muted` loses to `.data-table td`.
  - ~20 CSS variables that are used but never defined, so those borders and fills don't render.
- **Accessibility (v2 known list, 141 findings on the 28 screens in the suite):**
  - Mostly colour contrast, and most of it is shared: the success `app-status-badge`, avatars, and the local `.status-chip`s.
  - Plus 13 `select-name` and 8 `label` findings (native controls).
- **Coverage:** only 28 of ~95 screens are in the visual suite, so most screens can't yet prove "intended diffs only".
- **Dead files:** 17 `features/**/screens/*.prototype.html` files are unreferenced static copies from April (`36cec09`).

## Rules for phase 3

1. **Baseline before touching.**
   - A screen not yet in the visual suite first gets its route, fixtures, v1 + v2 baselines and known-list entries in **commit A**, made on unchanged code.
   - The conversion is **commit B**, so the PR's PNG diff shows exactly what the conversion changed.
2. **Money actions are frozen to skin only (D1).**
   - The parent plan's principle is "no DOM or flow changes". It covers every form whose submit posts a journal or moves a balance, and the screens built around them:
     - account-detail (deposit, withdraw, holds, post interest, close);
     - loan-detail (approve, disburse, repay, foreclose, charges, waive, write-off);
     - payments-list (transfer wizard, external payment, standing order);
     - payment-detail (reverse);
     - teller-detail (cash in/out, settle);
     - journal-entries (manual post, reverse);
     - cards settlement (close batch, scheme report, retry release);
     - standing-instructions (defines future transfers).
   - **Allowed on these screens:** colours → tokens, typography, spacing, the overridden-style rows, contrast fixes.
   - **Not allowed:** element structure, bindings, control types, modal mechanics.
3. **Every other screen converts to the building blocks:**
   - tables → `app-data-grid`, by the grid rule (4);
   - `.modal-backdrop` modals → `app-dialog`; slide-in panels → `app-sheet`;
   - `form-input` / `<select>` / date inputs → `mat-form-field` + `matInput` / `mat-select` / `app-date-input`, with `provideFormFieldDefaults()` on the screen;
   - long pickers (GL accounts, customers, accounts, offices) → `app-combobox`.
   - Usage per `web/src/app/shared/ui/README.md`.
4. **Grid rule.**
   - **Use `app-data-grid`** for lists that page, sort, or can exceed ~20 rows. Its screen moves to `loadComponent`, so AG Grid stays out of the initial bundle and loads with the screen.
   - **Keep the styled `.data-table`** for small fixed tables (detail tabs, KPI tables) and for tables with grouped subtotals (trial balance, liquidity): AG Grid Community has no row grouping.
5. **Colours become roles, not palette.**
   - Each hard-coded colour becomes the role token for its CSS property, e.g. `border-*` → `color-divider*` and `color` → `color-text-*`. Use a palette token (`color-error-600`) only where the meaning is the status itself.
   - `rgba()` tints become `color-mix(in oklch, var(--cba-…) N%, transparent)` or a token.
   - The 269 off-palette uses go to the nearest role token. Their v1 change is small and reviewed (phase 2 D1a: pilots ship in the v1 skin).
6. **Overridden-style rows, decided per row:**
   - **Disabled-state overrides:** delete the component's declaration. The shared rule wins, which keeps one look.
   - **Typography and alignment (muted, mono, right-aligned numbers):** make the component rule win (e.g. `.data-table td.muted`). Numbers in a bank table are right-aligned.
   - A table converted to the grid drops these rows.
7. **Local chips:**
   - A semantic status becomes `app-status-badge` with the right variant.
   - A category (type, scheme, direction) becomes `app-status-badge` `neutral`/`info`/`primary`.
   - Then the local class is deleted.
8. **One feature area per PR**, about 2–6 screens and ≤ ~1,500 changed lines excluding PNGs. Merged only on your "merge N", visual job green 3× in CI, pinned to the head SHA.

## PR 3.0 — tooling and shared fixes (≈ 1 wk, no screen conversions)

- **Colour codemod** `web/scripts/colour-to-token.mjs <file…>`:
  - reads each declaration's property, picks the role token with the exact value, and writes `var(--cba-…)`;
  - lists the uses it can't resolve (off-palette values, or ambiguous roles) for hand decision;
  - `--check` mode compiles the stylesheet before and after, with every `var(--cba-x)` replaced by its v1 value, and fails on any difference (the 1e proof).
- **Colour ratchet** in `npm run tokens:check` (already a blocking CI step):
  - `web/design-tokens/colour-baseline.json` records today's hex/`rgb()`/inline-colour count per file under `src/app`;
  - the check fails if a count rises or a new file has any;
  - when a count falls, it prints the command to lower the baseline;
  - phase 4 needs it at zero.
- **Shared v2 contrast fixes** (v2 token values only; v1 untouched):
  - the `success` badge pair, avatars, and `badge--neutral` / `badge--error`;
  - expected to clear most of the 141 v2 findings outside the screens' own colours.
- **Delete** the 17 unreferenced `*.prototype.html` files. The design references stay in `.claude/skills/cba/designs/`.
- **Visual suite:**
  - **Request-body assertion:** a `expectRequest(page, method, path, body)` helper in `e2e/visual/`. A screen's main write action is asserted on the mocked request, as the 2c/2d tests did.
  - **Sharding:** shard the job into 2 (matrix) when it passes ~10 min. It grows from 28 to ~95 screens.
- Docs: plan doc, status fixes, CLAUDE.md (rules, ratchet), cba-log.

## Waves

| Wave | Screens (paths under `web/src/app/features/`) | Effort |
|---|---|---|
| **3a — operations, not money** | `operations/dashboard`; `operations/customers` list + detail (13 command modals → `app-dialog`); `operations/accounts` list; `operations/loans` list (detail panel → `app-sheet`); `operations/teller` list; `groups` (4 screens); `open-banking` list + consent detail | ≈ 3 wk |
| **3b — money screens, skin only** | `operations/accounts/account-detail`, `operations/loans/loan-detail`, `operations/payments` list + detail, `operations/teller/teller-detail`, `accounting/journal-entries`, `cards/settlement`, `admin/standing-instructions` | ≈ 2 wk |
| **3c — GL, cards, reports, treasury** | `accounting` (gl-accounts, gl-closures, financial-activity, provisioning, trial-balance); `cards` (list, detail, products, fraud rules, disputes, terminal, api-keys, webhooks, bins, schemes, interchange); `reports` (list, cob, mailing); `treasury` (placements, interbank, liquidity) | ≈ 4–5 wk |
| **3d — admin, system, products** | `admin` (18 remaining, incl. fraud alerts/cases, blacklist, roles, notifications, sms campaigns, compliance, bulk import, security policy); `system` (17); `products` (charges + 5 lists + 5 details, incl. 38-input loan-product form) | ≈ 5–6 wk |

**Total ≈ 15–17 dev-weeks**, including 3.0. The roadmap said 12–16; the visual-suite coverage for ~67 more screens (D2) is the difference.

## Definition of done (every screen)

1. In the visual suite: v1 + v2 baselines, fixtures for every GET (`mockApi` logs the missing ones), commit A before commit B.
2. Ratchet count for its files is 0; no undefined `var()`; its overridden-style rows decided (rule 6).
3. Non-money screens are converted per rules 3–4. The route is `loadComponent` if it uses the grid.
4. Its v2 known-list entries are 0. Its `select-name` / `label` entries are gone from both lists. v1 entries shrink and go away with v1 in phase 4.
5. Its main write action (create/edit/command) has an e2e asserting the request body.
   - Money screens: the body must be **byte-identical before and after**, proven with the same test on commit A and commit B.
6. Unit specs updated. `ng test`, `npm run build` (initial < 500 kB), `check:change-detection`, `tokens:check` and `lint` pass.
7. CLAUDE.md component-map row updated; cba-log entry; gate proof line "API surface unchanged — verified via gate grep; no api-reference/postman edits owed."

## Decisions for you (my recommendation first)

- **D1 — money screens in phase 3.**
  - **a (recommended):** skin only (rule 2). Their 13 + 6 + … hand-rolled modals keep today's mechanics until after cut-over, then convert one flow per PR with its own before/after evidence.
    - Why: in a bank the costly part of a UI change on a posting screen is re-proving the posting, not the markup. The shared `.modal`/`.form-input` classes already follow v2, so these screens look right after cut-over. Their accessibility gaps (no focus trap, native selects) are known and listed rather than fixed under time pressure.
  - b: convert them in 3b too, each modal guarded by the byte-identical request-body test. About 2 more weeks, and every teller-facing flow changes during the programme.
- **D2 — visual coverage.**
  - **a (recommended):** every screen enters the visual suite before it is touched (≈ 67 more screens, fixtures included, CI job sharded).
    - Why: a restyle PR without a "before" picture can only be reviewed by trust. Fixtures also become the test data for the request-body checks and the phase 4 accessibility audit.
  - b: only the screens already in the suite plus one per feature area. About 2 weeks faster; changes to the other ~50 screens would be unreviewed.
- **D3 — when production switches to v2.**
  - **a (recommended):** after all of phase 3 (3a–3d), as the roadmap says.
    - Why: one dated cut-over is one change to train and support. The WCAG conformance statement in phase 4 must cover every screen anyway.
  - b: cut over after 3c (the screens staff use daily) and finish 3d in v2. Earlier visible result, but admin screens would show old controls in the new look for ~5 weeks.

## Verification (every PR)

- `CI=true npx ng test --no-watch`, `npm run build`, `npm run check:change-detection`, `npm run tokens:check` (incl. ratchet), `npm run lint`.
- Visual suite in Docker (`npm run e2e:visual:docker`, linux/amd64):
  - untouched screens pixel-identical in v1 and v2;
  - touched screens: commit A vs commit B diffs reviewed;
  - money screens in 3b: v1 diffs limited to colour/typography, no layout movement;
  - the codemod's `--check` proves exact-value colour swaps are v1-identical.
- Request-body e2e green on commit A and commit B for every write action touched.
- axe: no new findings; the screen's v2 entries at 0.
- Visual job green 3× in CI before merge. Bundle report in the PR (initial size, the screen's lazy chunk).
- Docs gate: cba-log, CLAUDE.md, plan status line, proof line.

## 3.0 as built (cont. 92, 2026-12-16)

- **Dead files: 19, not 17.** Besides the 17 `*.prototype.html` copies, `src/app/app.html` (the Angular CLI placeholder, with its own `<style>` block — `App` uses an inline template) and the empty `src/app/app.scss` were never referenced. Most of the 784 template colours counted in the plan were in these files' `<style>` blocks.
- **Ratchet baseline: 1,846 hard-coded colours in 109 files** (stylesheets 1,760; template styles 35; TypeScript strings 51), counted after the dead files went. The check also **fails when a count falls without the baseline being lowered**: otherwise a later PR could add colours back up to the old count unnoticed.
- **Codemod proven on three real stylesheets** (audit-log, liquidity, account-detail): 99 colours → role tokens, `--check` identical in v1; a planted wrong role (`color-divider` → `color-divider-strong`) failed it, naming the line. The three files were restored — no screen conversion in 3.0.
- **v2 contrast: `color-success-600` L 0.52 → 0.50, `color-error-600` 0.55 → 0.53** (`app-status-badge` text on its `-100` background 4.43 / 4.42:1 → 4.8:1; still ≥ 4.9:1 on every other v2 background). **v2 known axe findings 140 → 60**; 8 screens at zero; no new finding. v1 untouched (pixel-identical).
- **Correction: avatars move to 3a.** Their colours are per-screen TypeScript arrays (`AVATAR_COLORS` in dashboard / customers-list / customer-detail) with white text, not tokens — no v2 token value can fix them; they are converted with those screens.
- **`expectRequest`** (`e2e/visual/request.ts`): the Accounting Rules "Create" test now checks its whole body byte for byte (exact mode).
- **Sharding:** not needed yet (the suite runs ~10 min locally under amd64 emulation, ~4 min in CI); added when it passes ~10 min in CI.

## 3a-3b as built (cont. 121, 2026-12-18)

- **Commits:** A `6be65de` (loan fixtures carry `currencyCode`; Record Repayment, Add Charge and New Teller bodies pinned, `exact`), A′ `2d6f2b5` (today's date in Lagos), B `05b71cf` (the conversion), then the regenerated screenshots. Commit A′ passed the whole visual suite unchanged (190/190) — the "before" evidence; the three body tests pass on A′ and on B.
- **Found while converting — the loan screens showed every amount in dollars.** 37 `currency:'USD'` pipes (30 on loan detail, 7 on the loans list) and two "(USD)" form labels ignored `LoanResponse.currencyCode`, which the backend has sent since cont. 94. A teller repaying a naira loan was asked for dollars. Fixed by display only (loan detail is a money screen: no binding, structure or body change).
- **New shared pipe `money`** (`shared/ui/money`): `NGN 3,000,000.00` — ISO code, space, number, exactly as a grid's `col.money` — and a plain number when there is no code. `currency:loan.currencyCode` was not enough: with an undefined code Angular falls back to `DEFAULT_CURRENCY_CODE`, USD; and with a code the locale has no symbol for it writes `NGN3,000,000.00`, which disagreed with the grid on the same screen (seen in the first screenshots).
- **Found while converting — "today" was the UTC date in 12 places** (A′): `toISOString().slice/substring(0, 10)` on loan detail (repayment, write-off, foreclose), GL closures, journal entries (×4), trial balance, teller list and detail, account detail's lock-in check. Before 01:00 Lagos time these were yesterday. All use `toIsoDate`; guard `scripts/no-utc-today.test.mjs` in **Script tests** (blocking) — `ng lint` is `|| true` in CI, so a lint rule would not have stopped it. The plan said 11; `trial-balance.ts` used `.substring`, which the first search (`.slice`) missed.
- **Plan deviations:** the accounts grid has no Currency column (`col.money` prints the code in the balance); fixture loans are all NGN (the plan said one GBP — every loan-product fixture is NGN, and a GBP loan on an NGN product would be a fixture the backend can't produce; the GBP case is a unit test). The teller list took the same header/card layout as the other lists (it had its own buttons and modal, and read the undefined `--bg-card`).
- **For wave 3b (seen, not changed here):** loan detail is wider than a 1440 px window — the header's Record Repayment / Write Off / Waive Interest / Foreclose buttons don't wrap, so the page scrolls sideways and the topbar's user name is cut. Same on main; a layout change on a money screen belongs to its 3b restyle, not to this display-only change.
- **Colour ratchet 1,801 → 1,758**; accounts-list, loans-list (scss + ts) and teller-list at zero. Pipeline "Active" purple `#7c3aed` → `primary-800` (the Active badge's own colour) — the only v1 colour chosen by hand.
- **Not in this PR (D1a → C.1):** new products, accounts, teller sessions, treasury deals and collateral default to `USD` when the request omits the currency (backend `ProductService`, `ShareService`, `TellerService`, `TreasuryService`, `LoanExtensionService`; `TenantService.getBaseCurrency` → USD on an unknown tenant; `AccountService` takes the tenant's currency, not the product's), and six web product forms pre-fill `USD`. Also found: the journal-entry form pre-fills `entryCurrency = 'USD'` — added to C.1.

## 3a-4a as built (cont. 147, 2026-12-22)

- **Found when starting 3a-4:** the groups and centers screens had been written against shapes the backend never sent. `GroupsIT` on unchanged code failed 5 of 5:
  - **creating a center without an activation date was a 500** — `Center.Status` was ACTIVE/INACTIVE, the table's CHECK allows PENDING/ACTIVE/CLOSED;
  - **collection sheets and GLIM were 500s** — the entities went to Jackson with their lazy `Customer`/`Loan`; under open-in-view that is also a path for decrypted personal data;
  - **no members list** (404), and the center tabs called endpoints that didn't exist;
  - activating an active group succeeded and reset its activation date;
  - a removed member could never re-join (unique (group, customer) row → `MEMBER_EXISTS`);
  - an unknown center command was a 500;
  - a collection sheet's "due" was the loan's whole outstanding balance.
- **Fixed in the backend** (DTOs in `group.dto`, counts, three read endpoints, re-join, activate guard, `UNKNOWN_COMMAND`, due = unpaid instalments by the meeting date in the loan's currency, totals per currency) and **in the web service** (paths and types; the screens' bindings only — their look is 3a-4b).
- **Not changed:** GLIM has no creation path, and the table's `principal_share` / `outstanding_share` (NOT NULL) aren't mapped by the entity, so nothing can create a GLIM row through JPA yet. Recording collections against a sheet doesn't exist either. Postman's "Update group" (`PUT /groups/{id}`) has no backend endpoint — left for the docs sweep.
- **Visual:** the `groups` fixture had an INACTIVE group (no such status) — now CLOSED; the list lost its Inactive tab; baselines regenerated.

## 3a-4b as built (cont. 149, 2026-12-22)

- **Commits:** A — the four detail/list routes not yet in the suite (centers, group-detail, center-detail, consent-detail), their fixtures and v1 + v2 baselines on unchanged code, and `groups.spec.ts` pinning the New Group, New Center and Revoke bodies `exact` (an office-picker helper drives the native `<select>` before and the combobox after). B — the conversion; the same three tests pass on B.
- **Lists → `app-data-grid`**, routes `loadComponent`. Groups and centers are small and whole (`[rows]`, client-side sort and filter, like the teller list); consents page on the server (`[pageSource]`, a filter change hands the grid a new function, which restarts at page 1).
- **Pickers that took a pasted UUID became comboboxes.** Group detail's Add Member asked for a customer UUID and Assign Staff for a staff UUID. Staff: a combobox of the office's active staff (`GET /staff?officeId=`). Customers can't be loaded whole (paged; names only searchable on the server through the blind index), so **`app-combobox` gained `serverSearch`**: each keystroke goes out on `(searchText)`, the screen debounces and asks `GET /customers?search=`, and the options are shown as returned — a browser filter would undo the server's accent folding (`adebayo` ↔ `Adébáyọ̀`). Named `searchText`, not `search`: `@angular-eslint/no-output-native`.
- **Silent failures now say why:** activate (group and center), remove member, assign/remove staff, add member, create — the backend's message, else a plain fallback.
- **Rule 7:** consent type badges → `app-status-badge` (AISP info, PISP primary, CBPII neutral); statuses in words ("Awaiting authorisation").
- **Center detail** uses group detail's stylesheet (`styleUrl`) — one detail layout; its group rows open from a link on the name (a clickable `<tr>` can't be reached by keyboard).
- **Found in the screenshots:** every money column in every grid was left-aligned under its right-aligned header (`.cba-cell--num` only set `justify-content`, which plain-text cells ignore) — now `text-align: right` too; accounts list, loans list (and the grid behind its sheet) and the rate-chart grid move. The consents grid didn't fit 1440 px in v1 — its Scopes column moved to the consent page only.
- **Colour ratchet 1,739 → 1,585**; the six screens' stylesheets at 0.
- **Not changed:** detail-tab tables stay `.data-table` (rule 4). No edit forms were added (a group can now be edited through the API, #407 — a screen for it is its own item). Recording collections and GLIM creation are plan G.1.

