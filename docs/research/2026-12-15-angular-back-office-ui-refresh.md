# Restyle the back office, keep Angular

**The case for leaving Angular is not overwhelming. It is weak.** The back office looks dated because of its design system: a near-black shell next to pure-white cards, pill buttons on every action, hand-built tables and modals everywhere. The framework is not the cause, and all of that can be fixed on Angular 22. Angular now ships yearly majors with 24 months of support (v22 is supported until June 2028), a stable first-party headless accessibility layer (Angular Aria), and the Vitest runner the app already uses. Rewriting ~95 screens would mean re-proving every money-moving flow, for a goal that a restyle meets at a fraction of the cost.

The recommendation is to restyle in place:

- **Angular Material 3 + CDK + Angular Aria** (MIT, Google-maintained, released the same day as Angular), skinned with your own Stitch tokens.
- **AG Grid Community** (MIT) as the data grid for operational screens, with **AG Grid Enterprise** ($999 per developer, perpetual) bought later only if a screen needs in-grid grouping, totals or master-detail.
- **PrimeNG 22 ruled out as the foundation.** It is commercial "PrimeUI License" software that needs a licence key, which I verified from the published package itself.

The existing CSP in `web/vercel.json` already accepts this stack unchanged. The restyle runs in five phases of roughly **23–32 developer-weeks** in total. For comparison, a consultancy estimates a rewrite of a mid-size app at **4–6 months for a team of 4–6 developers**.

## Changing frameworks fixes the look by rebuilding everything underneath

The evidence gives no reason to leave Angular in 2026.

**Angular's support got longer and more predictable.** Angular now ships a major every 12 months and supports each one for 24 months: 12 active, then 12 LTS. **v22 (released 2026-06-03) stays supported until June 2028** ([angular.dev releases](https://angular.dev/reference/releases)). The team has already done a cross-major `ng update` on this codebase (21 → 22), so the upgrade path is proven. From here on it costs one upgrade a year instead of two.

