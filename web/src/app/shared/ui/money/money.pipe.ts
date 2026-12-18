import { formatCurrency, formatNumber, getCurrencySymbol } from '@angular/common';
import { inject, LOCALE_ID, Pipe, PipeTransform } from '@angular/core';

/**
 * An amount in its own currency: `{{ loan.principalAmount | money:loan.currencyCode }}`.
 *
 * With a currency code it is exactly `currency:code:'symbol':digits`. Without one it is a plain
 * number — never the `currency` pipe's own fallback, `DEFAULT_CURRENCY_CODE` (USD), which put a
 * dollar sign on every naira loan whose code was missing.
 */
@Pipe({ name: 'money', standalone: true })
export class MoneyPipe implements PipeTransform {
  private readonly locale = inject(LOCALE_ID);

  transform(value: number | string | null | undefined, currencyCode: string | null | undefined,
            digitsInfo = '1.2-2'): string | null {
    if (value == null || value === '') return null;
    const amount = Number(value);
    if (Number.isNaN(amount)) return null;
    return currencyCode
      ? formatCurrency(amount, this.locale, getCurrencySymbol(currencyCode, 'wide', this.locale), currencyCode, digitsInfo)
      : formatNumber(amount, this.locale, digitsInfo);
  }
}
