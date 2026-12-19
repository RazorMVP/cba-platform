import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';
import { ApiService } from '../api/api.service';
import { BankCurrencyService } from './bank-currency.service';

describe('BankCurrencyService (C.1)', () => {
  let api: { get: ReturnType<typeof vi.fn> };

  function make(): BankCurrencyService {
    TestBed.configureTestingModule({ providers: [{ provide: ApiService, useValue: api }] });
    return TestBed.inject(BankCurrencyService);
  }

  beforeEach(() => {
    api = { get: vi.fn().mockReturnValue(of({ currencyCode: 'NGN' })) };
  });

  it('reads GET /configurations/functional-currency once and keeps the answer', () => {
    const svc = make();
    const seen: (string | null)[] = [];
    svc.code().subscribe(c => seen.push(c));
    svc.code().subscribe(c => seen.push(c));
    expect(seen).toEqual(['NGN', 'NGN']);
    expect(api.get).toHaveBeenCalledTimes(1);
    expect(api.get).toHaveBeenCalledWith('/configurations/functional-currency');
  });

  it('answers null when it cannot be read — never USD — and tries again next time', () => {
    api.get.mockReturnValueOnce(throwError(() => new Error('down')));
    const svc = make();
    let first: string | null | undefined;
    svc.code().subscribe(c => (first = c));
    expect(first).toBeNull();
    let second: string | null | undefined;
    svc.code().subscribe(c => (second = c));
    expect(second).toBe('NGN');
    expect(api.get).toHaveBeenCalledTimes(2);
  });

  it('fillIfEmpty fills an empty field and never overwrites a chosen one', () => {
    const svc = make();
    const empty: { currencyCode?: string } = { currencyCode: '' };
    const chosen = { currencyCode: 'KES' };
    svc.fillIfEmpty(empty, 'currencyCode');
    svc.fillIfEmpty(chosen, 'currencyCode');
    expect(empty.currencyCode).toBe('NGN');
    expect(chosen.currencyCode).toBe('KES');
  });
});
