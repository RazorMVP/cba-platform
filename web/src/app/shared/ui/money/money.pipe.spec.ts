import { CurrencyPipe } from '@angular/common';
import { TestBed } from '@angular/core/testing';
import { MoneyPipe } from './money.pipe';

describe('MoneyPipe', () => {
  let money: MoneyPipe;
  let currency: CurrencyPipe;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [MoneyPipe, CurrencyPipe] });
    money = TestBed.inject(MoneyPipe);
    currency = TestBed.inject(CurrencyPipe);
  });

  it('with a code it is exactly the currency pipe with symbol display', () => {
    for (const [v, code, digits] of [[125000, 'NGN', '1.2-2'], [1234.5, 'USD', '1.0-0'], [99.999, 'GBP', '1.2-2']] as const) {
      expect(money.transform(v, code, digits)).toBe(currency.transform(v, code, 'symbol', digits));
    }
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
    expect(money.transform('12.5', 'NGN')).toBe(currency.transform(12.5, 'NGN', 'symbol', '1.2-2'));
  });
});
