import {
  ChangeDetectionStrategy, Component, ElementRef, EventEmitter, inject, Input, LOCALE_ID,
  OnChanges, OnDestroy, Output, SimpleChanges, ViewEncapsulation,
} from '@angular/core';
import { Subscription } from 'rxjs';
import { AgGridAngular } from 'ag-grid-angular';
import {
  CellKeyDownEvent, CellStyleModule, ClientSideRowModelModule, ColumnApiModule, FullWidthCellKeyDownEvent, GridApi, GridReadyEvent, Module,
  RowAutoHeightModule, RowClassRules, RowClickedEvent, RowStyleModule, ValidationModule,
} from 'ag-grid-community';
import { CbaColumn, GridContext } from './columns';
import { cbaGridTheme } from './grid-theme';
import { pageRange, PageSource, toSpringSort } from './page-source';

/** What a server-paged grid reports after each load (for a "21–40 of 42" chip). */
export interface GridPage {
  page: number;
  size: number;
  total: number;
  totalPages: number;
  from: number;
  to: number;
}

/**
 * Only the AG Grid modules a `app-data-grid` uses (a module left out fails quietly — e.g.
 * `cellClass` without `CellStyleModule` is just "AG Grid: error #200"). `ValidationModule` turns
 * those codes into full messages; `ngDevMode` is false in production builds, so it is left out
 * of what ships.
 */
const GRID_MODULES: Module[] = [
  ClientSideRowModelModule, // brings SortModule
  CellStyleModule,          // colDef.cellClass
  RowStyleModule,           // rowClassRules (active row)
  ColumnApiModule,          // api.getColumnState() — server sort
  RowAutoHeightModule,      // colDef.autoHeight — `wrap` columns (L.4b)
  ...(typeof ngDevMode === 'undefined' || ngDevMode ? [ValidationModule] : []),
];

