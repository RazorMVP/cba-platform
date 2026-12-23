import { currencyDigits } from './currency-digits';

describe('currencyDigits', () => {
  it("is the currency's ISO 4217 minor unit", () => {
    expect(currencyDigits('NGN')).toBe(2);
    expect(currencyDigits('USD')).toBe(2);
    expect(currencyDigits('KES')).toBe(2);
    expect(currencyDigits('JPY')).toBe(0);
    expect(currencyDigits('XOF')).toBe(0);
    expect(currencyDigits('KWD')).toBe(3);
    expect(currencyDigits('BHD')).toBe(3);
  });

  it('is 2 with no code or one that is not ISO 4217', () => {
    expect(currencyDigits(undefined)).toBe(2);
    expect(currencyDigits(null)).toBe(2);
    expect(currencyDigits('')).toBe(2);
    expect(currencyDigits('US')).toBe(2);
  });
});
