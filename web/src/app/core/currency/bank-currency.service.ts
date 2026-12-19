import { Injectable, inject } from '@angular/core';
import { Observable, of } from 'rxjs';
import { catchError, finalize, map, shareReplay, tap } from 'rxjs/operators';
import { ApiService } from '../api/api.service';

/**
 * The bank's own currency — the global configuration `functional-currency` (IAS 21), read once
 * from `GET /configurations/functional-currency` (ADMIN and TELLER may read it). New records are
 * pre-filled with it; the backend applies the same default when a request sends no currency (C.1).
 *
 * Never a hard-coded USD: when the value can't be read, forms leave the field empty (and the
 * backend still chooses the bank's currency), rather than guessing.
 */
@Injectable({ providedIn: 'root' })
export class BankCurrencyService {
  private readonly api = inject(ApiService);

  /** Only a successful answer is kept; a failed read is retried by the next caller. */
  private cached: string | null = null;
  private inFlight$: Observable<string | null> | null = null;

  /** The bank's ISO 4217 code, or null when it can't be read. */
  code(): Observable<string | null> {
    if (this.cached) return of(this.cached);
    if (!this.inFlight$) {
      this.inFlight$ = this.api
        .get<{ currencyCode: string }>('/configurations/functional-currency')
        .pipe(
          map((r) => r?.currencyCode || null),
          tap((c) => {
            if (c) this.cached = c;
          }),
          catchError(() => of(null)),
          finalize(() => {
            this.inFlight$ = null;
          }),
          shareReplay(1),
        );
    }
    return this.inFlight$;
  }

  /**
   * Sets `target[key]` to the bank's currency once it is known — only if the field is still empty,
   * so a code someone already typed or chose is never overwritten.
   */
  fillIfEmpty<K extends string>(target: { [P in K]?: string | null }, key: K): void {
    this.code().subscribe((c) => {
      if (c && !target[key]) target[key] = c;
    });
  }
}
