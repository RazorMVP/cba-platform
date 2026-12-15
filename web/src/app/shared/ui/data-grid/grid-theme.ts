import { themeQuartz } from 'ag-grid-community';

/**
 * The grid's look, from our tokens only — the same variables the `.data-table` class reads
 * (`_shared-classes.scss`), so a grid sits next to a hand-written table in v1 and follows v2.
 * Values are `var(--cba-*)`/`var(--color-*)` strings: AG Grid resolves them in the browser, so
 * switching `html[data-theme]` restyles every grid with no JavaScript.
 *
 * Row and header heights are what a `.data-table` row measures: cell padding top + bottom plus
 * one line of text.
 */
export const cbaGridTheme = themeQuartz.withParams({
  fontFamily: 'var(--cba-font-primary)',
  fontSize: 'var(--cba-text-sm)',
  dataFontSize: 'var(--cba-text-sm)',
  foregroundColor: 'var(--color-text)',
  cellTextColor: 'var(--color-text)',
  backgroundColor: 'var(--bg-card)',
  chromeBackgroundColor: 'var(--bg-card)',
  accentColor: 'var(--cba-color-focus-ring)',
  borderColor: 'var(--cba-color-divider)',
  browserColorScheme: 'light',

  wrapperBorder: false,
  wrapperBorderRadius: 0,
  columnBorder: false,
  rowBorder: { width: 1, style: 'solid', color: 'var(--cba-color-divider)' },
  rowHoverColor: 'var(--cba-color-bg-row-hover)',

  headerBackgroundColor: 'var(--cba-color-table-header-bg)',
  headerTextColor: 'var(--color-muted)',
  headerFontSize: 'var(--cba-text-xs)',
  headerFontWeight: 600,
  headerRowBorder: { width: 1, style: 'solid', color: 'var(--cba-color-divider-strong)' },
  headerColumnBorder: false,
  headerColumnResizeHandleColor: 'transparent',
  headerCellHoverBackgroundColor: 'transparent',

  cellHorizontalPadding: 'var(--cba-space-table-cell-x)',
  rowHeight: { calc: '2 * var(--cba-space-table-cell-y) + var(--cba-line-height-normal) * var(--cba-text-sm)' },
  headerHeight: { calc: '2 * var(--cba-space-table-cell-y) + var(--cba-line-height-normal) * var(--cba-text-xs)' },
  autoHeightMinBodyHeight: 0,
});
