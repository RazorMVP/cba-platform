import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { DashboardComponent } from './dashboard';
import { DashboardService } from './dashboard.service';

type DashboardSvcMock = Record<
  'getKpis' | 'getLoanPortfolio' | 'getRecentTransactions' |
  'getKycPendingCustomers' | 'getDepositAnalytics' | 'getRepaymentAnalytics',
  ReturnType<typeof vi.fn>
>;

describe('DashboardComponent', () => {
  let svc: DashboardSvcMock;

  beforeEach(() => {
    svc = {
      getKpis: vi.fn().mockReturnValue(of({
        totalCustomers: 5, activeLoans: 2, totalDeposits: 9,
        depositBalances: [{ currencyCode: 'NGN', amount: 1000, accounts: 8 }, { currencyCode: 'USD', amount: 20, accounts: 1 }],
        todayTransactions: 3, loansInArrears: 1, kycPending: 4,
      })),
      getLoanPortfolio: vi.fn().mockReturnValue(of([
        { label: 'Current', pct: 80, tone: 'success', count: 40 },
      ])),
      getRecentTransactions: vi.fn().mockReturnValue(of([
        { id: 't1', accountNumber: '001', customerName: 'Jane', transactionType: 'TRANSFER_COMPLETED', amount: 50, runningBalance: 100, currencyCode: 'NGN', createdAt: '2026-06-01' },
      ])),
      getKycPendingCustomers: vi.fn().mockReturnValue(of([
        { id: 'c1', fullName: 'John Doe', initials: 'JD', kycStatus: 'PENDING_KYC', createdAt: '2026-06-01' },
      ])),
      getDepositAnalytics: vi.fn().mockReturnValue(of({
        savingsCount: 1, checkingCount: 1, fixedDepositCount: 0, newThisMonth: 1,
        balances: [{ currencyCode: 'NGN', savings: 10, checking: 20, fixedDeposit: 0, average: 15, accounts: 2 }],
      })),
      getRepaymentAnalytics: vi.fn().mockReturnValue(of({
        installmentsDueThisMonth: 5, installmentsPaidThisMonth: 4, overdueInstallmentCount: 1,
        amounts: [
          { currencyCode: 'NGN', amountDue: 500, amountCollected: 400, collectionRate: 80, overdueBalance: 100 },
          { currencyCode: 'USD', amountDue: 50, amountCollected: 10, collectionRate: 20, overdueBalance: 40 },
        ],
      })),
    };

    TestBed.configureTestingModule({
      imports: [DashboardComponent],
      providers: [provideRouter([]), { provide: DashboardService, useValue: svc }],
    });
  });

  it('loads all six data sources on init and renders without error', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges(); // triggers ngOnInit + full template render

    const c = fixture.componentInstance;
    expect(svc.getKpis).toHaveBeenCalled();
    expect(svc.getLoanPortfolio).toHaveBeenCalled();
    expect(svc.getRecentTransactions).toHaveBeenCalled();
    expect(svc.getKycPendingCustomers).toHaveBeenCalled();
    expect(svc.getDepositAnalytics).toHaveBeenCalled();
    expect(svc.getRepaymentAnalytics).toHaveBeenCalled();

    expect(c.loading).toBe(false);
    expect(c.kpis.totalCustomers).toBe(5);
    expect(c.recentTransactions).toHaveLength(1);
    expect(c.kycPending).toHaveLength(1);
  });

  it('clears the loading flag even when KPI loading errors', () => {
    svc.getKpis.mockReturnValue(throwError(() => new Error('boom')));
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    expect(fixture.componentInstance.loading).toBe(false);
  });

  describe('presentation helpers', () => {
    let c: DashboardComponent;
    beforeEach(() => {
      c = TestBed.createComponent(DashboardComponent).componentInstance;
    });

    it('quarter is 1–4 from the month (the date pipe has no quarter format)', () => {
      expect(c.quarter).toBe(Math.floor(c.today.getMonth() / 3) + 1);
      expect(c.quarter).toBeGreaterThanOrEqual(1);
      expect(c.quarter).toBeLessThanOrEqual(4);
    });

    it('txnAmountClass distinguishes credit vs debit', () => {
      expect(c.txnAmountClass(100)).toBe('amount--credit');
      expect(c.txnAmountClass(-1)).toBe('amount--debit');
    });

    it('txnBadgeVariant maps status keywords', () => {
      expect(c.txnBadgeVariant('TRANSFER_COMPLETED')).toBe('success');
      expect(c.txnBadgeVariant('PENDING_AUTH')).toBe('warning');
      expect(c.txnBadgeVariant('FAILED')).toBe('error');
      expect(c.txnBadgeVariant('SOMETHING')).toBe('info');
    });

    it('collectionTone uses rate thresholds', () => {
      expect(c.collectionTone(95)).toBe('success');
      expect(c.collectionTone(75)).toBe('warning');
      expect(c.collectionTone(50)).toBe('error');
    });

    it('the deposit KPI shows the first currency line, never a mixed total or a dollar sign', () => {
      c.kpis = { depositBalances: [{ currencyCode: 'NGN', amount: 4825600000, accounts: 9 }] };
      expect(c.depositBalanceTitle).toBe('Deposits · NGN');
      expect(c.depositBalanceFormatted).toBe('4,825,600,000');
      expect(c.otherDepositBalances).toBe('');
      c.kpis = { depositBalances: [] };
      expect(c.depositBalanceFormatted).toBe('—');
      expect(c.depositBalanceTitle).toBe('Deposit Balance');
      c.kpis = {};
      expect(c.depositBalanceFormatted).toBe('—');
    });

    it('lists the other currencies under the KPI, in the order the backend sent', () => {
      c.kpis = { depositBalances: [
        { currencyCode: 'NGN', amount: 1000, accounts: 2 },
        { currencyCode: 'KES', amount: 3100000, accounts: 1 },
        { currencyCode: 'USD', amount: 2000000, accounts: 1 },
      ] };
      expect(c.depositBalanceFormatted).toBe('1,000');
      expect(c.otherDepositBalances).toBe('Also KES 3,100,000 · USD 2,000,000');
    });

    it('the collection-rate headline is the first currency line, or nothing', () => {
      expect(c.headlineRepayment).toBeNull();
      c.repaymentAnalytics = { installmentsDueThisMonth: 0, installmentsPaidThisMonth: 0, overdueInstallmentCount: 0,
        amounts: [{ currencyCode: 'NGN', amountDue: 10, amountCollected: 9, collectionRate: 90, overdueBalance: 0 }] };
      expect(c.headlineRepayment?.currencyCode).toBe('NGN');
    });
  });

  it('renders one row per currency and no dollar sign anywhere', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    const [deposits, repayments] = Array.from(el.querySelectorAll('.currency-table'));
    const text = (nodes: NodeListOf<Element>) => Array.from(nodes).map(n => n.textContent?.trim());
    // Deposits: one column per currency; repayments: one row per currency.
    expect(text(deposits.querySelectorAll('thead th'))).toEqual(['Balance', 'NGN']);
    expect(text(deposits.querySelectorAll('tbody th'))).toEqual(['Savings', 'Checking', 'Fixed deposit', 'Avg balance']);
    expect(text(repayments.querySelectorAll('tbody th'))).toEqual(['NGN', 'USD']);
    expect(el.textContent).not.toContain('$');
    expect(el.textContent).toContain('Deposits · NGN');
    expect(el.textContent).toContain('Also USD 20');
    expect(el.querySelector('.collection-rate-label')?.textContent).toContain('NGN');
  });
});
