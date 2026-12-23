# Shared UI building blocks (restyle phase 2)

The parts screens are rebuilt from in restyle phase 3. Each is skinned only by `var(--cba-*)`
tokens, so it looks like today's classes in v1 and follows v2 under `html[data-theme="v2"]`.
Plan: `docs/plans/2026-12-15-restyle-phase-2-primitives.md`.

| Part | Folder | Pilot screen | Since |
|------|--------|--------------|-------|
| Data grid (`app-data-grid`) | `data-grid/` | Audit Log | 2a |
| Side sheet + dialog (`app-sheet`, `app-dialog`) | `overlay/` | Audit Log detail, Users create/delete | 2b |
| Form fields, select, date input (`app-date-input`) | `form-field/` | Audit Log filters | 2c |
| Combobox (`app-combobox`) | `combobox/` | Accounting Rules GL pickers; group member / staff / office (3a-4b, `serverSearch`) | 2d |
| Avatar (`app-avatar`) | `avatar/` | Dashboard KYC queue, Customers list | 3a-1 |

## Avatar

Initials in a coloured circle. **Never hard-code avatar colours** (the old `AVATAR_COLORS` arrays
were hex with white text — some below 4.5:1, and blind to v2).

```html
<app-avatar [initials]="initials(c)" [seed]="c.id" />
```

- Six token backgrounds, each ≥ 5:1 against the white initials in v1 and v2.
- `seed`: anything stable for the person (an id) — the same seed always gives the same colour,
  so a customer keeps their colour across pages. A number is used directly (`% 6`).
- `size`: `md` 34 px (default); `sm` 24 px **in grid cells** — the dense v2 rows are shorter
  than 34 px; `lg` 72 px for a profile header (customer detail).
- Decorative (`aria-hidden`): put the person's name next to it.

## Data grid

AG Grid Community, wrapped. **Import it only from a lazy-loaded screen** (`loadComponent` /
`loadChildren`): AG Grid is ~850 kB raw / ~195 kB transferred, and anything the shell or a
`main` component imports counts against the 500 kB initial budget.

```ts
import { CbaColumn, CellContext, col, DataGridComponent, GridPage, PageSource } from '../../shared/ui/data-grid';

@ViewChild('statusCell', { static: true }) statusCell!: TemplateRef<CellContext<Loan>>;

columns: CbaColumn<Loan>[] = [];
source: PageSource<Loan> = req => this.svc.list(req.page, this.filter, req.sort ?? 'createdAt,desc', req.size);

ngOnInit() {
  this.columns = [
    col.text<Loan>('loanAccountNumber', 'Loan', { cellClass: 'mono' }),
    col.money<Loan>('outstandingBalance', 'Outstanding', { currency: r => r.currencyCode }),
    col.count<Group>('memberCount', 'Members'), // a whole number, right-aligned (3a-4b)
    col.date<Loan>('disbursedOn', 'Disbursed', { sortable: true }),
    col.status<Loan>('status', 'Status', s => (s === 'ACTIVE' ? 'success' : 'neutral')),
    col.template<Loan>('actions', 'Actions', this.actionsCell, { width: 96, hideHeader: true }),
  ];
}
```

```html
<app-data-grid label="Loans" [columns]="columns" [pageSource]="source" defaultSort="createdAt,desc"
               [rowId]="rowId" [activeRowId]="selected?.id ?? null"
               (rowActivated)="open($event)" (pageChange)="pageInfo = $event" />
```

- **Feed it** `[rows]` (a list already loaded) **or** `[pageSource]` (one Spring `Page` per
  request; Prev / Next footer). A **new** `pageSource` function — after a filter change —
  restarts at page 1; build it in `applyFilter()`, never in a getter.
- **Columns come from `col.*` only.** Each sets `cellDataType: false` (AG Grid would otherwise
  infer a type and override the formatter) and is unsortable unless `sortable: true`.
- **Sort is the server's.** Make a column sortable only where the endpoint takes a Spring
  `Pageable` and the `colId` is the entity's property name; the grid sends `sort=colId,dir` and
  never sorts the loaded page itself. Sortable columns toggle asc/desc, never "unsorted".
- **No HTML strings in cells.** Anything beyond text, dates, amounts and status badges is an
  `<ng-template let-row>` in the screen (`col.template`) — Angular escapes it and the screen's
  own styles apply. Declare those templates outside any `@if` and read them with
  `@ViewChild(..., { static: true })`.
- **Styling cells from the screen.** AG Grid's cells are outside the screen's view
  encapsulation: classes given with `cellClass` are styled in the screen's stylesheet under
  `:host ::ng-deep { .my-cell { … } }`. Template cells are the screen's own markup and need no
  `::ng-deep`.
