import { formatNumber } from '@angular/common';
import { inject, LOCALE_ID, Pipe, PipeTransform } from '@angular/core';
import { currencyDigits } from './currency-digits';

/**
 * An amount in its own currency: `{{ loan.principalAmount | money:loan.currencyCode }}` →
 * `NGN 3,000,000.00` — the ISO code, a space, the number: the same as a grid's `col.money`, so a
 * list, its sheet and the detail page show one amount the same way.
 *
 * Not the `currency` pipe: with a missing code it falls back to `DEFAULT_CURRENCY_CODE` (USD) and
 * puts a dollar sign on a naira loan; and with a code it has no symbol for in the locale it writes
 * `NGN3,000,000.00`. Without a code this is a plain number.
 *
 * Decimals are the currency's own (its ISO 4217 minor unit): `JPY 15,000`, `KWD 1,250.500`, `NGN 3,000,000.00`. Until
 * cont. 163 every amount had two, so a yen amount showed `.00` and a dinar amount lost a digit. Pass a format
 * (`'1.0-0'`) to choose; without a code it is two.
 */
@Pipe({ name: 'money', standalone: true })
export class MoneyPipe implements PipeTransform {
  private readonly locale = inject(LOCALE_ID);

  transform(value: number | string | null | undefined, currencyCode: string | null | undefined,
            digitsInfo?: string): string | null {
    if (value == null || value === '') return null;
    const amount = Number(value);
    if (Number.isNaN(amount)) return null;
    const digits = currencyDigits(currencyCode);
    const text = formatNumber(amount, this.locale, digitsInfo ?? `1.${digits}-${digits}`);
    return currencyCode ? `${currencyCode} ${text}` : text;
  }
}
