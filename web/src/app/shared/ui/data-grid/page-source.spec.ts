import { pageRange, toSpringSort } from './page-source';

describe('toSpringSort', () => {
  it('is undefined when no column is sorted', () => {
    expect(toSpringSort([])).toBeUndefined();
    expect(toSpringSort([{ colId: 'a', sort: null }, { colId: 'b' }])).toBeUndefined();
  });

  it('maps the sorted column to Spring field,dir', () => {
    expect(toSpringSort([{ colId: 'a', sort: null }, { colId: 'changedAt', sort: 'desc', sortIndex: 0 }]))
      .toBe('changedAt,desc');
    expect(toSpringSort([{ colId: 'amount', sort: 'asc' }])).toBe('amount,asc');
  });

  it('takes the first in sort order when several are sorted', () => {
    expect(toSpringSort([
      { colId: 'b', sort: 'asc', sortIndex: 1 },
      { colId: 'a', sort: 'desc', sortIndex: 0 },
    ])).toBe('a,desc');
  });
});

describe('pageRange', () => {
  it('gives 1-based from/to for a page', () => {
    expect(pageRange(0, 20, 45)).toEqual({ from: 1, to: 20 });
    expect(pageRange(1, 20, 45)).toEqual({ from: 21, to: 40 });
    expect(pageRange(2, 20, 45)).toEqual({ from: 41, to: 45 });
  });

  it('is 0–0 when there is nothing', () => {
    expect(pageRange(0, 20, 0)).toEqual({ from: 0, to: 0 });
  });
});