/**
 * The back office's data grid: AG Grid Community, skinned by our tokens.
 *
 * Two ways to feed it:
 * - `[rows]` — the whole list, already loaded (small lists);
 * - `[pageSource]` — a function returning a Spring `Page` per request. The grid shows one page
 *   at a time with the Prev / Next footer and asks the server again on a page or sort change.
 *   Giving it a new function (new filters) starts again at page 1.
 *
 * Rows are activated by click or Enter (`rowActivated`) — e.g. to open a detail panel.
 * AG Grid is ~1.2 MB raw: import this component only from lazy-loaded screens.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  encapsulation: ViewEncapsulation.None, // AG Grid builds its own DOM, which Angular can't scope
  selector: 'app-data-grid',
  standalone: true,
  imports: [AgGridAngular],
  templateUrl: './data-grid.html',
  styleUrl: './data-grid.scss',
})
export class DataGridComponent<T> implements OnChanges, OnDestroy {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  @Input({ required: true }) columns: CbaColumn<T>[] = [];
  /** The whole list (client-side). Leave `pageSource` unset. */
  @Input() rows: T[] | null = null;
  /** One page per request (server-side). Leave `rows` unset. */
  @Input() pageSource: PageSource<T> | null = null;
  @Input() pageSize = 20;
  /** Spring sort used until the user sorts a column, e.g. `changedAt,desc`. */
  @Input() defaultSort?: string;
  /** A stable id per row: keeps the active-row highlight and focus across reloads. */
  @Input() rowId?: (row: T) => string;
  /** Id of the row to highlight (the one whose details are open). */
  @Input() activeRowId: string | null = null;
  /** Read by screen readers as the grid's name, e.g. "Audit records". */
  @Input() label = '';
  @Input() emptyText = 'No records found.';
  @Input() emptyIcon = 'inbox';
  @Input() errorText = 'The records could not be loaded.';

  @Output() rowActivated = new EventEmitter<T>();
  @Output() pageChange = new EventEmitter<GridPage>();

  readonly theme = cbaGridTheme;
  readonly modules = GRID_MODULES;
  readonly defaultColDef: CbaColumn<T> = { suppressMovable: true, resizable: true };
  readonly skeletons = [1, 2, 3, 4, 5];
  readonly context: GridContext = { locale: inject(LOCALE_ID) };
  /**
   * Replaced (not mutated) when the active row changes: AG Grid re-applies new rules to the rows
   * on screen in place. `redrawRows()` would rebuild every row's DOM — and a side sheet opened
   * from a row could then not give focus back to it (the element it saved is gone).
   */
  rowClassRules: RowClassRules<T> = this.activeRules();

  colDefs: CbaColumn<T>[] = [];
  data: T[] = [];
  loading = false;
  failed = false;
  page = 0;
  total = 0;
  totalPages = 0;

  private api?: GridApi<T>;
  private sort?: string;
  private load$?: Subscription;

  readonly getRowId = (p: { data: T }): string => (this.rowId ? this.rowId(p.data) : '');

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['columns'] || changes['pageSource']) {
      // Server mode: a sortable header asks the server; it must not also re-sort this page.
      this.colDefs = this.pageSource
        ? this.columns.map(c => (c.sortable ? { ...c, comparator: () => 0 } : c))
        : this.columns;
    }
    if (changes['rows'] && !this.pageSource) {
      this.data = this.rows ?? [];
    }
    if (changes['pageSource'] && this.pageSource) {
      this.page = 0;
      this.load();
    }
    if (changes['activeRowId'] && !changes['activeRowId'].firstChange) {
      this.rowClassRules = this.activeRules();
    }
  }

  ngOnDestroy(): void {
    this.load$?.unsubscribe();
  }

  get paged(): boolean {
    return !!this.pageSource;
  }

  get range(): { from: number; to: number } {
    return pageRange(this.page, this.pageSize, this.total);
  }

  onGridReady(event: GridReadyEvent<T>): void {
    this.api = event.api;
    // AG Grid has no option for the grid's accessible name; set it on the element with the role.
    if (this.label) {
      this.host.nativeElement.querySelector('[role="grid"], [role="treegrid"]')
        ?.setAttribute('aria-label', this.label);
    }
  }

  onRowClicked(event: RowClickedEvent<T>): void {
    if (event.data) this.rowActivated.emit(event.data);
  }

  onCellKeyDown(event: CellKeyDownEvent<T> | FullWidthCellKeyDownEvent<T>): void {
    if ((event.event as KeyboardEvent | null)?.key === 'Enter' && event.data) {
      this.rowActivated.emit(event.data);
    }
  }

  onSortChanged(): void {
    if (!this.pageSource || !this.api) return;
    this.sort = toSpringSort(this.api.getColumnState());
    this.page = 0;
    this.load();
  }

  prevPage(): void {
    if (this.page > 0) { this.page--; this.load(); }
  }

  nextPage(): void {
    if (this.page < this.totalPages - 1) { this.page++; this.load(); }
  }

  private activeRules(): RowClassRules<T> {
    return { 'cba-row--active': p => !!p.data && this.isActive(p.data) };
  }

  private isActive(row: T): boolean {
    return !!this.activeRowId && !!this.rowId && this.rowId(row) === this.activeRowId;
  }

  private load(): void {
    const source = this.pageSource;
    if (!source) return;
    this.load$?.unsubscribe();
    this.loading = true;
    this.failed = false;
    this.load$ = source({ page: this.page, size: this.pageSize, sort: this.sort ?? this.defaultSort })
      .subscribe({
        next: p => {
          this.data = p.content ?? [];
          this.total = p.totalElements ?? 0;
          this.totalPages = p.totalPages ?? 0;
          this.loading = false;
          this.emitPage();
        },
        error: () => {
          this.data = [];
          this.total = 0;
          this.totalPages = 0;
          this.loading = false;
          this.failed = true;
          this.emitPage();
        },
      });
  }

  /**
   * Reported after the current change-detection pass: a source that answers synchronously
   * (a cache, `of(...)`) would otherwise change the parent's bindings — e.g. its "1–20 of 42"
   * chip — while Angular is still checking the parent (NG0100).
   */
  private emitPage(): void {
    const report: GridPage = {
      page: this.page, size: this.pageSize, total: this.total, totalPages: this.totalPages,
      ...this.range,
    };
    queueMicrotask(() => this.pageChange.emit(report));
  }
}
