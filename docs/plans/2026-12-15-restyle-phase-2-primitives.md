> **Status:** approved 2026-12-15 (user approved the plan; decisions taken as recommended — D1a, D2a, D3a — pending any override). **2a merged** (#310, `5046c81`, user: "go 2a", "merge 310"). **2b merged** (#311, `c30c9bb`, user: "go 2b", "merge 311"). **2c merged** (#312, `883a58b`, user: "go 2c", "merge 312"). **2d merged** (#313, `9eeb4ef`, user: "go 2d", "merge 313"). **Phase 2 complete.**

# Restyle phase 2: shared primitives (data grid, side sheet + dialog, form fields + datepicker, combobox)

> Status: draft 2026-12-15. User: "plan phase 2". Parent plan: `docs/plans/2026-12-15-back-office-restyle.md` (phase 1 done: 1a–1e merged, v2 = "Dense operations" + indigo).
> After approval, copy to `docs/plans/2026-12-15-restyle-phase-2-primitives.md` and commit it with PR 2a.

## Context

- Phase 1 made the look themeable: every screen reads `var(--cba-*)`, v2 lives under `html[data-theme="v2"]`, Material 3 is themed onto our variables, but **no Material/CDK component is used yet**.
- Phase 3 converts ~95 screens. It needs a small set of building blocks first, so each screen conversion is "swap markup for the primitive", not "invent a table again". Today:
  - 64 templates hand-roll `.data-table`, 18 hand-roll prev/next paging, 13 services page through `ApiService.getPage` (Spring `Page`).
  - 56 templates hand-roll `.modal-backdrop` modals (no focus trap, no Esc, no `aria-modal`); 9 hand-roll slide-in panels.
  - 505 `form-input`s, 131 native `<select>`s, 49 `type="date"` inputs in 24 templates.
  - v2 axe known list: 120 colour-contrast, **13 `select-name`, 8 `label`** — the last 21 need real labelled controls.
  - `shared/components/data-table/` is an empty folder.
- Spike 0b (findings in the parent plan) already proved AG Grid Community, Material datepicker/form field and CDK overlay under zone.js + `Eager` + the production CSP, and listed six traps. This plan turns those findings into reusable primitives.

## Rules for phase 2

- **Each primitive ships with one real consumer** (a pilot screen), or it isn't proven. Pilots are read-only/config screens. **No money-moving screen is touched in phase 2.**
- **Primitives are skinned only by `var(--cba-*)`**, so under v1 tokens they look like today's classes and under v2 like the new direction. The pilot screen's v1 screenshot changes; the diff is reviewed and should be near-identical.
- New code lives in `web/src/app/shared/ui/` (standalone, `ChangeDetectionStrategy.Eager`). Usage guide: `web/src/app/shared/ui/README.md`, updated in every PR. The empty `shared/components/data-table/` is deleted in 2a.
- AG Grid is imported **only from lazy routes** (500 kB initial budget). The pilot screen moves to `loadComponent` so the grid loads with that screen alone, not the whole admin chunk.

## Pilot screens

- **Audit Log** (`features/admin/audit-log.*`, in the visual suite as `admin-audit-log`): server-paged table, 5 filters (select, 2 text, 2 dates), slide-in detail panel. One read-only screen exercises grid, side sheet, form fields, select and datepicker.
- **Accounting Rules** (`features/accounting/accounting-rules`): GL-account pickers from ~100 accounts by code or name — the classic combobox case; configuration, not a posting. Added to the visual suite in 2d.
- **Admin Users** create modal: the dialog's pilot (new visual case with the modal open, v1 + v2).

## PRs

**2a — `cba-data-grid` (≈ 2 wk).**
- Install `ag-grid-community` + `ag-grid-angular` (MIT; the excluded-packages check still blocks Enterprise). Lockfile by plain `npm install --package-lock-only`; diff package keys against `origin/main` before committing (CLAUDE.md trap).
- `CbaDataGrid<T>` component:
  - Inputs: `columns`, and either `rows` (client-side model) or `pageSource: (req: {page, size, sort}) => Observable<PageResponse<T>>` (Infinite Row Model with pagination — Community has no server-side model).
  - Sort: AG `sortModel` → Spring `sort=field,asc|desc`, passed through `ApiService.getPage` params; columns are `sortable: false` unless the endpoint takes a `Pageable`.
  - Outputs: `rowActivated` (click **and** Enter), for opening a sheet.
  - Loading / empty / "API unreachable" overlays matching today's states.
- Column helpers (`col.text / money / date / status / template`) always set `cellDataType` (spike trap 2):
  - `money`: right-aligned, tabular figures, 2 dp (4 dp option), currency from the row.
  - `status`: renders `app-status-badge` through an Angular component renderer.
  - `template`: any `ng-template`. **No string `cellRenderer` anywhere** (customer text stays escaped by Angular — no XSS path).
- Modules registered per grid, only those used; `ValidationModule` in development builds only (spike trap 1).
- Theme: `themeQuartz.withParams(...)` mapped to `var(--cba-*)` (font, header bg, dividers, row hover, accent, cell padding). If a numeric param (row height) won't take `var()`, read the token once with `getComputedStyle` at grid init.
- Pilot: Audit Log table + paging → grid. Tests target `[row-index]` and ARIA roles, not AG internals (spike trap 6).

**2a as built (cont. 88).** Selector `app-data-grid` (the repo's lint prefix; `cba-` in this plan), in `shared/ui/data-grid/`. Differences from the text above:
- **Client-side row model, one Spring page at a time**, instead of the Infinite Row Model: it supports `domLayout: autoHeight` and keeps today's Prev / Page x of y / Next footer. Each load is still one `Page`; sortable columns never sort the loaded page and toggle desc/asc only.
- Modules: `ClientSideRowModelModule` (brings `SortModule`), `CellStyleModule`, `RowStyleModule`, **`ColumnApiModule`** (`getColumnState`, server sort) and **`RowApiModule`** (`redrawRows`, active row) — the last two were missing at first and production silently ignored header clicks; unit tests now drive the real API and fail on any AG Grid console error.
- Audit Log: the old chevron button per row became a cue in the row (rows open by click or Enter — one tab stop per row); rows 45 px vs 54 px. Lazy chunk 196 kB transferred; initial load unchanged.

**2b — side sheet + dialog on `@angular/cdk/dialog` (≈ 1 wk).**
- `CbaOverlay.openSheet(componentOrTemplate, {width, data})` (right-anchored) and `CbaOverlay.openDialog(...)`.
- One CDK service for both: focus trap, Esc, backdrop click, `aria-modal`, `role="dialog"` with a labelled title, focus returned to the row/button that opened it.
- Shell components (`cba-sheet`, `cba-dialog`: header with title + close, scrolling body, footer for actions) reuse today's `.modal` / panel classes, so v1 looks the same.
- Pilots: Audit Log detail panel → sheet; Admin Users "Create user" modal → dialog.

**2b as built (cont. 89).** `app-sheet` and `app-dialog` in `shared/ui/overlay/` (`app-` prefix, as 2a). Differences from the text above:
- **Declarative components, not a `CbaOverlay.openSheet()` service.** The screen puts `<app-dialog>` / `<app-sheet>` inside the `@if` it already has; while the component exists its panel is open in a CDK dialog, and when the `@if` turns false it closes. Why: the screen stays the one owner of "is it open" (`activeModal`, `selected`), so rules like "can't close while saving" stay where they are; content inside `@if` is created only when open (projecting into an always-present component would build it eagerly, with `selected` null); and converting the 56 hand-written modals in phase 3 is "swap the two wrapper divs", not rewriting each screen around a service and a `DialogRef`.
- **Esc / backdrop / close button only emit `(dismiss)`** (CDK `disableClose: true`); the screen's close method decides. A close from outside (navigation) also emits `dismiss`, so the screen's state follows.
- **No scroll blocking** (`createNoopScrollStrategy`): the app scrolls inside the shell, so CDK's default (block `<html>` scrolling) would only add a scrollbar gutter and shift the page.
- **Dialog frame = the shared `.modal` classes**; the title became an `h2` (the accessible name). No close × was added to dialogs (Cancel and Esc do it; adding one would change every modal's look). The sheet is the Audit Log panel's look, moved into the component; its slide-in `@keyframes` moved out of the screen to `_shared-classes.scss` (a component `@keyframes` leaks globally — CLAUDE.md gotcha). New token `color-overlay-light` (the sheet backdrop, today's value).
- **Pilots:** Audit Log detail → sheet; Users **create and delete** → dialog (delete as `alertdialog`) — one screen shouldn't trap focus in one modal and not the other.

**2c — form fields, select, datepicker (≈ 1.5 wk).**
- **No wrapper component around fields.** Material's form field can't find an input projected through another component, so templates use `mat-form-field` + `matInput` / `mat-select` directly with one set of defaults:
  - `MAT_FORM_FIELD_DEFAULT_OPTIONS`: outline, label always shown, dynamic subscript;
  - compact form-field density in `styles.scss`;
  - colours from the token mapping done in 1d.
- `cba-date-input` (ControlValueAccessor) on `mat-datepicker`:
  - shows and accepts **DD/MM/YYYY**;
  - **emits `yyyy-MM-dd` strings, never `Date`**. Lagos is UTC+1: local midnight 15 Dec is `2026-12-14T23:00Z`, so a `Date` sent through `toISOString()` lands one day early. A string is also what today's `type="date"` binds, so screens convert without logic changes.
  - Adapter per decision D2. `MAT_DATE_LOCALE` `en-NG`, Monday first; provided with the component, not in `app.config`.
- Pilot: Audit Log filter bar (entity-type select, entity id, changed-by, from/to dates). Clears that screen's `select-name`/`label` entries from both known lists.

**2c as built (cont. 90).** `app-date-input` + Material fields in `shared/ui/form-field/`. Differences and findings:
- **Defaults are provided per screen** (`provideFormFieldDefaults()`), not app-wide: an import of `MAT_FORM_FIELD_DEFAULT_OPTIONS` in `app.config` would pull the form-field module into the initial bundle (esbuild splits by module).
- **Field look is set once in `styles.scss`** (custom properties only): 36 px (`--cba-input-height-sm`, 6 px padding + Material's 24 px line), 14 px text, placeholder colour token; the floating label is drawn at 0.75 × its "populated" size, so that size is 16 px for a 12 px label. The calendar button inside a field is 32 px — Material's 40 px made date fields 40 px and the filter grid stretched the other fields to match. Material's surface-container colours (calendar, select panel) mapped to the card colour; pop-ups get `--cba-shadow-dropdown`.
- **Parser rules (D2a):** `D/M/YYYY` or `DD/MM/YYYY`, `/` only, four-digit year ≥ 1000, real calendar days (leap years by the Gregorian rule). The adapter returns Material's *invalid date* — not null — for unreadable text: the datepicker treats null as "empty" and would accept the field. Weeks start on Monday whatever the browser reports.
- **Clearing after a typo:** Material leaves the typed text when the value doesn't change (a typo already binds null), so `writeValue` empties it — otherwise the screen's Clear left "nonsense" in the field.
- **2a bug fixed here:** AG Grid's CSS (`display: block`) beat `[hidden]`, so the grid's header row showed under "Failed to load…". `ag-grid-angular[hidden] { display: none }`; browser spec added.
- Pilot: Audit Log filters (select, two text fields, two dates). Apply is disabled while a date is unreadable.

**2d — combobox (≈ 1 wk).**
- `cba-combobox` (ControlValueAccessor): type to filter by code or name, arrow keys, Enter selects, **must pick an existing option** (free text never becomes a value).
- Built on `@angular/aria` combobox/listbox (spike didn't try it). Check its API with Context7 first; if it can't do this, fall back to `mat-autocomplete` with `requireSelection`. That is a technical call made in the PR and recorded in it, not a product decision.
- Pilot: Accounting Rules debit/credit GL pickers.

**2d as built (cont. 91).** `app-combobox` in `shared/ui/combobox/`. Differences and findings:
- **Built on `mat-autocomplete` + `requireSelection`, not `@angular/aria` — a deviation from this plan's default.** Aria *can* do it, so the fallback condition ("if it can't") wasn't strictly met; chosen anyway because (1) Aria's combobox API is not settled: between 21.0.0 and 22.3.3 every selector changed (`input[ngComboboxInput]` / `ngComboboxPopupContainer` / `ngComboboxDialog` → `[ngCombobox]` / `ngComboboxPopup` / `ngComboboxWidget`, checked in both published packages), and a picker on dozens of screens would break on Angular updates; (2) it is headless — positioning, option styling and the must-pick rule would be ours to write and keep consistent with `mat-select`'s list; (3) `mat-autocomplete` lives in the same `mat-form-field` as the 2c fields and has the must-pick rule built in. Recorded in `shared/ui/README.md`; revisit when Aria's API has been stable for a few releases.
- **Material doesn't hand typed text to the form with `requireSelection`** — only a pick, or null when the list closes after typing. So filtering and "typing clears the value" listen to the input's own `input` event (`onInput`); the value is null as soon as the text isn't the pick (Save disables at once), and is the pick again if the text is typed back exactly.
- **Filter:** every word typed must appear in code or label, any order and case; punctuation alone (the "—" of a picked option's text) is ignored. The first match starts highlighted (Enter picks it); Tab never picks (`autoSelectActiveOption` stays off) — a value goes in by Enter or a click only.
- **v2 bug fixed here (also affects 2c's fields):** v2's global `:focus-visible` ring beat Material's `outline: none` on its own `<input>`, drawing a second box inside the focused field across the floating label. `_theme-v2.scss` removes the ring from a field's input / select only (the field's thickened outline shows focus; buttons inside a field keep the ring).
- Pilot: Accounting Rules — both modals moved to `app-dialog` (2b pattern: focus trap, Esc, focus returned; delete is an `alertdialog`); Name / Description are Material fields; Debit / Credit are `app-combobox` over all GL accounts (same list as the old `<select>`). Screen added to the visual suite (`accounting-rules`) with fixture `accountingrules.json`; its 30 (v1) / 2 (v2) `color-contrast` findings — the list page's hard-coded colours, phase 3 — recorded in the known lists. An axe scan of the open dialog with the list showing finds **0** violations in both looks.

Total ≈ 5.5 dev-weeks (within the roadmap's 4–6).

## Decisions for you (my recommendation first)

- **D1 — the pilot screens change in production too.**
  - **a (recommended):** yes. Audit Log, Accounting Rules and the Users dialog switch to the primitives for everyone, in the v1 skin.
    - Why: this is exactly how phase 3 ships every screen. Proving the v1 skin on two admin screens now, with no money involved, is the cheapest place to find a problem. The gains are real for everyone: focus trap, Esc and keyboard row access are accessibility fixes, not looks.
  - b: show them only under v2. Each pilot then needs two templates until cut-over, and the v1 skin of the primitives is never tested in production before phase 3.
- **D2 — typed dates.**
  - **a (recommended):** strict DD/MM/YYYY on Material's native adapter with our own parser (about 40 lines, every rule unit-tested); anything else is "Use DD/MM/YYYY".
    - Why: in a bank, a value date read the wrong way round (03/04 as 4 March) is a posting error that passes every validation. One strict format that refuses anything ambiguous is the control; no new dependency.
  - b: `@angular/material-date-fns-adapter` + `date-fns` (MIT). Lenient multi-format parsing — the leniency is the risk above — and two more packages to keep patched.
- **D3 — ⌘K command palette.**
  - **a (recommended):** leave it out of phase 2; reconsider after phase 3.
    - Why: it's navigation, not a building block; screens don't depend on it. It also needs a permission-aware route catalogue, which is its own small project.
  - b: build it as 2e (~1 wk).

## Verification (every PR)

- `CI=true npx ng test --no-watch`, `npm run build`, `npm run check:change-detection`, `npm run tokens:check`, `npm run lint` all pass.
- Unit tests (Vitest):
  - page adapter (page/size/sort mapping, totals);
  - column helpers (`cellDataType`, money formatting, no string renderers);
  - date parser (valid, invalid, ambiguous, leap days, `yyyy-MM-dd` out, no timezone shift);
  - combobox (filtering, must-select).
- Visual suite (Docker, linux/amd64):
  - every untouched screen stays pixel-identical in v1 and v2;
  - pilot screens: reviewed diffs, v1 near-identical;
  - new interaction spec `e2e/visual/primitives.spec.ts`:
    - Enter on a grid row opens the sheet, Esc closes it, focus returns to the row;
    - dialog traps focus;
    - typing `15/12/2026` sends `from=2026-12-15` (asserted on the mocked API request);
    - combobox rejects free text.
- axe: no new findings; the pilots' `select-name`/`label` entries removed from both known lists (`UPDATE_A11Y=1`).
- Bundle: initial stays < 500 kB and grows only by what 2c's defaults need. The Audit Log lazy chunk is reported (expected ≈ 300 kB transferred, as in the spike).
- Production build served with the `vercel.json` headers: 0 CSP violations (AG Grid's inline `<style>` tags are allowed by today's `style-src 'unsafe-inline'`).
- Visual job green 3× in CI before merge. Docs gate: cba-log entry, CLAUDE.md (component map, styling section, AG Grid traps), proof line "API surface unchanged — verified via gate grep; no api-reference/postman edits owed."
