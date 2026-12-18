import { TestBed } from '@angular/core/testing';
import { col } from '../data-grid';
import { MoneyPipe } from './money.pipe';

describe('MoneyPipe', () => {
  let money: MoneyPipe;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [MoneyPipe] });
    money = TestBed.inject(MoneyPipe);
  });

  it('the ISO code, a space, the number — whatever the currency', () => {
    expect(money.transform(3000000, 'NGN')).toBe('NGN 3,000,000.00');
    expect(money.transform(1234.5, 'USD', '1.0-0')).toBe('USD 1,235');
    expect(money.transform(-45000, 'GBP')).toBe('GBP -45,000.00');
  });

  it('reads the same as a grid money column (list, sheet and detail agree)', () => {
    const fmt = col.money<{ a: number; c: string }>('a', 'A', { currency: r => r.c }).valueFormatter as (p: unknown) => string;
    const row = { a: 1589007.13, c: 'NGN' };
    expect(money.transform(row.a, row.c)).toBe(fmt({ value: row.a, data: row, context: { locale: 'en-US' } }));
  });

  it('without a code it is a plain number, never a dollar amount', () => {
    expect(money.transform(125000, undefined)).toBe('125,000.00');
    expect(money.transform(125000, null, '1.0-0')).toBe('125,000');
    expect(money.transform(125000, '')).toBe('125,000.00');
  });

  it('nothing for no value or a value that is not a number', () => {
    expect(money.transform(null, 'NGN')).toBeNull();
    expect(money.transform(undefined, 'NGN')).toBeNull();
    expect(money.transform('', 'NGN')).toBeNull();
    expect(money.transform('abc', 'NGN')).toBeNull();
    expect(money.transform('12.5', 'NGN')).toBe('NGN 12.50');
  });
});
