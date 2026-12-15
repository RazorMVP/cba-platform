import { Observable } from 'rxjs';
import { PageResponse } from '../../../core/models/api-response.model';

/** One page asked of the server, in Spring Data's terms (`page` is 0-based). */
export interface PageRequest {
  page: number;
  size: number;
  /** Spring `sort` parameter, e.g. `changedAt,desc`; absent = the endpoint's own order. */
  sort?: string;
}

/** Where a server-paged grid gets its rows: usually a service method over `ApiService.getPage`. */
export type PageSource<T> = (request: PageRequest) => Observable<PageResponse<T>>;

/** The grid's sort state, one entry per column (AG Grid's `getColumnState()` shape). */
export interface ColumnSort {
  colId: string;
  sort?: 'asc' | 'desc' | null;
  sortIndex?: number | null;
}

/**
 * AG Grid's sort state → Spring's `sort` parameter (`field,dir`) for the first sorted column,
 * or undefined when nothing is sorted. The grid sorts by one column at a time (no multi-sort
 * key is enabled), so one value is all a request needs.
 */
export function toSpringSort(state: readonly ColumnSort[]): string | undefined {
  const sorted = state
    .filter((c): c is ColumnSort & { sort: 'asc' | 'desc' } => c.sort === 'asc' || c.sort === 'desc')
    .sort((a, b) => (a.sortIndex ?? 0) - (b.sortIndex ?? 0));
  return sorted.length ? `${sorted[0].colId},${sorted[0].sort}` : undefined;
}

/** "21–40 of 42" figures for a page; `from` and `to` are 1-based, both 0 when empty. */
export function pageRange(page: number, size: number, total: number): { from: number; to: number } {
  if (total <= 0) return { from: 0, to: 0 };
  return { from: page * size + 1, to: Math.min((page + 1) * size, total) };
}
