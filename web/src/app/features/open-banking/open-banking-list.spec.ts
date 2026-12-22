import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { OpenBankingListComponent } from './open-banking-list';
import { OpenBankingService, Consent } from './open-banking.service';

type Svc = Record<'listConsents', ReturnType<typeof vi.fn>>;

function consent(over: Partial<Consent> = {}): Consent {
  return {
    consentId: 'ob-1', consentType: 'AISP', customerId: 'c1', customerName: 'Jo Obi',
    tppClientId: 'org-1', tppName: 'Acme TPP', scopes: ['accounts_read', 'balances_read'],
    status: 'AUTHORISED', expiryDate: null, createdAt: '2026-01-01T00:00:00Z', updatedAt: null,
    initiation: null, paymentId: null, consumedAt: null,
    ...over,
  };
}

function page(content: Consent[], totalElements = content.length, totalPages = 1) {
  return of({ content, totalElements, totalPages, size: 20, number: 0 });
}

describe('OpenBankingListComponent', () => {
  let svc: Svc;
  let query: Record<string, string>;

  beforeEach(() => {
    query = {};
    svc = { listConsents: vi.fn().mockReturnValue(page([consent()])) };
    TestBed.configureTestingModule({
      imports: [OpenBankingListComponent],
      providers: [
        provideRouter([]),
        { provide: OpenBankingService, useValue: svc },
        { provide: ActivatedRoute, useValue: { snapshot: { get queryParamMap() { return convertToParamMap(query); } } } },
      ],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(OpenBankingListComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('gives the grid a source that asks the server for the requested page', () => {
    const c = make();
    c.source({ page: 2, size: 20 }).subscribe();
    expect(svc.listConsents).toHaveBeenLastCalledWith(
      { type: undefined, status: undefined, tppClientId: undefined, customerId: undefined }, 2, 20);
  });

  it('takes the TPP filter from the URL (link from the TPP registry)', () => {
    query = { tppClientId: 'org-9' };
    const c = make();
    expect(c.tppClientId).toBe('org-9');
    c.source({ page: 0, size: 20 }).subscribe();
    expect(svc.listConsents).toHaveBeenLastCalledWith(expect.objectContaining({ tppClientId: 'org-9' }), 0, 20);
  });

  it('a filter change hands the grid a new source (it restarts at page 1) carrying the filters', () => {
    const c = make();
    const before = c.source;
    c.setType('PISP');
    expect(c.source).not.toBe(before);
    c.statusFilter = 'CONSUMED';
    c.reload();
    c.source({ page: 0, size: 20 }).subscribe();
    expect(svc.listConsents).toHaveBeenLastCalledWith(
      expect.objectContaining({ type: 'PISP', status: 'CONSUMED' }), 0, 20);
  });

  it('clearing a scope chip drops that filter', () => {
    query = { tppClientId: 'org-9', customerId: 'c1' };
    const c = make();
    c.clearTpp();
    c.clearCustomer();
    c.source({ page: 0, size: 20 }).subscribe();
    expect(svc.listConsents).toHaveBeenLastCalledWith(
      expect.objectContaining({ tppClientId: undefined, customerId: undefined }), 0, 20);
  });

  it('labels statuses in words and types by category', () => {
    const c = make();
    expect(c.statusLabel('AWAITING_AUTHORISATION')).toBe('Awaiting authorisation');
    expect(c.statusLabel('')).toBe('All statuses');
    expect(c.statusVariant('AUTHORISED')).toBe('success');
    expect(c.statusVariant('CONSUMED')).toBe('info');
    expect(c.statusVariant('REVOKED')).toBe('neutral');
    expect(c.typeVariant('AISP')).toBe('info');
    expect(c.typeVariant('PISP')).toBe('primary');
    expect(c.typeVariant('CBPII')).toBe('neutral');
  });
});