**Angular is converging with React, not falling behind it.** In 2026 it has stable zoneless change detection, stable Signal Forms, Vitest as its primary test runner, and **Angular Aria promoted to stable in v22** ([Angular roadmap](https://angular.dev/roadmap)). I checked the `@angular/aria` 22.3.3 package exports. It ships accordion, combobox, **grid**, listbox, menu, tabs, toolbar and tree patterns ([npm @angular/aria](https://registry.npmjs.org/@angular/aria)). That is the same split shadcn/ui gets from Radix: accessible behaviour from a library, appearance from your own styles. The main architectural reason to want React's "modern look" therefore now exists natively in Angular.

**The developer-sentiment data does not favour a move either:**

- State of JS 2025 (13,002 responses) found "no change in usage rankings" among front-end frameworks.
- React **tops the pain-point list** in that survey ([State of JS 2025](https://2025.stateofjs.com/en-US/libraries/front-end-frameworks/)).
- React's Stack Overflow "admired" score reportedly fell from about 62% to 52% ([Pagepro summary of SO 2025](https://pagepro.co/blog/react-tldr/stack-overflow-2025-react-and-next-js-grow-in-use-drop-in-admiration/)).

React's new Linux Foundation governance is a real strength ([Linux Foundation](https://www.linuxfoundation.org/press/linux-foundation-announces-the-formation-of-the-react-foundation)). But governance is not a reason to rewrite a working product.

**Banks are not leaving modern Angular.** The bank-side evidence is thin and mostly vendor case studies. In it, banks run internal apps on Angular: a North American retail bank's sales, credit and operations apps ([PalTech](https://www.pal.tech/case_study/paltech-reengineered-a-retail-banks-internal-apps-to-eliminate-silos-and-slash-infrastructure-costs/)), and MB Bank's admin app on Angular plus Spring Boot, the same shape as this platform ([AHT Tech](https://www.arrowhitech.com/casestudy/21322/)). The finance migrations *away* from Angular that I found left the end-of-life **AngularJS 1.x** ([Opcito](https://www.opcito.com/case-studies/ui-transformation-from-angularjs-to-react)), which is not your situation.

**The cost asymmetry decides it.** Practitioners report that in incremental migrations "the last 10% took 30% of the time". The rarely used admin screens carry the most hidden knowledge and the fewest tests ([HelloPeople](https://hellopeople.com.au/blogs/angularjs-to-react-migration-case-study)). Your long tail of system screens (DataTables, Surveys, Tax Groups, Credit Bureau, Account Number Formats) fits that profile exactly. A consultancy puts a 50–100-component migration at **4–6 months with 4–6 developers** ([CC Conceptualise](https://www.conceptualise.de/en/blog/angular-to-react-migration-enterprise)). That figure does not include rebuilding 1,145 TestBed-based tests, or re-evidencing teller cash, transfers, card settlement and GL screens.

One framing helps here. Changing the look is "growing the canopy"; leaving the framework is "growing the roots" ([evanliu.dev](https://evanliu.dev/stories/migrate-to-react/)). Your problem is entirely canopy. Your April 2026 React experiment almost certainly looked better because of its design system (tokens, spacing, components), not because of React. I did not examine that prototype's code, so treat this as inference. It is strongly supported by the fact that its ingredients (Tailwind-style tokens, headless primitives, a styled component set) are all available on Angular.

**The honest cost of staying.** The app's zone.js-plus-`Eager` architecture is now Angular's *legacy* path: the defaults moved to OnPush and zoneless ([Angular roadmap](https://angular.dev/roadmap)). That debt can be paid down screen by screen while keeping the tests. No deprecation deadline for zone.js was found. One small dependency risk: **keycloak-angular has a single maintainer** ([Snyk](https://snyk.io/advisor/npm-package/keycloak-angular)). It is a thin wrapper over `keycloak-js`, so the fallback is a small change, not a framework change.

## PrimeNG 22 is commercial: the package itself confirms it

The two research notes disagreed. One said PrimeNG moved to a commercial licence at v22; the other listed PrimeNG 22.1.6 as MIT. **The commercial reading is correct.** I checked it four ways:

- **npm licence field.** `npm view primeng@22.1.6 license` and `npm view primeng@22.0.0 license` both return **`SEE LICENSE IN LICENSE.md`**, not `MIT`. `@primeuix/themes` 3.1.1 returns the same.
- **The licence file in the published package.** I unpacked the `primeng-22.1.6.tgz` tarball. Its `LICENSE.md` opens: **"# PrimeUI License … This package is part of PrimeUI, a family of commercial UI libraries by PrimeTek Informatics."** It also states: "A valid license key is required to use this software … A missing, invalid, or expired key may cause the software to display a license notice" ([unpkg primeng@22.1.6/LICENSE.md](https://unpkg.com/primeng@22.1.6/LICENSE.md)).
- **The licence-checker dependency.** `npm view primeng@22.1.6 dependencies` lists **`@primeui/license-manager`**. The 21.1.10 release does not ([npm primeng](https://registry.npmjs.org/primeng)).
- **The older licence file.** The 21.1.10 tarball's `LICENSE.md` opens with "PRIMENG COMMUNITY VERSIONS LICENSE — The MIT License".

The note that said "MIT" cited a GitHub copy of the licence file whose text matches the **21.x** package, not what npm ships for 22.x. That explains the error. One more check closes the obvious escape route. **PrimeNG 21.1.10 declares a peer dependency of `@angular/core ^21.0.7`**, so "stay on free PrimeNG 21" is not available on Angular 22.

The commercial terms, from PrimeUI's own pages:

- **Price:** **$799 per developer list, $599 launch price ending 31 Dec 2026**. Perpetual, with one year of updates; "Extend Updates for 1 Year" costs $399 per developer; renewals rise at most 5%. Public-sector bodies are excluded from the free Community licence ([primeui.dev/pricing](https://primeui.dev/pricing)).
- **Free tier:** limited to organisations under $1M revenue, fewer than 5 developers and fewer than 10 employees ([PrimeNG 22.1.6 LICENSE.md](https://unpkg.com/primeng@22.1.6/LICENSE.md)). Any licensed bank exceeds that.
- **Seats:** contractors need seats; CI servers do not.
- **Missing key:** without a valid key, the software "shows a license notice in development and in deployed applications" ([primeui.dev/licenses/commercial](https://primeui.dev/licenses/commercial)).
- **Redistribution:** letting third parties develop with the software requires a separate **OEM licence**.

**Why this rules PrimeNG out as your foundation.** The money is not the problem; the risks are:

- **Operational risk.** If the licence key is missing in one build pipeline, a licence banner appears in front of tellers in production. That becomes a change-management incident tied to a secret in a public repository.
- **Vendor risk.** This is PrimeNG's **third licence regime in ten years**: Apache-2.0, then MIT, then PrimeUI commercial ([npm primeng](https://registry.npmjs.org/primeng)). In vendor due diligence, a supplier that has re-licensed once will be assumed likely to do it again.
- **Distribution risk.** You sell this platform to banks. The OEM clause means the licence question changes as soon as a client's developers extend the UI.

## Angular Material, CDK and Aria give the most durable foundation

The deciding factors for a banking product are five: licence stability, speed of support for new Angular releases, accessibility behaviour, how far the look can be customised, and fit with the zone.js + `Eager` setup and the CSP. All shortlisted libraries work under zone-based change detection: they reference `NgZone` and none requires zoneless ([npm @angular/core peers](https://registry.npmjs.org/@angular/core)). The differences are elsewhere.

| Option | Licence (verified on npm) | Angular 23 ready today? | Fit for your look | Expert verdict |
|---|---|---|---|---|
| **Angular Material 3 + CDK + Aria** | MIT ([npm](https://registry.npmjs.org/@angular/material)) | Yes: peers `^22 \|\| ^23`, released the same day as Angular | Token-themable; Aria and CDK are unstyled, so your Stitch skin stays | **Recommended** |
| Spartan/ui (shadcn style) | MIT ([npm](https://registry.npmjs.org/@spartan-ng/brain)) | No: capped `<23.0.0` | Excellent, but requires **Tailwind v4**, so a second styling system | Attractive, but too young for a bank product (3,025 stars) |
| Kendo UI for Angular | Commercial; $799–1,299 per developer per year ([Telerik](https://www.telerik.com/purchase/kendo-ui)) | No: peers `21 - 22` | Themable, but a strong vendor look | Credible single-vendor fallback |
| PrimeNG 22 | Commercial PrimeUI, key required | No: `^22.1.0` | Strong presets plus an unstyled mode | Ruled out (licence key, OEM clause, re-licensing history) |
| Syncfusion | Commercial; $1,199 per developer per year ([Syncfusion](https://www.syncfusion.com/sales/pricing)) | Unknown: declares no Angular peer range | Themable | No: weakens install-time compatibility checks; needs a CSP change |
| Taiga UI | Apache-2.0 ([npm](https://registry.npmjs.org/@taiga-ui/core)) | Yes: `>=19` | Distinctive own look | Viable, but less fit to your tokens |
| Clarity | MIT | No | VMware look | No: its shared web-component core repository was archived in Feb 2026 ([GitHub](https://github.com/vmware-clarity/core)) |

**Why Material, CDK and Aria.** The test that matters most for a core-banking vendor is not looks. It is "will this layer still be free, maintained and compatible when we upgrade Angular in June 2027?" Angular Material, CDK and Aria **22.3.3 shipped on 2026-12-10, the day after Angular 22.3.3, and already declare Angular 23 in their peer range** ([npm @angular/material](https://registry.npmjs.org/@angular/material)). Every other Angular-specific candidate except Taiga needs a new release before you can upgrade. They are MIT and maintained by the same team as the framework (25,054 stars on angular/components ([GitHub](https://github.com/angular/components))). That makes them the closest thing to "no third-party risk" available.

**You do not have to look like Google.** Use **Aria and CDK** (dialog, overlay, side-sheet positioning, combobox, menu, tabs, listbox) for behaviour and draw them with your own `_design-system.scss`. Use styled Material components only where rebuilding them is poor value: date picker, autocomplete, stepper. Theme those through Material's system tokens, mapped from your Stitch values. (The Material theming API itself was not re-verified in this research; confirm it in the Phase 0 spike.)

**Two costs to accept.** First, this brings `@angular/cdk` back into a codebase that removed it in cont. 50. That is a deliberate reversal and should be recorded as one. Second, any copy-in component approach (Spartan's model) would put generated components under your CI rule that every component must be `Eager`. Material avoids that because its components live in `node_modules`, outside the check.

**Spartan deserves a precise answer, because it is the shadcn look on Angular.** It is MIT and active (1.11.3 on 2026-12-07). But it requires Tailwind v4 and pulls `luxon` and `tw-animate-css` in as peers. It is also capped below Angular 23 ([npm @spartan-ng/brain](https://registry.npmjs.org/@spartan-ng/brain)). For a platform you will maintain for a decade, borrow its visual ideas rather than its dependency tree.

## AG Grid Community now; Enterprise only when a screen needs it

The app has **95 `.data-table` usages across 64 templates and modals in 56 templates** (from a count of `web/src`). Tables are where "dated" is most visible, and where staff spend their day.

**AG Grid is the recommended grid**, for evidence you can show an auditor:

- It targets **WCAG 2.2 AA** and follows the WAI-ARIA grid and treegrid patterns.
- It ships an **Accessibility Conformance Report (VPAT 2.5) with every release** from v37 ([AG Grid accessibility](https://www.ag-grid.com/angular-data-grid/accessibility/), [What's New](https://www.ag-grid.com/whats-new/)).
- No other grid in this research produced comparable published evidence.
- `ag-grid-angular` 37.0.0 is MIT and declares `@angular/core >= 21`, so it will not block the Angular 23 upgrade.
- Releases came roughly every six weeks through 2026 ([AG Grid What's New](https://www.ag-grid.com/whats-new/)).
- Enterprises re-skin it to their own design systems. Siemens publishes an MIT AG Grid theme for its iX system ([npm @siemens/ix-aggrid](https://www.npmjs.com/package/@siemens/ix-aggrid)), which shows your Stitch tokens can drive it.

**Start with Community; buying Enterprise is a later decision.** Community covers what your screens need today, free:

- server-side paging, sorting and filtering, which maps onto your Spring `Page` responses;
- pinning, resize/reorder/hide, virtualisation and basic editing;
- CSV export ([AG Grid licence & pricing](https://www.ag-grid.com/license-pricing/)).

Enterprise adds **row grouping, aggregation, master-detail, Excel/PDF export and clipboard**. List price is **$999 per developer, perpetual with one year of updates** ($1,498 for the Bundle with charts; the vendor's own FAQ says $1,598, an inconsistency to settle with sales) ([AG Grid Enterprise](https://www.ag-grid.com/landing-pages/enterprise-data-grid/)).

**Why Excel export alone does not justify Enterprise.** Your reports module already exports CSV, XLSX and PDF **on the server**, and the trial balance already totals per currency on the server. From an audit standpoint, a server-side export is the better control: it is reproducible, it is produced from the ledger and not from whatever the screen shows, and it can be logged. A client-side "download what's on screen" button produces files that cannot be audited. Buy Enterprise when a specific screen needs in-grid master-detail (journal → lines, batch → items) or group-by-currency subtotals, not before.

**One licensing trap specific to you.** AG Grid's online purchase covers **internal applications** for 1–10 developers. **Customer-facing or external apps require sales**, and "all front-end developers on the project need a licence" ([AG Grid licence & pricing](https://www.ag-grid.com/license-pricing/)). Because you distribute this platform to banks, get written confirmation of how your client deployments are classified before buying. Do the same for any commercial grid.

**One security rule to adopt with it.** AG Grid function cell renderers that return HTML strings are inserted as markup ([AG Grid cell rendering](https://www.ag-grid.com/javascript-grid-cell-rendering/)). Make it a code-review rule that customer-entered fields (names, narrations, beneficiary data) render only through Angular templates, which escape them.

**The alternatives:**

- **Kendo** has the strongest single-vendor story: an explicit strict-CSP compliance statement ([Telerik CSP](https://www.telerik.com/kendo-angular-ui/components/troubleshooting/csp)), and Excel/PDF export built in. It is an annual subscription, though, and its grid alone pulls in ~25 exact-pinned packages ([npm](https://www.npmjs.com/package/@progress/kendo-angular-grid)).
- **PrimeNG's p-table** has no built-in aggregation or Excel export ([PrimeNG Table](https://primeng.dev/table)) and carries the licence problems above.
- **Material table or TanStack** means hand-building pinning, column menus and virtualisation across 64 templates. That is the work you are trying to stop doing.

## The current CSP accepts the whole shortlist unchanged

The live policy in `web/vercel.json` reads:

`default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src 'self' https://fonts.gstatic.com; img-src 'self' data: https:; connect-src 'self' https://api.cba.com https://auth.cba.com; frame-ancestors 'none'`

There is no `'unsafe-eval'`, no `data:` fonts, and no nonce (nothing in `web/src` uses `ngCspNonce`). `'unsafe-inline'` styles are already required today, because Angular itself inserts component styles as `<style>` elements ([angular.dev CSP_NONCE](https://angular.dev/api/core/CSP_NONCE)).

| Option | Change needed to today's CSP | If you later remove `style-src 'unsafe-inline'` |
|---|---|---|
| Angular Material / CDK / Aria | **None.** The CDK has one file that inserts a `<style>`, and it reads Angular's `CSP_NONCE` | Works with Angular's nonce mechanism |
| AG Grid (Theming API) | **None.** It needs `style-src 'unsafe-inline'` and `img-src data:`, both already present. Use function expressions, not string expressions, so `'unsafe-eval'` is never needed ([AG Grid security](https://www.ag-grid.com/angular-data-grid/security/)) | Set `styleNonce` to the per-page nonce, or ship AG Grid's static CSS files |
| PrimeNG 22 (styled mode) | None. Its runtime-injected styles are covered by `'unsafe-inline'` | Its `csp.nonce` option, or unstyled mode |
| Kendo | None | Vendor states strict-CSP compliance (Editor excepted) |
| Spartan (Tailwind, compiled at build time) | None | No runtime injection found in `brain` |
| Syncfusion | **Add `data:` to `font-src`** for its base64 icon fonts ([Syncfusion CSP](https://ej2.syncfusion.com/angular/documentation/common/troubleshooting/content-security-policy)) | Documented as needing `'unsafe-inline'`; an open feedback item asks for a fix |

The bundle scans behind the "no runtime `<style>`" findings are a lower bound. Phase 0 should load the shortlisted components in a Vercel preview with the production header and watch the console.

Two hardening steps belong on your security roadmap, separate from the restyle:

1. **Move to nonce-based styles.** A per-request nonce cannot be produced by a static `vercel.json` header. It needs edge middleware to stamp `index.html` and set `ngCspNonce`. Choosing Material, Aria and AG Grid keeps that option open; Syncfusion would close it.
2. **Self-host Instrument Sans and the icon font.** Today they load from Google's CDN, which makes a third party a runtime and privacy dependency of the teller UI. Self-hosting would let `font-src` and `style-src` drop to `'self'`.

## Most of the dated look lives in two SCSS files

The design research is consistent: "modern" in 2026 reads as calm, not decorated.

- **Linear's** 2026 refresh **dimmed the sidebar so content wins**, cut and softened dividers, reduced icons, and moved to warmer, less saturated greys. It shipped behind feature flags with a one-click old/new toggle ([Linear](https://linear.app/now/behind-the-latest-design-refresh)).
- **Stripe** builds palettes in a perceptually uniform colour space where contrast is guaranteed by step distance ([Stripe](https://stripe.com/blog/accessible-color-systems)).
- **Carbon** defines table row heights of **24/32/40/48/64 px** and prefers **skeletons over spinners** ([Carbon data table](https://carbondesignsystem.com/components/data-table/usage/)).
- **NN/g** recommends frozen headers and first columns, and **non-modal side panels instead of modals for deep editing** ([NN/g](https://www.nngroup.com/articles/data-tables/)). That matters to tellers who need to see the account behind the deposit form.

Your shell does the opposite of Linear's principle. A **#040609** sidebar beside pure-white cards is the highest-contrast thing on screen, so the chrome competes with the work. Your tokens also set **`$radius-full: 9999px` for pill buttons** on every action. Both live in `_tokens.scss` (162 lines) and `_design-system.scss` (555 lines). Every component imports those through `@use 'assets/styles/design-system'`, so the biggest perceived gains are token changes: a softer shell, an OKLCH status palette feeding `StatusBadgeComponent`, a smaller radius with one filled primary button per view, tabular figures and right-aligned amounts, a defined table density, and skeletons.

**Accessibility should be designed into the tokens, not retrofitted.** Target **WCAG 2.2 AA**. Three of its newer criteria bite a restyle directly ([W3C WAI](https://www.w3.org/WAI/standards-guidelines/wcag/new-in-22/)):

- **Focus Not Obscured:** sticky headers and toolbars must not hide the focused element.
- **Target Size of 24×24 px:** a "compact" teller density must not shrink buttons below that.
- **Dragging alternatives:** column reorder must also work from a menu.

**The regulatory position is soft:**

- No CBN rule setting back-office UI accessibility was found. The general obligation is Nigeria's Discrimination against Persons with Disabilities (Prohibition) Act 2018 ([ADRY 2024](https://www.adry.up.ac.za/section-a-2024/ofuani-sokolo-ai-monye-o)).
- The EU Accessibility Act is generally read as excluding employee-only tools ([Deque](https://www.deque.com/blog/european-accessibility-act-eaa-top-20-key-questions-answered/)), though some argue national laws and procurement reach them ([Karl Groves](https://karlgroves.com/the-european-accessibility-act-and-b2b-software-what-internal-platforms-must-comply-with/)).

Bank procurement teams increasingly ask for an accessibility conformance report regardless. An AA-built product with a VPAT-backed grid answers that question cheaply.

### Phased restyle plan

The effort figures are my estimates for one or two front-end developers with AI assistance, not sourced benchmarks. Each phase lands as its own pull requests behind the existing CI gates.

| Phase | Scope | Effort (dev-weeks) | Exit criterion |
|---|---|---|---|
| **0. Decide and prove** | Playwright `toHaveScreenshot` baselines on every route with `page.route()` fixtures, generated **in Linux CI** because baselines are platform-specific ([Playwright](https://playwright.dev/docs/test-snapshots)); `@axe-core/playwright` on the same routes; spike AG Grid on Transactions and Journal Entries and a Material date picker plus CDK side sheet under zone.js + `Eager`; production-CSP check in a Vercel preview | 2–3 | Baselines green; spike screens pass Vitest, axe and the CSP check |
| **1. Foundations** | Convert tokens to W3C DTCG 2025.10 JSON built by Style Dictionary into CSS variables, with SCSS aliases so existing `$space-*` references compile unchanged ([W3C DTCG](https://www.w3.org/community/reports/design-tokens/CG-FINAL-format-20251028/)); OKLCH palette; softened shell; type scale; focus-ring token; button hierarchy and radius; skeletons; all behind `[data-theme="v2"]` | 3–4 | Preview defaults to v2, production stays v1; visual diffs reviewed and accepted |
| **2. Shared primitives** | A `cba-data-grid` wrapper over AG Grid Community (server-side `Page` adapter, density, column menu, tabular numerals); side sheet; form fields; date picker; combobox; command palette (⌘K) optional | 4–6 | Primitives in use on the Phase 0 screens; no new axe violations |
| **3. Screens by risk** | (a) dashboard, customers, accounts; (b) money flows (teller, payments, loan repayment and disbursement), changing **the skin only, not the layout or DOM**; (c) accounting/GL, cards/settlement, reports; (d) admin/system long tail. Modal → side-sheet conversions done as separate per-screen PRs | 12–16 | Every route on v2 with accepted baselines; 1,145+ tests green |
| **4. Cut-over and evidence** | Production switches to v2; remove v1 tokens; WCAG 2.2 AA audit plus an internal conformance statement; one icon set; self-hosted fonts and tightened `font-src` | 2–3 | v1 deleted; audit findings closed |

The total, **23–32 developer-weeks (roughly 3–4 calendar months with two developers)**, compares with the 16–36 developer-months implied by the rewrite estimate above. Keep the **signals / OnPush / zoneless modernisation out of this programme**. Mixing a change-detection migration with a visual one means every screenshot diff and every broken test has two possible causes. Run it afterwards, screen by screen.

**Decisions only you can make:**

1. **Approve Angular Material/CDK/Aria and AG Grid Community** as the platform standard, and record that PrimeNG 22 is excluded on licence grounds. Without that record, the dependency will reappear through a well-meaning PR.
2. **Budget for AG Grid Enterprise, or not.** It costs $999 per developer, and every front-end developer, contractors included, needs a seat. First get AG Grid's written classification of client-bank deployments as internal or external.
3. **Set the visual direction for a Stitch pass.** Keep a dark shell but dimmed, or move to a light sidebar. Keep or drop pill buttons. Add a teller "compact" density.
4. **Accessibility commitment.** WCAG 2.2 AA as a contractual product statement, with VPATs requested from any paid vendor.
5. **Rollout control.** Who can opt into v2 in production before cut-over: an ops pilot group, or nobody.
6. **CSP hardening** (nonces, self-hosted fonts) as a separate, scheduled security item.
7. **Fix the design pipeline.** The configured Stitch MCP host (`mcp.stitch.withgoogle.com`) has no DNS record. Google's documented bridge is the open DESIGN.md export ([Google blog](https://blog.google/innovation-and-ai/models-and-research/google-labs/stitch-design-md/)), which should feed the DTCG token file directly.

## Conclusion

The real decision here was never Angular versus React. It was who owns the visual layer, and on what licence terms. PrimeNG's move to a key-enforced commercial licence in mid-2026 shows why that matters for a banking vendor: a UI layer can change licence terms between one major version and the next. The durable choice is to own the skin (your tokens, your SCSS) and take behaviour from the layer least likely to change its terms, Google's own CDK, Aria and Material. Pay a vendor only for what is genuinely hard to build, which is the grid.

The restyle also delivers things a rewrite would not: a token pipeline from Stitch to production, visual-regression and axe gates on every route, and an accessibility statement you can put in front of a bank's procurement team. Those keep the back office from going stale again, whichever framework is fashionable in 2028.
