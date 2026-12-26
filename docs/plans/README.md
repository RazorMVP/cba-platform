# Implementation plans

Every change that goes through plan mode has its approved plan kept here, one file per plan, named `YYYY-MM-DD-<topic>.md` (the approval date). Plan mode itself writes to a single file outside the repo (`~/.claude/plans/<random-name>.md`) and overwrites it with the next plan, so this folder is the durable copy.

**Rule:** once a plan is approved, copy it here and commit it with the PR that implements it. Keep the body verbatim; add a status line at the top and update it when the work merges.

| Approved | Plan | PR | Merge commit |
|---|---|---|---|
| 2026-10-13 | [GL posting 2c — IFRS 9 impairment, write-off, CBN reserve](2026-10-13-gl-posting-2c-ifrs9-impairment.md) | #145 | `73d209f` |
| 2026-10-13 | [card-service — Keycloak realm roles](2026-10-13-card-service-realm-roles.md) | #148 | `2540fea` |
| 2026-10-14 | [GL posting 2d — interest waivers + LOANS opening balances](2026-10-14-gl-posting-2d-interest-waivers.md) | #149 | `298975a` |
| 2026-10-14 | [Reports API ↔ web contract](2026-10-14-reports-api-contract.md) | #151 | `1960dcf` |
| 2026-10-14 | [Backend → card-service service token](2026-10-14-backend-card-service-token.md) | #152 | `a894869` |
| 2026-10-15 | [Backlog 11 — card-service internal endpoints auth](2026-10-15-backlog-11-card-internal-auth.md) | #153 | `d866430` |
| 2026-10-15 | [Backlog 12 — card-service → backend token + balance endpoint](2026-10-15-backlog-12-card-backend-token.md) | #154 | `0ba2ff5` |
| 2026-10-15 | [Card approvals reserve funds (atomic hold)](2026-10-15-card-holds-reservation.md) | #154 | `0ba2ff5` |
| 2026-10-15 | [Merge #154, clear the Dependabot alerts](2026-10-15-dependabot-alerts.md) | #155, #154, #156 | `c50a95e` |
| 2026-10-19 | [Backlog 18 — partner-portal React Router 6 → 7](2026-10-19-backlog-18-react-router-7.md) | #183 | `bdc5a5d` |
| 2026-10-19 | [Backlog 16 + 6 — backend rate limiter on verified identity and the partner's tier](2026-10-19-backlog-16-6-rate-limit.md) | #188 (replaced #187) | `afabb47` |
| 2026-10-21 | [Backlog 20 — card-service rate limiter on the verified caller](2026-10-21-backlog-20-card-rate-limit.md) | #189 | `c69b860` |
| 2026-10-22 | [Backlog 15a — card clearing posts to the GL](2026-10-22-backlog-15a-card-clearing-gl.md) | #194 | `6bcd9d4` |
| 2026-10-23 | [Backlog 15b — card interchange income, scheme fees and the scheme cash leg](2026-10-23-backlog-15b-card-interchange-settlement.md) | #195 | `88e9bf7` |
| 2026-10-27 | [Merge #207 — web dependency security fix](2026-10-27-merge-207-web-deps.md) | #207 | `3a689ef` |
| 2026-10-28 | [Docs sites — clear the 12 new Dependabot alerts](2026-10-28-docs-sites-deps.md) | #208 | `aa4bb86` |
| 2026-10-28 | [Web app — Angular 21 → 22](2026-10-28-angular-22-upgrade.md) | #209 | `0482f3c` |
| 2026-11-02 | [Backlog 21 — card scheme settlement files](2026-11-02-scheme-settlement-files.md) | #220 | `0a10e36` |
| 2026-11-02 | [Backlog 5 — enforce card controls](2026-11-02-card-controls.md) | #222 | `f5dfdfa` |
| 2026-11-03 | [Backlog 13 — Open Banking consent binding](2026-11-03-open-banking-consent-binding.md) | #224 | `53a7bb0` |
| 2026-11-06 | [Backlog set 1 — 24, 23, 3, 17, 10](2026-11-06-backlog-set-1.md) | A #226 · B #227 · C #228 | `3aa9410` · `c0d1b89` · `92ae99a` |
| 2026-11-09 | [Backlog set 2 — 1, 15c, 4 (TLV), 15d (tolerance)](2026-11-09-backlog-set-2.md) | A #237 · B #239 · C #238 · D #236 | `1e5f4d6` · `9c84761` · `9bc9e31` · `5a6630e` |
| 2026-11-13 | [Backlog set 3 — 15d (partial refunds, fees, reconciliation) + 15c (wallet limits)](2026-11-13-backlog-set-3.md) | A #243 · B #242 · C #244 · D #241 | `4d3537c` · `7d805c6` · `d3ebba8` · `2ad02ac` |
| 2026-11-16 | [Backlog 2 — card numbers encrypted at rest (B) and in acquirer files (C)](2026-11-16-backlog-2-card-secrets.md) | B #254 · C #255 | `38710ab` · `3001968` |
| 2026-11-17 | [Backlog 19 — partner portal reaches its API through a same-origin `/api` path](2026-11-17-backlog-19-portal-api-path.md) | #258 | `7e1d234` |
| 2026-11-17 | [Backlog 9 — drop SonarCloud, enforce the 70% backend coverage rule with JaCoCo](2026-11-17-backlog-9-coverage-gate.md) | #260 | `2342f4b` |
| 2026-12-15 | [Back-office restyle — Angular Material 3 + CDK + Aria, AG Grid Community, own tokens (phases 0–4)](2026-12-15-back-office-restyle.md) | 0a #301 · 0b #302 (spike not merged) · 0c #303 · 1a #304 · 1b #306 · 1c #307 · 1d #308 · 1e + v2 direction #309 | `df45bf3` · `4010f66` · `9f3d929` · `b323d06` · `d1ed747` · `d3672f7` · `c11e9d7` · `4de1823` |
| 2026-12-15 | [Restyle phase 2 — shared primitives: data grid, side sheet + dialog, form fields + datepicker, combobox](2026-12-15-restyle-phase-2-primitives.md) | 2a #310 · 2b #311 · 2c #312 · 2d #313 | `5046c81` · `c30c9bb` · `883a58b` · `9eeb4ef` |
| 2026-12-16 | [Restyle phase 3 — screens by risk: skin every screen, convert the non-money ones to the phase 2 building blocks](2026-12-16-restyle-phase-3-screens.md) | 3.0 #314 · 3a-1 #317 · 3a-2 #318 · 3a-3a #320 · 3a-3b #375 · 3a-4a #406 · 3a-4b #408 | `7e8460b` · `311709e` · `3a40b2e` · `0dcbe68` · `09f1309` · `eff3988` · `1fd4ac9` |
| 2026-12-16 | [Customer name search through a blind index (HMAC tokens, separate key, global search too)](2026-12-16-customer-name-blind-index.md) | #323 | `987df0e` |
| 2026-12-17 | [Audit log: record facts, never entities (no personal data or secrets)](2026-12-16-audit-log-personal-data.md) | #324 | `5ec8c55` |
| 2026-12-17 | [Decision reasons out of the audit log — erasable records (R.1)](2026-12-17-decision-reasons.md) | #328 | `2be7884` |
| 2026-12-17 | [References from database sequences, not the clock or memory (2.1)](2026-12-17-reference-sequences.md) | A #329 · B #330 | `ad6199d` · `c60fc9b` |
| 2026-12-17 | [Harden every Kubernetes pod — non-root, read-only root filesystem, Pod Security "restricted" (H.1)](2026-12-17-k8s-pod-hardening.md) | A #332 · B #333 | `fb90dbc` · `04874e3` |
| 2026-12-19 | [New records start in the bank's own currency, not USD; accounts follow their product (C.1)](2026-12-19-c1-bank-currency-defaults.md) | C.1a #376 · C.1b #377 | `c4c6fd0` · `911141a` |
| 2026-12-19 | [The dashboard shows each currency separately, never one mixed total (C.2)](2026-12-19-c2-dashboard-per-currency.md) | #378 | `b3a21e0` |
| 2026-12-19 | [Open Banking reports every card amount in the card's real currency (C.3)](2026-12-19-c3-open-banking-card-currency.md) | #379 | `5eb9f25` |
| 2026-12-19 | [Fixed deposit, recurring deposit and share accounts can be opened (A.1)](2026-12-19-a1-term-deposit-share-accounts.md) | #380 | `f131202` |
| 2026-12-19 | [The bank's day in the backend and card-service (Z.1, Z.2), term deposits on the deposit-account engine (A.2), card-service without USD (C.4)](2026-12-19-z1-z2-bank-day-a2-c4.md) | #381, #382, #383, #389 | `c39a630`, `7149aa4`, `a8ac009`, #389 squash |
| 2026-12-21 | [GL posting PR 3 — term deposits on the deposit-account engine (3a–3f)](2026-12-21-gl-pr3-term-deposits.md) | 3a: #391, 3b: #393, 3c: #394, 3d: #395, 3e: #396, 3e-2: #397, 3f: #398 | `59a3060`, `6760ba4`, `f3964dc`, `e0a7272`, `73d9107`, `6106ae2`, `fdd3e66` |
| 2026-12-21 | [T.2 — a till session belongs to its cashier](2026-12-21-t2-till-ownership.md) | #392 | `03f390b` |
| 2026-12-21 | [GL posting PR 3e — recurring deposits on the deposit-account engine](2026-12-21-gl-pr3e-recurring-deposits.md) | 3e: #396, 3e-2 (R6a screens): #397 | `73d9107`, `6106ae2` |
| 2026-12-21 | [Deposit open items — WHT on savings interest, periodic interest payout, rate charts, instalment reminders](2026-12-21-deposit-open-items.md) | W: #400 · W-2: #401 · P: #402 · P-2: #403 · R: #404 · N: #405 | `34e9104`, `b67c57c`, `48ab118`, `2995a1f`, `700ce1c`, `f7b034c` |
| 2026-12-22 | [G.1 — group collections and GLIM](2026-12-22-g1-group-collections-glim.md) | G1a: #409 · G1b: #412 · G1b-2: built | `84743ae`, `05c1b23` |
| 2026-12-23 | [L.1 — loan instalments in whole minor units](2026-12-23-l1-schedule-whole-minor-units.md) | #413 | `bce1873` |
| 2026-12-23 | [L.2 — payoff quotes and loan charges in whole minor units; percentage charges calculated](2026-12-23-l2-payoff-and-charges-whole-minor-units.md) | #415 | `3829c67` |
| 2026-12-23 | [L.3 — lock the loan row on every money path; version the schedule rows](2026-12-23-l3-loan-row-lock.md) | #416 | `7a92402` |
| 2026-12-23 | [L.4 — CBN loan-fee caps as configurable, dated rules](2026-12-23-l4-configurable-fee-caps.md) | L.4a: #418 · L.4b: #419 | `78afe11` · `b137dda` |
| 2026-12-23 | [Restyle wave 3b — money screens, skin only](2026-12-23-restyle-wave-3b-money-screens.md) | 3b-1 merged #420 `170b540`; 3b-2 merged #421 `e567178`; 3b-3 merged #422 `8bb2c4f`; money digits merged #423 `ef3ea58`; 3b-4 merged #424 | `f0e2172` |
| 2026-12-24 | [Restyle wave 3c — GL, cards, reports, treasury (contracts first)](2026-12-24-restyle-wave-3c-gl-cards-reports-treasury.md) | 3c-0 merged #425 `64a7962`; 3c-1a merged #426 `13a0597`; 3c-1b merged #427 `8f2ef82`; 3c-2a merged #428 `500ab4f`; 3c-2b (treasury restyle) in review | |

**Not here:** work done without an approved plan, including the overdue fix (#150, `f3f22fe`) and everything before 2026-10-13. Plans from those sessions weren't kept. `cba-log.md` is the record for them.
