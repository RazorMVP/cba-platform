> **Status:** approved 2026-12-23 (user: "plan wave 3b"; decisions 3b-D1–D5 taken as recommended). **3b-1 merged** (#420, `170b540`; account detail). **3b-2 merged** (#421, `e567178`; loan detail). **3b-3 merged** (#422, `8bb2c4f`; payments). Money digits (#423) unblocked 3b-D4. **3b-4 in review** (teller detail, journal entries, card settlement, standing instructions; as built below) — **the last wave 3b PR.** Next:, 3b-4 teller / journal entries / settlement / standing instructions. **3b-D4 unblocked (cont. 163):** the `money` pipe and `col.money` now use each currency's minor unit, and the payments screens use it; teller detail follows in 3b-4. **Correction to 3b-D4 (as found in 3b-1):** the `money` pipe does not use the currency's minor-unit digits (it defaults to `1.2-2`, like `number`), so swapping pipes alone would not fix JPY / KWD amounts — that needs the pipe (and the grid's `col.money`) to read the currency's digits first, a separate small change; 3b-D4 waits for it.

> Status: draft 2026-12-23. User: "plan wave 3b". Parent: `docs/plans/2026-12-16-restyle-phase-3-screens.md` (wave 3b row, ≈ 2 wk; rules 1, 2, 5, 6; decision D1a "skin only").
> After approval: copy to `docs/plans/2026-12-23-restyle-wave-3b-money-screens.md`, add a README row, update the phase 3 plan's status line, and commit with PR 3b-1. Worktrees go under `CoreBanking-worktrees/`, branched off main `b137dda`.

## Context

- Wave 3a is finished (#317 → #408). Wave 3b covers the eight screens where a click posts a journal or moves money: account detail, loan detail, payments list, payment detail, teller detail, journal entries, card settlement and standing instructions.
- Phase 3 rule 2 (decision D1a): these screens are **skinned only**. Colours become tokens; typography, spacing, contrast and the overridden-style rows get fixed. **Element structure, bindings, control types and modal mechanics stay as they are.** The hand-written modals become `app-dialog` after cut-over, one flow per PR.
- Goal: at the end of 3b these screens follow v2, their colour-ratchet count is 0, and every request they send is **proven byte-identical** before and after.

## What I found (main `b137dda`)

| Screen | Hard-coded colours (ratchet) | Hand-written modals | In the visual suite | Write actions | Known findings v1 / v2 |
|---|---|---|---|---|---|
| account detail | 55 (scss 52, html 3) | 12 (+5 `app-dialog` already) | ✅ 5 routes | 19 | 30 / 1 |
| loan detail | 38 | 8 | ✅ | 17 | 36 / 3 |
| payments list | 67 (scss 66, html 1) | 3 (transfer wizard, external payment, standing order) | ✅ | 3 | 12 / 0 |
| payment detail | 36 | 2 (reverse, external outcome) | ❌ | 2 | — |
| teller detail | 65 | 6 (cash in/out, open/close session, assign cashier, activate) | ❌ | 6 | — |
| journal entries | 49 | 2 (manual entry, reverse) | ✅ | 2 | 50 / 9 (incl. 2 `label`, 1 `select-name`) |
| card settlement | 8 | tabs, no modal | ✅ | 4 | 32 / 0 |
| standing instructions | 44 | 3 | ❌ | 5 | — |

- **Total: 362 hard-coded colours** (23 % of the 1,585 left) and **58 write actions**. Only 9 of those writes have a request-body test today: loan repayment, 3× add charge, account activate (savings / term / recurring), and 2× maturity instruction.
- Three screens are not in the visual suite yet: payment detail, teller detail and standing instructions.
- Every screen has overridden-style rows (`docs/research/2026-12-15-restyle-overridden-component-styles.md`), the usual set:
  - `cursor` on disabled buttons;
  - `.form-input:disabled`;
  - muted cells;
  - `.col-amount` alignment;
  - settlement `.diff` red;
  - loan `.amount--paid` green.
- Account detail reads `var(--color-warning)` and `var(--color-info)` with fallbacks. Neither is defined; both become role tokens.
- **Known defect:** loan detail's header buttons (Record Repayment, Write Off, Waive Interest, Foreclose) don't wrap, so the page is wider than 1440 px and the topbar name is cut (3a-3b notes).
- **Display defect:** payments list, payment detail and teller detail print amounts with `number:'1.2-2'`, always two decimals, so JPY would show `.00` and KWD would lose a digit. The shared `money` pipe (`shared/ui/money`, 3a-3b) uses the currency's minor-unit digits.

## Decisions (my recommendation first)

**3b-D1. Request-body pins (commit A, on unchanged code).**
- **a (recommended):**
  - every write that **moves money or restricts funds** gets an `exact` test that passes on commit A and on commit B: deposit, withdraw, post interest, close, activate / fund, pay instalment, pre-close, hold / release, freeze / unfreeze, approve / disburse / repay / foreclose / write-off / undo / waive / charges, transfer, external payment, standing order, reverse, external outcome, cash in/out, open / close session, manual journal, journal reverse, close batch, scheme report, retry release, standing-instruction create / update / enable / disable / delete;
  - lifecycle-only writes (account approve / reject / reactivate, loan notes, reschedule / re-aging requests, assign cashier, image upload) get `toMatchObject`.
  - That is about 45 exact tests, 36 of them new.
  - Why: a CSS-only diff can't change a body. The pins exist for the next step, where post-cut-over modal conversions change markup on these flows. Each pin is then the before-evidence for that conversion, and phase 4's audit gets the fixtures for free.
- b: one pin per screen (its main write). Faster by about 2 days, but every later conversion of the other flows has to build its own pin first.

**3b-D2. Accessibility fixes on frozen screens.**
- **a (recommended): attribute-only fixes are allowed.**
  - What: `for`/`id` label links, `aria-label` on unlabelled native selects and inputs, `aria-pressed` on tab buttons, contrast via tokens.
  - What is not allowed: no new element, no binding change, no control type change.
  - It clears journal entries' 2 `label` + 1 `select-name` findings and brings every 3b route's v2 list to 0 (definition of done item 4).
  - Why: an attribute touches neither the form model nor the request. It is the same class of change as a colour token, and it is checkable in the diff.
- b: no a11y attributes until post-cut-over. Journal entries keeps 3 findings into phase 4, which needs the list at zero.

**3b-D3. Loan header overflow.**
- **a (recommended): CSS only** — `flex-wrap: wrap` plus a gap on the header action row, so the buttons wrap under the title at 1440 px. Same buttons, same order, same handlers.
- b: move Write Off / Waive / Foreclose into an overflow menu. That is a structure change on a money screen, so it waits until after cut-over.

**3b-D4. Amount display.**
- **a (recommended): `number:'1.2-2'` → `money:<row currency>`** wherever the row carries its currency code (payment amounts, teller session figures in the session currency).
  - Display only, with a unit test per pipe swap. Same precedent as 3a-3b's 37 `currency:'USD'` pipes.
  - Exchange rates (`1.4-6`, `1.2-4`) stay numbers.
- b: leave the formatting alone. JPY and KWD figures stay wrong on screen.

**3b-D5. PR split (rule 8: about 2–6 screens, ≤ ~1,500 changed lines without PNGs).**
- **a (recommended): four PRs**, each with commit A (baselines and pins on unchanged code) then commit B (skin):

| PR | Screens | Effort |
|---|---|---|
| **3b-1** | account detail (5 existing routes) | ≈ 3 days (19 writes, 55 colours) |
| **3b-2** | loan detail (+ header wrap) | ≈ 2–3 days (17 writes) |
| **3b-3** | payments list + payment detail (new route) | ≈ 2 days |
| **3b-4** | teller detail (new route), journal entries, card settlement, standing instructions (new route) | ≈ 3 days |

- **≈ 10–11 working days in total**, matching the roadmap's 2 weeks.
- b: two PRs (accounts + loans, then the rest). Fewer merges, but 3b-1 + 3b-2 would be about 2,500 lines of tests and SCSS in one review.

## How each PR is built

**Commit A (unchanged code):**
- New routes in `e2e/visual/routes.ts` with fixtures under `e2e/fixtures/api/backend/…`. Missing GETs show in `mockApi`'s log.
  - payment detail: one internal transfer and one cross-currency payment with FX.
  - teller detail: an active teller, a cashier linked to staff, one OPEN session with cash rows.
  - standing instructions: FIXED and OUTSTANDING_BALANCE rows, an ACTIVE and a DISABLED one.
- New spec files `e2e/visual/money-accounts.spec.ts`, `money-loans.spec.ts`, `money-payments.spec.ts`, `money-ops.spec.ts`. They use `expectRequest(page, method, path, action, body, { exact: true })` from `e2e/visual/request.ts`. The existing pins in `operations.spec.ts` / `currency.spec.ts` stay where they are.
- Screenshots of one open hand-written modal per screen (repayment, deposit, transfer wizard step 1, cash-in, manual journal, standing-instruction form). This lets reviewers see the skin on the `.modal` classes.
- v1 + v2 baselines made in amd64 Docker (`bash scripts/visual-docker.sh`). Known-list entries for the new routes are additions only.
- Proof: the whole visual suite passes on commit A.

**Commit B (skin):**
- `node scripts/colour-to-token.mjs --write <files>` (scripted swap in its own commit), then `--check --base origin/main` (v1-identical compile), then the hand-picked colours in a separate commit, reviewed on screenshots.
  - Role tokens follow rule 5. Undefined `--color-warning` / `--color-info` → `--cba-color-warning-*` / `--cba-color-info-*`.
- Overridden-style rows per rule 6:
  - delete the disabled-state overrides;
  - make muted, mono and right-aligned-number rules win (`.data-table td.muted`, `.data-table th.col-amount`);
  - settlement `.diff` and loan `.amount--paid` keep their status colour as `.data-table td.diff`.
- Inline `style=""` colours in the account detail, payments list and payment detail templates: the hex becomes `var(--cba-…)` inside the same attribute (no structure change).
- 3b-D2 attributes, 3b-D3 CSS, 3b-D4 pipes.
- `node scripts/colour-ratchet.mjs --update`: the screen's files go to 0.
- Regenerated baselines.
- Proof: the same exact tests pass unchanged.

**Things to reuse, not rebuild:**
- `money` pipe (`web/src/app/shared/ui/money`).
- `toIsoDate` (`shared/ui/form-field/dmy-date.ts`).
- `expectRequest`.
- `openScreen` / `mockApi` (`e2e/visual/screen.ts`).
- Codemod and ratchet (`web/scripts/`).
- Role tokens in `web/design-tokens/*.tokens.json`. If a needed role is missing: add it to the base files with today's value, then override it in v2 (CLAUDE.md themes rule).

**Found while converting:** a wrong value on screen (currency, date, sign) is fixed as display only with a test, as in 3a-3b. Anything that would change a binding or a request is written down for after cut-over, not fixed here.

## Verification (every PR)

- Exact request-body tests: green on commit A and on commit B (same test file, no edit between).
- Visual job green **3× in CI** on the head SHA, v1 and v2. Every PNG diff reviewed. v1 changes come only from the hand-picked colours, the overridden-style rows and D3/D4.
- `npm run tokens:check` (ratchet: the screen's files at 0, total falls), `npm run check:change-detection`, `CI=true npx ng test --no-watch`, `npm run build` (initial < 500 kB), lint unchanged (7 pre-existing errors), `npm run test:scripts`.
- v2 known list for every 3b route at 0. Journal entries' `label` / `select-name` findings gone from both lists.
- At 1440 px, loan detail has no horizontal scroll and the topbar name is fully visible (3b-2 screenshot).
- Docs gate:
  - cba-log (cont. 160+);
  - CLAUDE.md component-map rows;
  - plan status line;
  - proof line "API surface unchanged — verified via gate grep; no api-reference/postman edits owed."
- All 8 required checks green. Merge only on "merge N".

## Not in wave 3b

- Converting hand-written modals to `app-dialog`, tables to `app-data-grid`, or native selects to Material on these eight screens. That happens after cut-over, one flow per PR, using these pins.
- The payments list's own paging and sorting stay as they are (a structure change).
- Waves 3c and 3d, and the production switch to v2 (D3a: after 3d).

## 3b-1 as built (cont. 160, 2026-12-23)

- **Commits:** A `0966da4` — six account fixtures (submitted, approved, frozen, dormant, an unfunded fixed deposit, an active account with one hold), `e2e/visual/money-accounts.spec.ts` (8 tests: deposit, withdraw, freeze / close / unfreeze, place hold, release hold, activate, fund a fixed deposit, approve / reject / reactivate — every body and query exact), and a Deposit-modal screenshot; **the whole visual suite passed on it, 362/362** (Docker, amd64). B1 `1b8d16b` — the codemod's 43 colours, `--check` v1-identical. B2 `9d9d08d` — the other 12, rule-6 rows, `aria-pressed`. Then the regenerated screenshots.
- **`expectRequest` with `exact` now also requires the query to be exactly the one given** (`toEqual`, not `toMatchObject`): deposit, withdraw and status changes carry their values in the query. The existing exact tests (pre-close, pay instalment, post interest) pass under it.
- **NEW role token `color-button-warning-bg`:** v1 `#d97706` (unchanged), v2 amber-800 — white text 7:1 (3.2:1 before). It was the only v2 finding on the four account routes; the loan detail, payments and teller screens use the same button.
- **v1 changes, all for contrast:** lock-in text and the tab count badges `#f59e0b` (2.1:1) → amber-800; info text `#3b82f6` → info-700; warning modal icon → amber-800; credit chip text `#166534` → success-700. Amount headers now right-aligned and muted cells muted (rule 6). Same pixels: error icon, card / dialog shadows (`--cba-shadow-raised` / `-dialog`, exact values), spinner.
- **Rule-6 disabled-cursor rows left alone:** the shared `:disabled` rule already wins, and the own declaration also styles enabled buttons — deleting it would change those.
- **Not built:** account creation and the image upload get no pin here (creation moves no money; the upload is multipart). They are lifecycle writes for the post-cut-over conversion PR.
- **Flaky accessibility check fixed:** axe identifies grid elements by AG Grid's `comp-id`, which varies between runs; CI's second visual run failed on Charge Caps (L.4b) for it. `a11y.spec.ts` compares entries without the number; known lists normalised (v1 1,039 → 1,009).
- **Colour ratchet 1,585 → 1,530**; account-detail at 0. Lint unchanged (7), unit tests 1465.

## 3b-2 as built (cont. 161, 2026-12-23)

- **Commits:** A `bb9fcae` — `e2e/visual/money-loans.spec.ts` (11 tests): exact bodies for cash repayment, recovery, write-off, waive interest (scope only, and with date + approval), foreclose (linked account and cash, after the quote shows), pay / waive / delete a charge, approve, reject, disburse, undo write-off; reschedule, re-aging, re-amortize and notes checked on their fields (they record a decision, 3b-D1a). Fixtures: submitted, approved and written-off loans; a charge, a foreclosure quote and a pending reschedule request on LN-000102. Record Repayment dialog screenshot. **Whole visual suite 386/386 on it** (Docker, amd64). Harness `b9023a5` (below). B1 `7574233` — codemod, 17 colours, v1-identical. B2 `f2bea17` — the other 21, rule 6, `aria-pressed`, two contrast fixes.
- **3b-D3 was aimed at the wrong thing.** The header buttons already wrap; in the app the page is 1,180 px and fits. The 1,524 px page was the **screenshot harness**: `screenshot.css` makes the shell clip instead of scroll, and a clipped flex item's automatic minimum width is its widest content (the 9-tab bar, which scrolls on its own), not 0. `min-width: 0` on the shell keeps the app's width. Three screenshots changed with it: loan detail, the Record Repayment dialog, and **loan products and treasury placements, whose last action column runs past the card at 1440 px** — a real defect the wider page had hidden (for waves 3c/3d).
- **The red "in arrears" band never showed:** the class is `'status-band--' + status.toLowerCase().replace('_','-')`, which makes `in-arrears` and `closed-obligations_met`; the stylesheet had `--in_arrears` / `--closed_obligations_met`. Removed rather than fixed — red action buttons on a red band would be hard to tell apart, and the arrears banner says it in words.
- **NEW role tokens:** `color-band-pending` / `-approved` / `-foreclosed` (today's values, white text >= 9.6:1); `color-band-text-muted` / `color-band-link` (v1 = today's effective 75 % / 64 % white; v2 90 % / white — the links were under 4.5:1 on v2's indigo band).
- **v1 changes, for contrast:** arrears heading error-600 → error-800 (under 4.5:1 on error-50); Undo Write-Off button amber-800 (white 7:1); paid amounts success-700. The rest are the same pixels (color-mix of tokens for the band's translucent whites and the tile shadow).
- **Screenshots compare with Playwright's default per-pixel tolerance (0.2):** a red-to-darker-red text change passed the v1 comparison unchanged. The loan baselines were rewritten with `--update-snapshots=all` so they match what ships; worth knowing when a colour change "changes nothing".
- **Known accessibility findings:** v2 loan-detail 3 → 0; v1 36 → 35 (the rest are the v1 muted-grey token, phase 4). Colour ratchet 1,530 → 1,492.

## 3b-3 as built (cont. 162, 2026-12-23)

- **Commits:** A `82ce847` — `e2e/visual/money-payments.spec.ts`: exact bodies for New Transfer (with and without a description), Standing Order (start date only; with end date and description), Send Abroad (required fields; every field), Reverse, and an external payment's Mark settled / Mark returned. Payment detail joins the suite (routes `payment-detail`, a completed NGN → USD transfer, and `payment-detail-external`, SWIFT awaiting settlement with submit outcome unknown); a page of payments for 0123456781; screenshots of the list with an account chosen, New Transfer on its confirm step and the Reverse dialog. **Whole suite 408 passed on it**, the 2 failures being the new routes' v1 accessibility entries before they were recorded (additions only; v2 has none). B1 `0684511` — codemod, 73 colours, v1-identical. B2 `0221027` — the other 30.
- **The account pickers debounce on `Date.now()`**, frozen by `openScreen`: each search in a test moves the frozen clock on a second further than the last (`pickAccount`).
- **NEW role tokens** at today's values: `color-fx-text` / `-bg` / `-bg-strong` / `-border` (the FX chip, rate hints, Cross-Currency card) and `color-notice-bg` / `-border` / `-text` (the "sent, awaiting settlement" notice and the settlement banner).
- **v1 changes, for contrast:** amber warning text and modal icon `#d97706` (3.2:1) → amber-800, the processing edge to match; credit amounts success-700. Same pixels: card / dialog shadows, spinner, the FX icon's inline colour (now `var(--cba-color-fx-text)` in the same `style`).
- **Not changed (3b-D4 waits):** amounts still go through `number:'1.2-2'` + the code; the `money` pipe needs the currency's digits first.
- **Colour ratchet 1,492 → 1,389;** the four payments files at 0. Payment baselines rewritten with `--update-snapshots=all`.

## 3b-4 as built (cont. 164, 2026-12-24)

- **Stacked on #423** (money digits), because teller detail's amounts use its `currencyFormat`; rebased onto main once #423 merges.
- **Commits:** A `8b23084` — `e2e/visual/money-ops.spec.ts`, 13 request tests, exact: teller Open Session (the cashier chosen, float, currency upper-cased), Cash In / Cash Out (type, amount, the session's currency, account trimmed, description when typed), Settle & Close (with and without a note), Assign Cashier, Activate, Close Teller; a manual journal (with and without reference and note; GL codes, blank lines left out) and Reverse (to one line of the journal); card settlement Close Batch, Export, a scheme report, Retry release (card-service paths); standing instructions New (the whole form in its order), Edit (sent back whole), Disable / Enable (`?command=`), Delete. Teller detail and standing instructions join the suite (routes `teller-detail`, `admin-standing-instructions`); a reconciliation fixture. **Whole suite 448 passed on it**, plus the new routes' v1 accessibility entries recorded (additions; v2 none). B1 `71bdcbb` — codemod 131, v1-identical. B2 `aaeae04` — the other 35.
- **NEW role tokens** `color-chip-violet-bg` / `-text` (the "outstanding balance" chip). Teller's warning button uses `color-button-warning-bg` (from 3b-1).
- **v1 changes, for contrast:** green text and credit / cash-in amounts success-700 (journal credit amounts were v2 findings), warning icon amber-800, chip text info-700, remove-line icon neutral-400; standing instructions' muted table cells in `text-secondary` — rule 6 made them muted, and `#888` would have been a new v1 finding.
- **3b-D2a:** `aria-pressed` on teller and settlement tabs; journal entries' date and type filters named — its 2 `label` + 1 `select-name` findings gone (v2 9 → 0).
- **3b-D4:** teller detail's session and cash figures in their currency's decimals.
- **Colour ratchet 1,389 → 1,223;** the four screens at 0. **Wave 3b took the eight money screens from 362 hard-coded colours to 0 and pinned 58 writes.**

