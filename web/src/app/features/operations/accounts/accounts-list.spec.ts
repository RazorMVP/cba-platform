import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter, Router } from '@angular/router';
import { of } from 'rxjs';
import { AccountsListComponent } from './accounts-list';
import { Account, AccountService } from './account.service';

describe('AccountsListComponent', () => {
  let svc: { list: ReturnType<typeof vi.fn> };

  beforeEach(() => {
    svc = {
      list: vi.fn().mockReturnValue(
        of({ content: [{ id: 'a1', accountType: 'SAVINGS', status: 'ACTIVE', balance: 10, currencyCode: 'NGN' }],
             totalElements: 1, totalPages: 1, size: 20, number: 0 }),
      ),
    };
    TestBed.configureTestingModule({
      imports: [AccountsListComponent],
      providers: [provideRouter([]), { provide: AccountService, useValue: svc }],
    });
  });

  function render() {
    const fixture = TestBed.createComponent(AccountsListComponent);
    fixture.detectChanges();
    return { fixture, c: fixture.componentInstance, el: fixture.nativeElement as HTMLElement };
  }

  it('the grid asks for the first page with no type filter on init', () => {
    render();
    expect(svc.list).toHaveBeenCalledWith(0, 20, undefined, undefined);
  });

  it('builds the columns; none sorts (the endpoint has no sort parameter)', () => {
    const { c } = render();
    expect(c.columns.map(x => x.colId)).toEqual(
      ['accountNumber', 'customerName', 'accountType', 'productName', 'balance', 'status', 'openedDate', 'open']);
    expect(c.columns.filter(x => x.sortable)).toHaveLength(0);
  });

  it('the balance shows the account\'s own currency and is red below zero', () => {
    const { c } = render();
    const balance = c.columns.find(x => x.colId === 'balance')!;
    const row = { balance: -1250.5, currencyCode: 'NGN' } as Account;
    const fmt = balance.valueFormatter as (p: unknown) => string;
    expect(fmt({ value: row.balance, data: row, context: { locale: 'en-NG' } })).toBe('NGN -1,250.50');
    const rule = (balance.cellClassRules as Record<string, (p: unknown) => boolean>)['accounts-negative'];
    expect(rule({ value: -1 })).toBe(true);
    expect(rule({ value: 0 })).toBe(false);
  });

  it('a type tab gives the grid a new source with that type (so it restarts at page 1)', () => {
    const { fixture, c, el } = render();
    const before = c.source;
    const tab = Array.from(el.querySelectorAll('button.tab'))
      .find(b => b.textContent?.trim() === 'Checking') as HTMLButtonElement;
    tab.click();
    fixture.detectChanges();
    expect(c.typeFilter).toBe('CHECKING');
    expect(c.source).not.toBe(before);
    c.source({ page: 3, size: 20 }).subscribe();
    expect(svc.list).toHaveBeenLastCalledWith(3, 20, undefined, 'CHECKING');
    expect(tab.getAttribute('aria-pressed')).toBe('true');
    expect(el.querySelectorAll('button.tab[aria-pressed="true"]')).toHaveLength(1);
  });

  it('opening a row goes to the account, relative to the list', () => {
    const { c } = render();
    const nav = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    c.open({ id: 'a9' } as Account);
    expect(nav).toHaveBeenCalledWith(['a9'], { relativeTo: TestBed.inject(ActivatedRoute) });
  });

  it('maps status and type to badges, labels and icons', () => {
    const { c } = render();
    expect(c.statusVariant('ACTIVE')).toBe('success');
    expect(c.statusVariant('DORMANT')).toBe('warning');
    expect(c.statusVariant('FROZEN')).toBe('error');
    expect(c.statusVariant('CLOSED')).toBe('neutral');
    expect(c.statusLabel('ACTIVE')).toBe('Active');
    expect(c.typeIcon('SAVINGS')).toBe('savings');
    expect(c.typeIcon('CHECKING')).toBe('account_balance_wallet');
    expect(c.typeIcon('FIXED_DEPOSIT')).toBe('lock_clock');
    expect(c.typeLabel('FIXED_DEPOSIT')).toBe('Fixed Deposit');
    expect(c.typeLabel('SAVINGS')).toBe('Savings');
  });
});
