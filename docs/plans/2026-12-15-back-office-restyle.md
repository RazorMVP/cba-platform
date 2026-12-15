> **Status:** approved 2026-12-15 (user approved the plan; decisions taken as recommended — D1a, D2a, D3a — pending any override). Phase 0a in progress (`feat/web-visual-baselines`). Phases 0b–4 not started.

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

**PR 1b — tokens become CSS variables. Zero visual change.**
- `_tokens.scss` additionally emits `:root { --cba-* }` for every token.
- The global classes and the shell/sidebar/topbar switch to `var(--cba-*)`.
- Hard-coded hex values in `styles.scss` become tokens.
- SCSS variables stay, for Sass maths and functions.
- **Proof:** pixel-identical baselines.

**PR 1c — token source of truth (DTCG 2025.10 JSON + Style Dictionary).**
- `web/design-tokens/*.tokens.json` generates `_tokens.generated.scss` and `tokens.css` through an `npm run tokens` step, run in CI before the build. The new dev dependency `style-dictionary` is Apache-2.0.
- This is where a Stitch DESIGN.md export will plug in later.
- **Proof:** pixel-identical baselines.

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
