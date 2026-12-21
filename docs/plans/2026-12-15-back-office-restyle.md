> **Status:** approved 2026-12-15 (decisions taken as recommended — D1a, D2a, D3a — pending any override). **0a merged** (#301, `df45bf3`). **0b done** — spike on local branch `spike/restyle-0b` (`2ecbe3f`, never merged); findings below (#302, `4010f66`). **0c merged** (#303, `9f3d929`). **1a merged** (#304, `b323d06`) — approach chosen by the user: "1" (shared rules move to the global sheet with their per-component strength kept by `@include strong`). **1b merged** (#306, `d1ed747`, user: "go 1b"). **1c merged** (#307, `d3672f7`, user: "go 1c"). **1d merged** (#308, `c11e9d7`, user: "go 1d"). **1e merged** (#309, `4de1823`, user: "1e" — after "not much changes" in the v2 screenshots). **v2 direction chosen** (user: "1" — "Dense operations" + indigo accent, see below). **Phase 2 planned** (user: "plan phase 2"): [`2026-12-15-restyle-phase-2-primitives.md`](2026-12-15-restyle-phase-2-primitives.md); 2a merged (#310, `5046c81`); 2b merged (#311, `c30c9bb`); 2c merged (#312, `883a58b`); 2d merged (#313, `9eeb4ef`) — phase 2 complete. **Phase 3 planned** (user: "plan phase 3"): [`2026-12-16-restyle-phase-3-screens.md`](2026-12-16-restyle-phase-3-screens.md); 3.0 merged (#314, `7e8460b`); 3a-1 merged (#317, `311709e`); 3a-2 merged (#318, `3a40b2e`); 3a-3a merged (#320, `0dcbe68`); 3a-3b merged (#375, `09f1309`); next 3a-4 (groups + open banking), paused 2026-12-21 for the deposit open items (`2026-12-21-deposit-open-items.md`, user: "Do the 4 items now … then resume at 3a-4").

# Back-office restyle plan: Angular Material 3 + CDK + Aria, AG Grid Community, own tokens

> Status: draft 2026-12-15. User: "merge 296, then Dependabot then restyle plan". The stack was approved and PrimeNG / AG Grid Enterprise excluded in #296 (enforced in CI).
> After approval, copy this to `docs/plans/2026-12-15-back-office-restyle.md` and commit it with the first PR.
> The previous content of this file (the research plan) is done: report at `docs/research/2026-12-15-angular-back-office-ui-refresh.md`.

## Context

- **Complaint:** the back office (`web/`) looks dated and plain. Research found the cause is the design system, not Angular.
- **Decision (#296):** restyle on Angular with Material 3 + CDK + Aria for components and AG Grid Community for grids, skinned with our own tokens. No PrimeNG, no AG Grid Enterprise.
- **What the codebase map found (2026-12-15):**
  1. **Styles are defined twice and emitted 88 times.** `src/assets/styles/_design-system.scss` (555 lines) outputs global classes and is `@use`d by **87 component stylesheets**, so every one of them re-emits the class CSS. `src/styles.scss` (486 lines) defines most of the same classes again. A restyle today would have to change both copies and fight 87 scoped duplicates.
  2. **Tokens are SCSS-only.**
     - `_tokens.scss` has about 110 variables and no CSS custom properties.
     - `styles.scss` exposes only 5 and has hard-coded hex values (`#f1f5f9`, `#dc2626`, `#e5e7eb`).
     - A runtime theme switch is impossible until tokens are CSS variables.
  3. **No way to run screens with fake data, and no visual tests.**
     - E2E has 5 smoke tests against the Vercel preview, and they aren't in the required gate.
     - No `toHaveScreenshot`, no API mocking.
     - `authBypass: true` already skips Keycloak.
  4. **Scale:** `data-table` appears in 64 templates, `modal-backdrop` in 56, `btn-primary` in 80. Shell colours come from `layout/shell/shell.scss:7` (`#040609`) and `layout/sidebar/sidebar.scss:6` (`#0a1628`).
  5. **Budgets:** `anyComponentStyle` is 20 kB warning / 40 kB error. Putting Material theme mixins into `_design-system.scss` would count them once per component, 87 times, so the de-duplication must come first.

## Principles (apply to every PR)

- **One PR per step, each behind the existing gates.** A visual change is never mixed with a behaviour change.
- **Money-moving screens get skin only.** Teller, payments, loan repayment and disbursement, card settlement: no DOM or flow changes during the restyle. Re-evidencing a money flow is the expensive part of any UI change in a bank.
- **Every step is provable by screenshots.**
  - Refactor PRs must show *zero* pixel change.
  - Restyle PRs show reviewed, intended diffs.
- **Change-detection modernisation (signals, OnPush, zoneless) stays out of this programme**, so every diff has one cause.
- **New components still set `ChangeDetectionStrategy.Eager`.** The CI check stays as it is.

## Phase 0 — Safety net (≈ 2–3 dev-weeks), detailed

**PR 0a — visual and accessibility baselines.**
- `web/e2e/support/mock-api.ts`: `page.route('**/api/v1/**')` and `'**/card-api/v1/**'` plus `:8081` paths. Responses come from JSON fixtures in `web/e2e/fixtures/api/`, matched by path. An unknown path returns an empty envelope `{data:{content:[],totalElements:0}}`, so a screen never hangs on a skeleton.
- Add a `visual` Playwright project to `web/playwright.config.ts`:
  - `webServer` runs `ng serve` locally, with no Vercel or backend dependency;
  - `page.clock` fixed;
  - `animations: 'disabled'`;
  - masks for live clocks and the notification bell.
- **Routes:** start with about 25 representative routes covering every phase-3 group. Representative screens:
  - `operations/customers/customers-list`;
  - `accounting/journal-entries`;
  - `operations/loans/loan-detail` (overview and schedule tabs);
  - `operations/payments/payments-list`;
  - `cards/settlement`;
  - dashboard and shell.

  Each later phase adds the routes it touches.
- **Baselines generated in Linux.** Locally via `npm run e2e:visual:update`, which runs in the official `mcr.microsoft.com/playwright` image. In CI, a `Visual regression` job in `web-ci.yml` runs in the same image and is added to the **Web CI gate** `needs:`. Screenshots are platform-specific, so Mac baselines would fail in CI.
- **`@axe-core/playwright` on the same routes.** Today's violations are recorded in `e2e/a11y-known.json`. The job fails only on **new** violations; the known list must shrink to zero by phase 4.
- **Exit:** baselines committed; the job is green twice in a row on CI (proves it isn't flaky).

**PR 0b — spike (throwaway branch, findings written up, not merged).**
- AG Grid Community on Journal Entries and Transactions with a server-side adapter for Spring `Page`.
- Material datepicker and a CDK overlay side sheet, all under zone.js and `Eager`.
- Measure bundle size against budgets.
- Check the Vercel preview with the production CSP for runtime-style or font violations in the console.
- **Exit:** a findings section added to this plan, and go/no-go per library.

### Phase 0b findings (spike, 2026-12-15)

**How it was tested.** A throwaway route `/spike/restyle` (journal lines in AG Grid with the client-side model; customers through AG Grid's Infinite Row Model over Spring `Page`; a Material date-range picker; a CDK overlay side sheet opened by a row click). Production build (`ng build --configuration production`), served locally with **every header from `web/vercel.json`** (so the real CSP), API answered from the phase 0a fixtures, probed in Chromium with Playwright: rows rendered, row click → re-render → sheet, focus, Esc, calendar, CSP violations, console errors.

**Go / no-go**

| Library (all MIT) | Verdict | Evidence |
|---|---|---|
| `ag-grid-community` / `ag-grid-angular` 37.0.0 | **Go** | 10 journal rows + 8 customer rows rendered; Infinite Row Model fetched one Spring page per block (`cacheBlockSize` = page size); `(rowClicked)` re-rendered an `Eager` component under zone.js with no `markForCheck`; themed from our tokens with `themeQuartz.withParams` (font, accent, borders, row height) |
| `@angular/material` 22.3.3 (datepicker, form field) | **Go**, with the two fixes below | range picker opens, `en-NG` dates (`15/11/2026`, Monday first) once `MAT_DATE_LOCALE` is provided |
| `@angular/cdk` 22.3.3 (overlay, portal, focus trap) | **Go** | side sheet from the right with backdrop; focus moved into it (`cdkTrapFocus`); Esc and backdrop close it |
| `@angular/aria` 22.3.3 | Not exercised | try it on the phase 2 combobox |

**Bundle size** (production build)

| | Raw | Transferred |
|---|---|---|
| Initial, before | 455.39 kB | 120.06 kB |
| Initial, with the spike route | 463.57 kB | 123.50 kB (+3.4 kB: chunk splitting, nothing of the libraries) |
| Spike lazy chunk, 5 grid modules | 1.39 MB | 296 kB |
| Same chunk with `AllCommunityModule` | 1.71 MB | 365 kB (+69 kB) |

Inside the chunk: `ag-grid-community` 1,018 kB + `ag-stack` 151 kB + `ag-grid-angular` 54 kB (≈ 1.2 MB raw for the grid); Material datepicker 126 kB, form field 69 kB, CDK overlay 43 kB, button 35 kB, tooltip 20 kB. The 500 kB initial budget is untouched **as long as the grid is only ever imported by lazy routes** — never by the shell or a component used in `main`. Register only the modules a screen uses. Loaded once per session and cached (`immutable` asset caching).

**CSP.** AG Grid injects its theme as 18 `<style>` tags — allowed by today's `style-src 'unsafe-inline'`; if that is ever removed, AG Grid has `styleNonce`. Material and CDK caused no violations; no extra font loads (leave `loadThemeGoogleFonts` off).

**Traps the phase 2 wrapper must handle** (each was hit in the spike)
1. **Granular modules fail quietly.** `cellClass` needs `CellStyleModule`; without it the console shows only "AG Grid: error #200" and the styling is missing. Register per feature, and add `ValidationModule` in development builds only (full messages, not shipped).
2. **AG Grid infers cell types and overrides formatters.** A boolean field rendered as checkboxes and ignored its `valueFormatter`. The wrapper's column helpers (money, date, text, status) set `cellDataType` explicitly.
3. **A theme scoped to a wrapper class doesn't reach pop-ups.** Datepicker, menus, selects and dialogs render in the CDK overlay container under `<body>`; with the Material theme on `.spike-v2` the calendar had no surface. **Phase 1d's `[data-theme="v2"]` goes on `<html>`**, not on a container.
4. **Date locale.** `NativeDateAdapter` follows the browser (US `mm/dd/yyyy`). Provide `MAT_DATE_LOCALE` app-wide. Typing a date by hand wasn't tested: the native adapter parses with `Date.parse`, which doesn't read `dd/mm/yyyy` reliably — phase 2 decides between the native adapter with a custom parser and a date-library adapter.
5. **Server-side row model is Enterprise.** Community's Infinite Row Model is the Spring `Page` adapter; server sorting/filtering means mapping `params.sortModel`/`filterModel` to our query parameters (phase 2).
6. **v37 changed the grid's DOM** (`.ag-center-cols-container` is gone). Tests target `[row-index]` and ARIA roles, not internal classes.

**Production bug found (pre-existing; not caused by the spike).** Angular's critical-CSS step (Beasties) inlines above-the-fold CSS, links `styles.css` as `media="print"` and adds an **inline script** to switch it to `all`. Our CSP (`script-src 'self'`) blocks that script, so **on the live site (`cba-web-nine.vercel.app`, checked 2026-12-15) the global stylesheet never applies on screen**. Today nothing shows: dashboard and journal entries render with **0 pixels different** with and without it, because every component re-emits the shared classes (the duplication 1a removes). The visual suite can't see it either — `ng serve` does no critical-CSS inlining and sends no CSP.

**Consequence: PR 1a as written would break production** — once the classes live only in `styles.css`, the live site renders without them while every check stays green.

**PR 0c — before 1a (approved 2026-12-15: "1, then merge 302"):**
- `angular.json` production: `optimization.styles.inlineCritical: false`, so `styles.css` is an ordinary `<link>` (7.9 kB raw / 2 kB transferred — no measurable render cost). Preferred over allowing the script by CSP hash: Beasties' script text can change with any Angular update, the hash would stop matching without any error in CI, and the bug would come back.
- The visual job tests what ships: serve the **production build** with the `vercel.json` headers (a small static server, as in the spike) instead of `ng serve`, and **fail on any CSP violation**. Baselines regenerated once (expected: identical or near-identical, to be shown in the PR).
- Exit: 0 CSP violations on all 27 screens; baselines reviewed.

## Phase 1 — Foundations (≈ 3–4 dev-weeks), detailed

**PR 1a — remove the duplication. Zero visual change.**
- `_design-system.scss` stops emitting CSS. It becomes `@forward 'tokens'` plus mixins only.
- The shared classes live once, in global `styles.scss`, merged from the two copies.
- The 87 component `@use` lines keep compiling unchanged, because the module still forwards tokens.
- **Proof:**
  - pixel-identical baselines;
  - total CSS emitted drops (report the before/after kB);
  - all 1,226 tests pass.

  This follows the Session 78/82 lesson already in CLAUDE.md (components extend global classes, never redefine them).

**1a as built (2026-12-15).** A plain move would have changed which rule wins in **341 places across 68 components** (found by comparing every shared rule with every component rule on the same property, checked against each component's parsed template): component rules had been written against the per-component copies' extra specificity (Angular's scoping attribute adds one class per selector part). User chose option 1: the shared rules move to `_shared-classes.scss`, loaded once by `styles.scss`, and each body is wrapped in `@include strong` (`_strength.scss`: `:not(._)` per selector part — the same +1). Proof: the new global sheet equals the old shared rules rule-for-rule (111/111: selectors strengthened, declarations and order identical; 5 keyframes byte-equal); cross-component reach checked over the real component nesting — one change (account-algorithms: a disabled primary button gets the not-allowed cursor like every other screen); 54/54 visual + axe on the production build. All JS+CSS 3,197 → 2,273 kB (−29%). The 341 never-applied component declarations are listed for phase 3 in `docs/research/2026-12-15-restyle-overridden-component-styles.md`.

**PR 1b — tokens become CSS variables. Zero visual change.**
- `_tokens.scss` additionally emits `:root { --cba-* }` for every token.
- The global classes and the shell/sidebar/topbar switch to `var(--cba-*)`.
- Hard-coded hex values in `styles.scss` become tokens.
- SCSS variables stay, for Sass maths and functions.
- **Proof:** pixel-identical baselines.

**1b as built (2026-12-15).**
- `_css-variables.scss` emits every token as `--cba-<name>` (`meta.module-variables`, so a new token appears without a second list; breakpoints left out — `var()` can't be used in a media query), once, in `styles.scss` `:root`: 136 variables, 4.8 kB raw / 1.4 kB gzipped in the global sheet.
- Since 1a the hard-coded colours were in `_shared-classes.scss`, not `styles.scss`. Every colour, shadow and overlay literal there (65 declarations) is now `var(--cba-*)`. 34 new tokens hold their **exact** values (neutral cool greys, success-700/200, error-800, info-700, amber, indigo, skeleton, row hover, overlay, two shadows, spinner tracks); the shell's translucent whites became role tokens (`$color-shell-*`) because the v2 shell changes them as a set.
- `styles.scss` base rules, shell, sidebar, topbar and notification bell read `var(--cba-*)` only. The five older names (`--color-primary`, `--color-text`, `--color-muted`, `--bg-card`, `--color-error`) stay, now `var(--cba-…)`, for the 87 component stylesheets.
- **Found:** screens reference ~20 CSS variables that were never defined (`--color-border`, `--bg-surface`, `--border`, `--bg-hover`, …), so those borders and fills don't render today. Defining any un-prefixed name would change those screens — the reason for the `--cba-` prefix. Listed for phase 3 in the overridden-styles research note.
- Proof: unit 1226/1226; 54/54 visual + axe on the production build (amd64).

**PR 1c — token source of truth (DTCG 2025.10 JSON + Style Dictionary).**
- `web/design-tokens/*.tokens.json` generates `_tokens.generated.scss` and `tokens.css` through an `npm run tokens` step, run in CI before the build. The new dev dependency `style-dictionary` is Apache-2.0.
- This is where a Stitch DESIGN.md export will plug in later.
- **Proof:** pixel-identical baselines.

**1c as built (2026-12-15).**
- `web/design-tokens/*.tokens.json` — 9 DTCG files (typography, color, space, radius, shadow, size, breakpoint, motion, z-index), 141 tokens converted by script from the 1b `_tokens.scss` (values, comments → `$description`, 8 aliases → `{…}` references). `scripts/build-tokens.mjs` (Style Dictionary 5.8.0) generates `_tokens.scss`; `npm run tokens` / `tokens:check`; CI step **Design tokens up to date**.
- **Deviation from the plan, on purpose:** no `tokens.css` and no build-time generation. The generated SCSS is **committed** and CI checks it for drift — so `ng serve`, `ng test`, the IDE, Vercel and the visual Docker run need no extra step, and a `tokens.css` would only duplicate the `--cba-*` variables `_css-variables.scss` already emits from the generated SCSS. Add one when something outside the Angular build (partner portal, a design tool) needs it.
- Values stay CSS strings (DTCG 2025.10's colour/dimension objects can come when a tool needs them); names are the token key so nothing downstream renames.
- `glob` 13 bundled by Style Dictionary had two moderate advisories; override `@bundled-es-modules/glob` → `glob ^14.0.9` keeps `npm audit` at 0.
- **Proof: the production build is byte-identical to `main`** (all 36 files, `diff -r`); token order and values compared through Sass (141/141); drift and duplicate-key failures shown; unit 1226/1226.

**PR 1d — the v2 look behind `[data-theme="v2"]`.**
- Install `@angular/material`, `@angular/cdk` and `@angular/aria` (22.x).
- The Material 3 theme is set **once** in `styles.scss` and mapped onto our CSS variables.
- v2 token values, per decision D1:
  - softened shell;
  - OKLCH palette with status roles;
  - type scale with tabular figures for amounts;
  - 8 px radius;
  - one filled primary per view;
  - fewer borders;
  - visible focus ring (2 px, 3:1);
  - skeleton loaders.
- **Theme switch:** `environment.theme` defaults to `v1`; a preview build defaults to `v2`; `?theme=v2` works in non-production builds.
- **Visual job:** keeps the v1 baselines and adds a v2 set.
- **Exit:** v2 baselines reviewed and accepted by you; production unchanged.

**1d as built (2026-12-15).**
- **v2 = the same `--cba-*` variables with other values**, under `html[data-theme="v2"]`. Source `web/design-tokens/themes/v2.tokens.json` (56 overrides at the base paths) → generated `_tokens-v2.scss` → `css-variables.emit-v2`. The build fails if a v2 token isn't a base token.
- **19 role tokens added to the base with today's exact values** (`color-shell-bg`, `color-divider(-strong)`, `color-input-border`, `color-table-header-bg`, `color-button-secondary-bg`, `color-focus-ring`, `radius-control(-sm)`, `radius-surface`, `radius-dialog`, `space-table-cell-y/x`, `text-page-title`, `font-weight-page-title`, `letter-spacing-page-title`, `font-variant-numeric-table`, `shadow-button-secondary`, `shadow-topbar`); the shared classes, sidebar and top bar now read them. `inherit` / `none` mean "no change" in v1.
- **v2 values (D1a):** slate shell `oklch(0.29 0.028 257)`; light content area; OKLCH status roles, every text/fill pair ≥ 4.5:1; muted text 6.0:1 (v1 3.5:1); input border 3.1:1 (WCAG 1.4.11; v1 1.2:1); 8 px controls; compact tables (0.5 rem rows) with tabular figures; outlined secondary button (one filled primary per view); hairline elevation instead of blurred borders; 2 px focus ring (`_theme-v2.scss`, the only v2 rules a token can't express).
- **Material 3 / CDK / Aria 22.3.3 installed; theme only.** `mat.theme` once on `html` in `styles.scss`, system tokens mapped onto ours with `mat.theme-overrides` — emits `--mat-sys-*` only, so nothing renders differently until phase 2 imports a component.
- **Theme switch:** `core/theme/theme.ts` sets `data-theme` on `<html>` before bootstrap. Production: v1, URL ignored. Preview (`NG_APP_THEME=v2` on the preview `vercel build`; `generate-env.js` refuses it when `VERCEL_ENV=production`): v2 + `?theme=v1|v2`. Development: v1 + switch. The choice is kept per tab (`sessionStorage`) and `?theme=` is removed from the address bar (left in, it broke the exact-match Dashboard link's active state — found in the v2 screenshots).
- **Visual suite:** projects `v1` (unchanged baselines and known list) and `v2` (`__screenshots__/v2/`, `a11y-known-v2.json`), one build `--configuration production,visual` (the production environment with the switch on). **v1: 27/27 pixel-identical to `main`.** **v2 axe: 323 known vs 829 in v1** (colour contrast 808 → 302; the 21 label findings need the phase 2 form controls).
- **What v2 changes on screen today is modest** (0.5–11 % of each screen outside the sidebar): most screens' own stylesheets still use compile-time `$tokens`, which phase 3 converts screen by screen. The shell, shared classes (buttons, cards, tables, modals, forms, badges) and every `var(--color-*)` use follow v2 now.
- Cost: +2.0 kB transferred on the initial load (styles 3.41 → 5.19 kB, mostly Material's 165 system variables).

**PR 1e — screens follow the theme (added 2026-12-15, user: "1e").** Reviewing 1d you saw little change: v2 reached only `var()` uses — 1,102 in the screens against 2,686 compile-time Sass `$tokens` and 1,778 hard-coded colours.
- Every `$token` in the 91 screen stylesheets became `var(--cba-*)` (2,691 uses, 32 files, by script). Proof: each stylesheet compiled before and after, every `var(--cba-x)` replaced by its v1 value → **identical CSS, 0 mismatches**; v1 screenshots 27/27 pixel-identical. No `$token` was used in arithmetic, a Sass function, an `@` rule or a local variable (checked first), so nothing needed special handling.
- Guard: `npm run tokens:check` (CI) fails on a Sass `$token` under `src/app`, naming file, line and fix; `$bp-*` stays allowed (media queries).
- Result: v2 axe findings **323 → 137** (v1 829). Visible v2 change still 1–16 % per screen: **the v2 values themselves are too close to v1** — the reach problem is solved; the direction is the next decision.

**v2 direction — chosen 2026-12-15 (user: "1").** Three directions were rendered on the dashboard, customers list, trial balance and loan detail (throwaway overrides on the real build): A "Calm ledger" (light shell, airy), B "Modern fintech" (indigo, rounded, soft depth), C "Dense operations" (compact, square, ruled). Recommended and chosen: **C with B's indigo accent**, smallest text kept at 12 px.
- Why: back-office staff scan long lists all day; A and B (spacing × 1.25) pushed the dashboard's Status/Time columns and the loan header's Foreclose button past the right edge at 1440 px — C fits everything (one-line names, all loan tabs).
- Values (`themes/v2.tokens.json`, 77 overrides): charcoal shell `oklch(0.23 0.012 260)`; indigo primary `oklch(0.48 0.2 275)` (white on it 7.0:1) for primary buttons, links, focus ring and an indigo-tinted active nav item; spacing scale × 0.75; 4 px corners; hairline outlines instead of shadows; dense table rows (0.35 rem); 13 px list text; status/text colours as in 1d.
- Result: v2 changes a median 15 % (max 35 %) of each screen outside the sidebar; v2 axe findings **141** (v1 829; restrained v2 137 — the slightly darker content area adds 4 colour-contrast findings); v1 still 27/27 pixel-identical.
- This replaces D1a's "8 px radius, restrained" values; the plan's other D1 items (tabular figures, one filled primary, visible focus ring, fewer borders) stand.

## Phases 2–4 — roadmap (each gets its own short plan when reached)

| Phase | Scope | Effort |
|---|---|---|
| 2. Shared primitives | `cba-data-grid` wrapper (AG Grid Community, server-side `Page` adapter, density, tabular numerals; customer text rendered through Angular templates, never string cell renderers, which prevents XSS), side sheet, form fields, datepicker, combobox; optional ⌘K command palette | 4–6 wk |
| 3. Screens by risk | (a) dashboard, customers, accounts → (b) money flows, **skin only** → (c) GL, cards and settlement, reports → (d) admin and system long tail. Modal-to-side-sheet conversions as separate per-screen PRs | 12–16 wk |
| 4. Cut-over | Production → v2; delete v1 tokens; known axe list at zero; WCAG 2.2 AA audit and conformance statement; one icon set; self-hosted fonts (removes the duplicate Instrument Sans load in `index.html:8` + `styles.scss:4`), tighter `font-src` | 2–3 wk |

**Total:** about 23–32 developer-weeks, or 3–4 calendar months with 2 developers.

## Decisions for you (answer when approving; my recommendation is first)

- **D1 — visual direction for v2.**
  - **a (recommended):** I draft it from the research's evidence: dimmed slate sidebar instead of near-black, light content area, 8 px buttons, compact table density, restrained colour.
    - You review it on the preview via the v2 baselines before any screen work.
    - Why: it unblocks phase 1 now, and every value is a token, so changing it later costs one JSON edit.
  - b: a Stitch design pass first. The Stitch connection is broken (its host has no DNS record), so you would export DESIGN.md by hand. Adds 1–2 weeks of waiting.
- **D2 — accessibility.**
  - **a (recommended):** WCAG 2.2 AA as a product commitment. axe blocks new violations from phase 0; audit and statement at phase 4.
    - Why: bank procurement asks for it, and retrofitting later costs more than gating now.
  - b: best effort, no gate.
- **D3 — who sees v2 before cut-over.**
  - **a (recommended):** preview deployments and `?theme=v2` outside production only. No production opt-in.
    - Why: a teller must never see two looks during one shift; a single, dated cut-over is easier to support and to audit.
  - b: a production pilot group via a feature flag.

## Verification (every PR)

- `CI=true npx ng test --no-watch` (1,226 tests), `npm run build`, and `npm run check:change-detection` all pass.
- The visual job:
  - pixel-identical for refactor PRs (0a/1a/1b/1c);
  - reviewed diffs only for restyle PRs.
- axe reports no new violations; `npm audit` clean; the excluded-packages check passes. Material, CDK, Aria and AG Grid Community are all MIT.
- Vercel preview checked in a browser: no CSP errors in the console.
- Docs gate on every PR: cba-log entry, CLAUDE.md updates (styling section, component map), and the docs gate grep proof line.
