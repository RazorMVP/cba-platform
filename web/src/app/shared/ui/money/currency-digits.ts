/**
 * How many decimal places an amount in this currency has: its ISO 4217 minor unit — NGN, USD, GBP 2, JPY and XOF 0,
 * KWD and BHD 3. Read from the platform's `Intl` data (the same CLDR table the backend's `java.util.Currency` follows);
 * Angular 22 no longer exports `getCurrencyDigits`. A missing or unreadable code gives 2.
 */
const cache = new Map<string, number>();

export function currencyDigits(code: string | null | undefined): number {
  if (!code) return 2;
  const known = cache.get(code);
  if (known !== undefined) return known;
  let digits: number;
  try {
    digits = new Intl.NumberFormat('en', { style: 'currency', currency: code }).resolvedOptions().maximumFractionDigits ?? 2;
  } catch {
    digits = 2; // not an ISO 4217 code: show it like the common case rather than fail the screen
  }
  cache.set(code, digits);
  return digits;
}

/** The `number` pipe format for an amount in this currency: `'1.2-2'` for NGN, `'1.0-0'` for JPY, `'1.3-3'` for KWD. */
export function currencyFormat(code: string | null | undefined): string {
  const d = currencyDigits(code);
  return `1.${d}-${d}`;
}
