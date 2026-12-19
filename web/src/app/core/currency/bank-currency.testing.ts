import { Provider } from '@angular/core';
import { of } from 'rxjs';
import { BankCurrencyService } from './bank-currency.service';

/**
 * A synchronous BankCurrencyService for component specs: `code()` answers at once and
 * `fillIfEmpty` follows the real rule (only an empty field is filled). Pass null to test a bank
 * currency that can't be read.
 */
export function provideBankCurrency(code: string | null = 'NGN'): Provider {
  const stub: Pick<BankCurrencyService, 'code' | 'fillIfEmpty'> = {
    code: () => of(code),
    fillIfEmpty: (target, key) => {
      if (code && !target[key]) target[key] = code;
    },
  };
  return { provide: BankCurrencyService, useValue: stub };
}
