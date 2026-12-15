# Shared UI building blocks (restyle phase 2)

The parts screens are rebuilt from in restyle phase 3. Each is skinned only by `var(--cba-*)`
tokens, so it looks like today's classes in v1 and follows v2 under `html[data-theme="v2"]`.
Plan: `docs/plans/2026-12-15-restyle-phase-2-primitives.md`.

| Part | Folder | Pilot screen | Since |
|------|--------|--------------|-------|
| Data grid (`app-data-grid`) | `data-grid/` | Audit Log | 2a |
| Side sheet + dialog | — | Audit Log detail, Create user | 2b (planned) |
| Form fields, select, date input | — | Audit Log filters | 2c (planned) |
| Combobox | — | Accounting Rules GL pickers | 2d (planned) |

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
- **Rows open by click or Enter** (`rowActivated`). Put the "open" affordance in the row, not
  in a second button per row (one tab stop per row is the grid's keyboard model).
- `pageChange` reports `{ page, size, total, totalPages, from, to }` after each load, for a
  "21–40 of 45" chip. It arrives just after the check that loaded the page (a synchronous source
  would otherwise trip NG0100).
- Tests: target `[row-index]` and ARIA roles (`grid`, `gridcell`, `columnheader`), never AG
  Grid's internal classes (they change between majors).
- Modules: the grid registers only `ClientSideRowModelModule`, `CellStyleModule`,
  `RowStyleModule` (plus `ValidationModule` in development builds, for readable errors). A
  feature that needs another module adds it in `data-grid.ts` — a missing one fails quietly as
  "AG Grid: error #NNN".