- **Long text that must be read whole** (a rule's source, a limit in words): `wrap: true` on a
  `col.text` (or a `col.template` whose markup allows wrapping) — the text runs onto more lines
  and the row grows (AG Grid `wrapText` + `autoHeight`, class `cba-cell--wrap`). Every other cell
  stays one line with an ellipsis. First used by System › Charge Caps (L.4b).
- **Rows open by click or Enter** (`rowActivated`). Put the "open" affordance in the row, not
  in a second button per row (one tab stop per row is the grid's keyboard model). Several
  actions per row: open a dialog that offers them (Charge Caps: a rule opens to Edit — with
  Delete inside — or to End), and show a plain-text cue in the last column.
- `pageChange` reports `{ page, size, total, totalPages, from, to }` after each load, for a
  "21–40 of 45" chip. It arrives just after the check that loaded the page (a synchronous source
  would otherwise trip NG0100).
- Tests: target `[row-index]` and ARIA roles (`grid`, `gridcell`, `columnheader`), never AG
  Grid's internal classes (they change between majors).
- Modules: the grid registers only `ClientSideRowModelModule`, `CellStyleModule`,
  `RowStyleModule`, `ColumnApiModule`, `RowAutoHeightModule` (for `wrap`) (plus `ValidationModule` in development builds, for readable errors). A
  feature that needs another module adds it in `data-grid.ts` — a missing one fails quietly as
  "AG Grid: error #NNN".

## Side sheet and dialog

CDK dialog underneath: focus moves in and stays in (Tab wraps), the rest of the page is hidden
from screen readers, Esc and a backdrop click are handled, and focus goes back on close to what
opened it (the grid row, the button). Import from `shared/ui/overlay`.

**Put the component inside the screen's `@if`.** While it exists, it is open; when the `@if`
turns false, it closes. The screen keeps its own state (`activeModal`, `selected`) — Esc, a
backdrop click and the sheet's close button only emit `(dismiss)`, and the screen's close method
decides (a "saving…" dialog refuses, as `closeModal()` does today).

```html
@if (activeModal === 'create') {
  <app-dialog heading="New Platform User" icon="person_add" (dismiss)="closeModal()">
    …fields (the screen's own markup and styles)…
    <ng-container dialogFooter>
      <button class="btn-secondary" (click)="closeModal()">Cancel</button>
      <button class="btn-primary" (click)="submitCreate()">Create User</button>
    </ng-container>
  </app-dialog>
}

@if (selected) {
  <app-sheet label="Audit record" (dismiss)="closeDetail()">
    <ng-container sheetTitle>…badges or a title…</ng-container>
    …details…
  </app-sheet>
}
```

- **Converting a hand-written modal:** replace the `.modal-backdrop` + `.modal` wrappers and the
  `.modal__header` with `<app-dialog heading icon>`; the `.modal__body` contents go straight in;
  the `.modal__footer` buttons go in `<ng-container dialogFooter>`. Drop `(click)="$event.stopPropagation()"`
  and the screen's own `.modal*` frame styles — the frame is the shared `.modal` classes.
- `app-dialog` inputs: `heading` (required; the visible title and the accessible name, an `h2`),
  `icon`, `tone="danger"`, `size="sm" | "md" | "wide"` (420 / 520 / 680 px), `role="alertdialog"`
  for a confirmation of something that can't be undone. Focus starts on the first field or button.
- `app-sheet` inputs: `label` (required — the accessible name; the visible title slot may hold only
  badges), `width` (default 480 px). It has its own close button; focus starts on the sheet.
- Content is the screen's markup, so the screen's stylesheet styles it — no `::ng-deep`, even
  though CDK renders it at the end of `<body>`.
- Never `@keyframes` in a screen stylesheet (they leak globally): the sheet's slide-in and the
  backdrop fade live in `_shared-classes.scss`.

## Form fields, select, date input

Material's own fields, written in the screen's template — **no wrapper** around `mat-form-field`
(it can't find an input projected through another component). Look and size come from one
place: the field tokens in `src/styles.scss` (36 px, 14 px text, our colours, white pop-ups).

```ts
import { DateInputComponent, provideFormFieldDefaults } from '../../shared/ui/form-field';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';

@Component({ …, imports: [FormsModule, MatFormFieldModule, MatInputModule, MatSelectModule, DateInputComponent],
  providers: [provideFormFieldDefaults()] })
```

```html
<mat-form-field>
  <mat-label>Entity Type</mat-label>
  <mat-select [(ngModel)]="filter.entityType" placeholder="All types">
    <mat-option [value]="undefined">All types</mat-option>
    @for (t of types; track t) { <mat-option [value]="t">{{ t }}</mat-option> }
  </mat-select>
</mat-form-field>
<mat-form-field>
  <mat-label>Changed By</mat-label>
  <input matInput [(ngModel)]="filter.changedBy" placeholder="Username" />
</mat-form-field>
<app-date-input #from label="From" [(ngModel)]="filter.from" />
<button (click)="apply()" [disabled]="from.invalid">Apply</button>
```

- **`provideFormFieldDefaults()` on the screen** (or its feature route): outlined, label always
  shown on the border, no space kept for an error until there is one. Not in `app.config` — that
  would pull Material's form-field code into the initial bundle.
- **Every field has a `mat-label`** — that is its accessible name (the `label` / `select-name`
  axe findings were fields without one).
- **Dates: `app-date-input`** (decision D2a). Typed **DD/MM/YYYY only** (`3/4/2026` is 3 April;
  `2026-04-03`, `04/03/26`, `31/02/2026` are refused with "Use DD/MM/YYYY") or picked from a
  calendar that starts on Monday. It binds a **`yyyy-MM-dd` string** (or null) — what
  `<input type="date">` gave — so a screen swaps one for the other without changing what it
  sends. Unreadable text binds null and makes the control invalid: disable the action on
  `invalid` (or read the `dateFormat` error in a form), or a typo silently becomes "no date".
- Never turn a picked date into text with `toISOString()` (Lagos is UTC+1: local midnight is the
  previous day in UTC). Use `toIsoDate()` / `fromIsoDate()` / `parseDmy()` from `form-field/`.
- A select's empty choice is `<mat-option [value]="undefined">`, with the same text as the
  select's `placeholder`, so an unset filter reads the same as a cleared one.

## Combobox

"Type to find, then pick" for long lists — GL accounts, offices, products. Binds the chosen
option's **`value`** (an id) or null. Use it instead of a `<select>` once a list is long enough
that people search it rather than scroll it.

```ts
import { ComboboxComponent, ComboOption } from '../../shared/ui/combobox';

glOptions: ComboOption[] = [];
// once the accounts arrive:
this.glOptions = accounts.map(a => ({ value: a.id, code: a.glCode, label: a.name }));
```

```html
<app-combobox label="Debit Account" required [options]="glOptions"
              noMatchText="No matching GL account" placeholder="Type a GL code or name"
              [(ngModel)]="form.debitAccountId" />
```

- Shows "`code` — `label`" (`1100 — Loan Portfolio`); typing filters by code or label, **every
  word typed must match**, in any order and case (`loan 11`). Arrow keys move, Enter picks, Esc
  closes. The first match starts highlighted, so "1100, Enter" picks 1100.
- **Only a listed option can become the value.** While the text isn't a pick the value is null
  (the screen's Save stays disabled); leave the field without picking — Tab or a click elsewhere
  — and the text is cleared. Tab never picks the highlighted match: a value goes in only by
  Enter or a click.
- Options may arrive after the form's value (Edit before the list has loaded): the field shows
  the option as soon as it's there, without changing the value. A value that is never among the
  options shows nothing — give the picker every value the form can hold.
- The whole Material field is inside the component (as `app-date-input`), so it takes the
  screen's `provideFormFieldDefaults()` look without the screen importing Material.
- Inside a dialog: use `app-dialog`. The list opens in the same CDK overlay stack, above it.
- **`serverSearch`** (restyle 3a-4b) — for lists the server must search: customers are paged and
  their names are a blind-index search. Each keystroke goes out on `(searchText)`; debounce it in
  the screen, ask the server, and put the answer in `options`. The options are shown **as given**
  (not filtered again here — the server matches `adebayo` to `Adébáyọ̀`, a browser filter would
  not), and "no match" appears only once something is typed. Picking works as above.

  ```html
  <app-combobox label="Customer" required serverSearch [options]="customerOptions"
                (searchText)="searchCustomers($event)" [(ngModel)]="newCustomerId" />
  ```
  ```ts
  this.query.pipe(debounceTime(250), distinctUntilChanged(),
    switchMap(q => q.length < 2 ? of([]) : this.customers.list(0, 20, q).pipe(map(toOptions))))
  ```

**Why `mat-autocomplete`, not `@angular/aria`'s combobox (2d decision).** The plan's default was
Aria. It can do this, but:
1. **Its API isn't settled.** Between 21.0.0 and 22.3.3 every combobox selector changed
   (`input[ngComboboxInput]`, `ngComboboxPopupContainer`, `ngComboboxDialog` →
   `[ngCombobox]`, `ngComboboxPopup`, `ngComboboxWidget`). A picker used on dozens of screens
   would break on Angular updates.
2. **It is headless.** We would write the popup positioning (CDK overlay), option styling and
   the "must pick" rule ourselves, and keep them looking like `mat-select`'s list.
3. `mat-autocomplete` sits in the same `mat-form-field` as every other field, already takes the
   2c option/panel overrides, and has `requireSelection` built in.

Revisit when Aria's API has been stable for a few releases.

