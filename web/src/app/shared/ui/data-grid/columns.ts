import { TemplateRef } from '@angular/core';
import { formatDate } from '@angular/common';
import { ColDef, ColDefField, ValueFormatterParams } from 'ag-grid-community';
import { BadgeVariant } from '../../components/status-badge/status-badge';
import { CellContext, TemplateCellComponent } from './template-cell';
import { StatusCellComponent } from './status-cell';
import { currencyDigits } from '../money/currency-digits';

/** A grid column. Build them with {@link col}, not by hand, so the rules below always hold. */
export type CbaColumn<T> = ColDef<T>;

/** Grid-wide values the column formatters read (set by `app-data-grid` from `LOCALE_ID`). */
export interface GridContext {
  locale: string;
}

export interface ColumnOptions {
  /** Share of the free width (CSS flex-grow). Default 1. Ignored when `width` is set. */
  flex?: number;
  /** Fixed width in px. */
  width?: number;
  minWidth?: number;
  /** Server-side sort on this column's field. Only where the endpoint takes a Spring `Pageable`. */
  sortable?: boolean;
  /** Sorted this way when the grid first shows (the server's default order, made visible). */
  initialSort?: 'asc' | 'desc';
  /**
   * Extra classes on the cells. AG Grid's cells are outside the screen's view encapsulation:
   * style them in the screen's stylesheet under `:host ::ng-deep`.
   */
  cellClass?: string | string[];
  /** Keep the header text for screen readers but don't show it (an icon or action column). */
  hideHeader?: boolean;
  /**
   * Wrap long text onto more lines (the row grows) instead of cutting it off with an ellipsis — for text that must be
   * read whole, such as the source of a regulatory rule. Plain-text columns only.
   */
  wrap?: boolean;
}

export interface MoneyOptions<T> extends ColumnOptions {
  /**
   * Decimal places. Default: the row currency's own (ISO 4217 minor unit — JPY 0, KWD 3, NGN 2), or 2 without a
   * currency; 4 for rates or interest accruals.
   */
  decimals?: 0 | 2 | 3 | 4;
  /** Currency code shown before the amount, read from the row (e.g. `r => r.currencyCode`). */
  currency?: (row: T) => string | undefined;
}

export interface DateOptions extends ColumnOptions {
  /** Angular date format, as for the `date` pipe. Default `dd MMM yyyy`. */
  format?: string;
}

/** A property of the row (or a dotted path into it), as AG Grid's `field` accepts. */
type Field<T> = ColDefField<T>;

function locale(p: ValueFormatterParams): string {
  return (p.context as GridContext | undefined)?.locale ?? 'en-US';
}

/**
 * Common to every column:
 * - `cellDataType: false` — AG Grid would otherwise infer a type from the first rows and
 *   replace the formatter (a boolean column became checkboxes in the restyle spike).
 * - not sortable unless asked: a click on a header must never sort one page locally while the
 *   server holds the rest. A sortable column toggles between two directions, never "unsorted".
 */
function base<T>(colId: string, header: string, o: ColumnOptions): CbaColumn<T> {
  return {
    colId,
    headerName: header,
    cellDataType: false,
    sortable: o.sortable ?? false,
    // Two states only: the server always returns some order, so "unsorted" would be a lie.
    ...(o.sortable ? { sortingOrder: o.initialSort === 'desc' ? ['desc', 'asc'] : ['asc', 'desc'] } : {}),
    ...(o.width ? { width: o.width } : { flex: o.flex ?? 1 }),
    ...(o.minWidth ? { minWidth: o.minWidth } : {}),
    ...(o.initialSort ? { initialSort: o.initialSort } : {}),
    ...(o.wrap
      ? { cellClass: ['cba-cell--wrap', ...([] as string[]).concat(o.cellClass ?? [])] }
      : o.cellClass ? { cellClass: o.cellClass } : {}),
    ...(o.wrap ? { wrapText: true, autoHeight: true } : {}),
    ...(o.hideHeader ? { headerClass: 'cba-header--hidden' } : {}),
  };
}

export const col = {
  /** Plain text. Angular escapes it; a missing value shows as empty. */
  text<T>(field: Field<T>, header: string, o: ColumnOptions = {}): CbaColumn<T> {
    return {
      ...base<T>(field, header, o),
      field,
      valueFormatter: p => (p.value == null ? '' : String(p.value)),
    };
  },

  /** An ISO date/time string, formatted like the `date` pipe in the user's locale. */
  date<T>(field: Field<T>, header: string, o: DateOptions = {}): CbaColumn<T> {
    const format = o.format ?? 'dd MMM yyyy';
    return {
      ...base<T>(field, header, o),
      field,
      valueFormatter: p => (p.value ? formatDate(p.value, format, locale(p)) : ''),
    };
  },

  /** An amount: right-aligned, tabular figures, fixed decimals, optional currency code. */
  money<T>(field: Field<T>, header: string, o: MoneyOptions<T> = {}): CbaColumn<T> {
    const extra = o.cellClass ? ([] as string[]).concat(o.cellClass) : [];
    return {
      ...base<T>(field, header, o),
      field,
      cellClass: ['cba-cell--num', ...extra],
      headerClass: o.hideHeader ? ['cba-header--num', 'cba-header--hidden'] : 'cba-header--num',
      valueFormatter: p => {
        if (p.value == null || p.value === '') return '';
        const amount = Number(p.value);
        if (Number.isNaN(amount)) return String(p.value);
        const ccy = p.data && o.currency ? o.currency(p.data) : undefined;
        const decimals = o.decimals ?? currencyDigits(ccy);
        const text = new Intl.NumberFormat(locale(p), {
          minimumFractionDigits: decimals,
          maximumFractionDigits: decimals,
        }).format(amount);
        return ccy ? `${ccy} ${text}` : text;
      },
    };
  },

  /**
   * A whole number (members, groups): right-aligned with tabular figures and the header on the
   * right, like `money`, without decimals or a currency (restyle 3a-4b).
   */
  count<T>(field: Field<T>, header: string, o: ColumnOptions = {}): CbaColumn<T> {
    const extra = o.cellClass ? ([] as string[]).concat(o.cellClass) : [];
    return {
      ...base<T>(field, header, o),
      field,
      cellClass: ['cba-cell--num', ...extra],
      headerClass: o.hideHeader ? ['cba-header--num', 'cba-header--hidden'] : 'cba-header--num',
    };
  },

  /** A status value shown as the shared `app-status-badge`; `variant` picks its colour. */
  status<T>(field: Field<T>, header: string, variant: (value: string, row: T) => BadgeVariant,
            o: ColumnOptions = {}): CbaColumn<T> {
    return {
      ...base<T>(field, header, o),
      field,
      cellRenderer: StatusCellComponent,
      cellRendererParams: { variant },
    };
  },

  /**
   * Anything else, from an `<ng-template let-row>` in the screen's template (badges, links,
   * buttons). Declare the template outside any `@if` and read it with
   * `@ViewChild(..., { static: true })` so it exists before the columns are built.
   */
  template<T>(colId: string, header: string, template: TemplateRef<CellContext<T>>,
              o: ColumnOptions & { field?: Field<T> } = {}): CbaColumn<T> {
    return {
      ...base<T>(colId, header, o),
      ...(o.field ? { field: o.field } : {}),
      cellRenderer: TemplateCellComponent,
      cellRendererParams: { template },
    };
  },
};
