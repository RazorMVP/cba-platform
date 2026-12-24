import { TemplateRef } from '@angular/core';
import { ValueFormatterParams } from 'ag-grid-community';
import { CbaColumn, col } from './columns';
import { StatusCellComponent } from './status-cell';
import { CellContext, TemplateCellComponent } from './template-cell';

interface Row { name: string; amount: number | null; ccy?: string; at?: string; status: string }

function format(c: CbaColumn<Row>, value: unknown, data?: Partial<Row>, locale = 'en-US'): string {
  const fn = c.valueFormatter as (p: ValueFormatterParams<Row>) => string;
  return fn({ value, data, context: { locale } } as ValueFormatterParams<Row>);
}

describe('col helpers', () => {
  it('every helper turns off AG Grid type inference and is not sortable by default', () => {
    const tpl = {} as TemplateRef<CellContext<Row>>;
    const all = [
      col.text<Row>('name', 'Name'),
      col.date<Row>('at', 'At'),
      col.money<Row>('amount', 'Amount'),
      col.count<Row>('amount', 'Count'),
      col.status<Row>('status', 'Status', () => 'success'),
      col.template<Row>('x', 'X', tpl),
    ];
    for (const c of all) {
      expect(c.cellDataType).toBe(false);
      expect(c.sortable).toBe(false);
    }
  });

  it('no helper sets a string cell renderer', () => {
    const tpl = {} as TemplateRef<CellContext<Row>>;
    expect(col.text<Row>('name', 'N').cellRenderer).toBeUndefined();
    expect(col.status<Row>('status', 'S', () => 'info').cellRenderer).toBe(StatusCellComponent);
    expect(col.template<Row>('t', 'T', tpl).cellRenderer).toBe(TemplateCellComponent);
  });

  it('sets width or flex, sort and classes from options', () => {
    const c = col.text<Row>('name', 'Name', { width: 64, sortable: true, initialSort: 'desc', cellClass: 'x', hideHeader: true });
    expect(c.width).toBe(64);
    expect(c.flex).toBeUndefined();
    expect(c.sortable).toBe(true);
    expect(c.initialSort).toBe('desc');
    expect(c.sortingOrder).toEqual(['desc', 'asc']);
    expect(col.text<Row>('name', 'N', { sortable: true }).sortingOrder).toEqual(['asc', 'desc']);
    expect(col.text<Row>('name', 'N').sortingOrder).toBeUndefined();
    expect(c.cellClass).toBe('x');
    expect(c.headerClass).toBe('cba-header--hidden');
    expect(col.text<Row>('name', 'Name').flex).toBe(1);
  });

  it('text: returns the raw text (Angular escapes it when rendering) and empty for null', () => {
    const c = col.text<Row>('name', 'Name');
    expect(format(c, '<b>Ada</b>')).toBe('<b>Ada</b>');
    expect(format(c, null)).toBe('');
  });

  it('date: formats like the date pipe, empty for none', () => {
    const c = col.date<Row>('at', 'At', { format: 'dd MMM yyyy' });
    expect(format(c, '2026-12-15T12:00:00')).toBe('15 Dec 2026');
    expect(format(c, undefined)).toBe('');
  });

  it('money: fixed decimals, grouping, currency from the row, right-aligned', () => {
    const c = col.money<Row>('amount', 'Amount', { currency: r => r.ccy });
    expect(format(c, 1234567.5, { ccy: 'NGN' })).toBe('NGN 1,234,567.50');
    expect(format(c, -20, {})).toBe('-20.00');
    expect(format(c, null)).toBe('');
    expect(format(c, 'n/a')).toBe('n/a');
    expect(c.cellClass).toEqual(['cba-cell--num']);
    expect(c.headerClass).toBe('cba-header--num');
    expect(format(col.money<Row>('amount', 'Rate', { decimals: 4 }), 0.1)).toBe('0.1000');
  });

  it("money: the row currency's own decimals unless decimals is given", () => {
    const c = col.money<Row>('amount', 'Amount', { currency: r => r.ccy });
    expect(format(c, 15000, { ccy: 'JPY' })).toBe('JPY 15,000');
    expect(format(c, 1250.5, { ccy: 'KWD' })).toBe('KWD 1,250.500');
    expect(format(col.money<Row>('amount', 'Accrued', { currency: r => r.ccy, decimals: 4 }), 1.5, { ccy: 'JPY' }))
      .toBe('JPY 1.5000');
  });

  it('count: right-aligned with its header on the right, value untouched', () => {
    const c = col.count<Row>('amount', 'Members', { sortable: true, cellClass: 'x' });
    expect(c.field).toBe('amount');
    expect(c.valueFormatter).toBeUndefined();
    expect(c.cellClass).toEqual(['cba-cell--num', 'x']);
    expect(c.headerClass).toBe('cba-header--num');
    expect(c.sortable).toBe(true);
  });

  it('wrap: the text runs onto more lines and the row grows, other classes kept (L.4b)', () => {
    const c = col.text<{ s: string }>('s', 'Source', { wrap: true, cellClass: 'x' });
    expect(c.wrapText).toBe(true);
    expect(c.autoHeight).toBe(true);
    expect(c.cellClass).toEqual(['cba-cell--wrap', 'x']);
    const plain = col.text<{ s: string }>('s', 'Source');
    expect(plain.wrapText).toBeUndefined();
    expect(plain.autoHeight).toBeUndefined();
  });
});
