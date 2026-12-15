import { TestBed } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';
import { CellKeyDownEvent, RowClickedEvent } from 'ag-grid-community';
import { PageResponse } from '../../../core/models/api-response.model';
import { col } from './columns';
import { DataGridComponent, GridPage } from './data-grid';
import { PageRequest } from './page-source';

interface Row { id: string; name: string }

const rows = (n: number, offset = 0): Row[] =>
  Array.from({ length: n }, (_, i) => ({ id: `r${i + offset}`, name: `Row ${i + offset}` }));

function page(content: Row[], total: number, totalPages: number): PageResponse<Row> {
  return { content, totalElements: total, totalPages, size: 20, number: 0 };
}

describe('DataGridComponent', () => {
  beforeEach(() => TestBed.configureTestingModule({ imports: [DataGridComponent] }));

  function create(inputs: Record<string, unknown>) {
    const fixture = TestBed.createComponent(DataGridComponent<Row>);
    fixture.componentRef.setInput('columns', [col.text<Row>('name', 'Name', { sortable: true })]);
    for (const [k, v] of Object.entries(inputs)) fixture.componentRef.setInput(k, v);
    fixture.detectChanges();
    return { fixture, grid: fixture.componentInstance, el: fixture.nativeElement as HTMLElement };
  }

  describe('server-paged', () => {
    it('asks for page 0 with the default sort and reports the page (after the check)', async () => {
      const source = vi.fn((_: PageRequest) => of(page(rows(20), 45, 3)));
      const pages: GridPage[] = [];
      const fixture = TestBed.createComponent(DataGridComponent<Row>);
      fixture.componentInstance.pageChange.subscribe(p => pages.push(p));
      fixture.componentRef.setInput('columns', [col.text<Row>('name', 'Name')]);
      fixture.componentRef.setInput('defaultSort', 'name,asc');
      fixture.componentRef.setInput('pageSource', source);
      fixture.detectChanges();
      expect(source).toHaveBeenCalledWith({ page: 0, size: 20, sort: 'name,asc' });
      expect(pages).toHaveLength(0);
      await Promise.resolve();
      expect(pages.at(-1)).toEqual({ page: 0, size: 20, total: 45, totalPages: 3, from: 1, to: 20 });
      expect(fixture.componentInstance.data).toHaveLength(20);
    });

    it('Prev/Next stay within the pages and reload', () => {
      const source = vi.fn((r: PageRequest) => of(page(rows(20, r.page * 20), 45, 3)));
      const { grid } = create({ pageSource: source });
      grid.nextPage(); grid.nextPage(); grid.nextPage();
      expect(grid.page).toBe(2);
      expect(source).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 }));
      grid.prevPage(); grid.prevPage(); grid.prevPage();
      expect(grid.page).toBe(0);
      expect(source).toHaveBeenCalledTimes(5); // init + 2 next + 2 prev
    });

    it('a new source (new filters) starts again at page 0', () => {
      const first = vi.fn(() => of(page(rows(20), 45, 3)));
      const { fixture, grid } = create({ pageSource: first });
      grid.nextPage();
      const second = vi.fn(() => of(page(rows(5), 5, 1)));
      fixture.componentRef.setInput('pageSource', second);
      fixture.detectChanges();
      expect(grid.page).toBe(0);
      expect(second).toHaveBeenCalledWith(expect.objectContaining({ page: 0 }));
    });

    it('shows the pager only when there is a page to show', () => {
      const { el } = create({ pageSource: () => of(page(rows(3), 3, 1)) });
      expect(el.querySelector('.cba-grid__pager')?.textContent).toContain('Page 1 of 1');
    });

    it('shows skeleton rows while loading', () => {
      const pending = new Subject<PageResponse<Row>>();
      const { fixture, el } = create({ pageSource: () => pending });
      expect(el.querySelector('.cba-grid__skeleton')).not.toBeNull();
      pending.next(page(rows(1), 1, 1));
      fixture.detectChanges();
      expect(el.querySelector('.cba-grid__skeleton')).toBeNull();
    });

    it('shows the error text when the request fails, and no pager', () => {
      const { el, grid } = create({ pageSource: () => throwError(() => new Error('down')), errorText: 'Failed to load.' });
      expect(grid.failed).toBe(true);
      expect(el.querySelector('[role="alert"]')?.textContent).toContain('Failed to load.');
      expect(el.querySelector('.cba-grid__pager')).toBeNull();
    });

    it('shows the empty text when the page is empty', () => {
      const { el } = create({ pageSource: () => of(page([], 0, 0)), emptyText: 'Nothing here.' });
      expect(el.textContent).toContain('Nothing here.');
    });

    it('sortable columns never sort the loaded page locally', () => {
      const { grid } = create({ pageSource: () => of(page(rows(2), 2, 1)) });
      const comparator = grid.colDefs[0].comparator as (a: unknown, b: unknown) => number;
      expect(comparator('a', 'b')).toBe(0);
    });
  });

  describe('client-side', () => {
    it('shows the given rows with no pager and no request', () => {
      const { grid, el } = create({ rows: rows(3) });
      expect(grid.data).toHaveLength(3);
      expect(grid.paged).toBe(false);
      expect(el.querySelector('.cba-grid__pager')).toBeNull();
      expect(grid.colDefs[0].comparator).toBeUndefined();
    });
  });

  describe('row activation', () => {
    it('emits on row click and on Enter, not on other keys', () => {
      const { grid } = create({ rows: rows(1) });
      const seen: Row[] = [];
      grid.rowActivated.subscribe(r => seen.push(r));
      const row = rows(1)[0];
      grid.onRowClicked({ data: row } as RowClickedEvent<Row>);
      grid.onCellKeyDown({ data: row, event: new KeyboardEvent('keydown', { key: 'Enter' }) } as unknown as CellKeyDownEvent<Row>);
      grid.onCellKeyDown({ data: row, event: new KeyboardEvent('keydown', { key: 'ArrowDown' }) } as unknown as CellKeyDownEvent<Row>);
      expect(seen).toHaveLength(2);
    });

    it('marks the active row by id', () => {
      const { grid } = create({ rows: rows(2), rowId: (r: Row) => r.id, activeRowId: 'r1' });
      const rule = grid.rowClassRules['cba-row--active'] as (p: { data?: Row }) => boolean;
      expect(rule({ data: { id: 'r1', name: '' } })).toBe(true);
      expect(rule({ data: { id: 'r0', name: '' } })).toBe(false);
    });
  });

  // Through AG Grid's real API, with the grid's own module list. Tests run in development
  // mode, where ValidationModule names any module a call needs but the grid didn't register;
  // in production the same call is missing silently (a header click that does nothing).
  describe('with the real AG Grid API', () => {
    let errors: unknown[][];
    beforeEach(() => {
      errors = [];
      vi.spyOn(console, 'error').mockImplementation((...a: unknown[]) => { errors.push(a); });
      vi.spyOn(console, 'warn').mockImplementation((...a: unknown[]) => { errors.push(a); });
    });
    afterEach(() => vi.restoreAllMocks());

    async function ready(inputs: Record<string, unknown>) {
      const made = create(inputs);
      await made.fixture.whenStable();
      const api = (made.grid as unknown as { api?: import('ag-grid-community').GridApi<Row> }).api;
      expect(api).toBeDefined();
      return { ...made, api: api! };
    }

    it('a header sort goes to the server as Spring sort, from page 0', async () => {
      const source = vi.fn((_: PageRequest) => of(page(rows(3), 3, 1)));
      const { grid, api } = await ready({ pageSource: source });
      grid.page = 1;
      api.applyColumnState({ state: [{ colId: 'name', sort: 'desc' }] });
      await new Promise(r => setTimeout(r)); // AG Grid dispatches sortChanged asynchronously
      expect(source).toHaveBeenLastCalledWith({ page: 0, size: 20, sort: 'name,desc' });
      expect(errors).toEqual([]);
    });

    it('changing the active row re-marks the rows in place, without rebuilding them', async () => {
      const { fixture, el } = await ready({ rows: rows(2), rowId: (r: Row) => r.id, activeRowId: null });
      const rowEl = () => el.querySelector('[row-id="r1"]');
      const before = rowEl();
      expect(before).not.toBeNull();
      expect(before!.classList.contains('cba-row--active')).toBe(false);
      fixture.componentRef.setInput('activeRowId', 'r1');
      fixture.detectChanges();
      await fixture.whenStable();
      // The same element: focus saved on a cell of this row (a sheet opened from it) can come back.
      expect(rowEl()).toBe(before);
      expect(before!.classList.contains('cba-row--active')).toBe(true);
      expect(errors).toEqual([]);
    });
  });
});
