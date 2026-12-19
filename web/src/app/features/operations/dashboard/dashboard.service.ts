import { Injectable, inject } from '@angular/core';
import { Observable, forkJoin, map, catchError, of } from 'rxjs';
import { ApiService } from '../../../core/api/api.service';

/**
 * Money on the dashboard is per currency (C.2): amounts in different currencies are never added.
 * The backend lists the bank's own currency first, then alphabetically.
 */
export interface CurrencyBalance {
  currencyCode: string;
  amount: number;
  accounts: number;
}

export interface DashboardKpi {
  totalCustomers: number;
  activeLoans: number;
  totalDeposits: number;
  depositBalances: CurrencyBalance[];
  todayTransactions: number;
  loansInArrears: number;
  kycPending: number;
}

/** Colour of a portfolio band or the collection rate; the screen maps it to tokens (restyle 3a). */
export type PortfolioTone = 'success' | 'warning' | 'orange' | 'error';

export interface LoanPortfolioItem {
  label: string;
  pct: number;
  tone: PortfolioTone;
  count?: number;
}

export interface RecentTransaction {
  id: string;
  accountNumber: string;
  customerName: string;
  transactionType: string;
  amount: number;
  runningBalance: number;
  currencyCode: string;
  createdAt: string;
}

export interface DepositBalances {
  currencyCode: string;
  savings: number;
  checking: number;
  fixedDeposit: number;
  average: number;
  accounts: number;
}

export interface DepositAnalytics {
  savingsCount: number;
  checkingCount: number;
  fixedDepositCount: number;
  newThisMonth: number;
  balances: DepositBalances[];
}

export interface RepaymentAmounts {
  currencyCode: string;
  amountDue: number;
  amountCollected: number;
  /** Collected ÷ due in this currency, in percent. */
  collectionRate: number;
  overdueBalance: number;
}

export interface RepaymentAnalytics {
  installmentsDueThisMonth: number;
  installmentsPaidThisMonth: number;
  overdueInstallmentCount: number;
  amounts: RepaymentAmounts[];
}

export interface KycPendingCustomer {
  id: string;
  fullName: string;
  initials: string;
  kycStatus: string;
  createdAt: string;
}

@Injectable({ providedIn: 'root' })
export class DashboardService {
  private readonly api = inject(ApiService);

  getKpis(): Observable<DashboardKpi> {
    return this.api.get<DashboardKpi>('/dashboard').pipe(
      catchError(() =>
        // Fallback to individual queries if endpoint not available
        forkJoin({
          customers: this.api.getPage<{ kycStatus: string }>('/customers', 0, 1),
          loans:     this.api.getPage<{ status: string }>('/loans', 0, 1),
          accounts:  this.api.getPage<{ balance: number }>('/accounts', 0, 1),
        }).pipe(
          map(({ customers, loans, accounts }) => ({
            totalCustomers:    customers.totalElements,
            activeLoans:       loans.totalElements,
            totalDeposits:     accounts.totalElements,
            depositBalances:   [],
            todayTransactions: 0,
            loansInArrears:    0,
            kycPending:        0,
          }))
        )
      )
    );
  }

  getLoanPortfolio(): Observable<LoanPortfolioItem[]> {
    return this.api.get<{
      pctCurrent: number; pct30to60: number; pct60to90: number; pct90plus: number;
      countActive: number; countInArrears: number; countWrittenOff: number;
    }>('/dashboard/analytics/loans').pipe(
      map(d => [
        { label: 'Current (0–30 days)',  pct: d.pctCurrent, tone: 'success', count: d.countActive },
        { label: '30–60 days past due',  pct: d.pct30to60,  tone: 'warning' },
        { label: '60–90 days past due',  pct: d.pct60to90,  tone: 'orange', count: d.countInArrears },
        { label: '90+ days / Write-off', pct: d.pct90plus,  tone: 'error', count: d.countWrittenOff },
      ] satisfies LoanPortfolioItem[]),
      catchError(() => of<LoanPortfolioItem[]>([
        { label: 'Current (0–30 days)',  pct: 0, tone: 'success' },
        { label: '30–60 days past due',  pct: 0, tone: 'warning' },
        { label: '60–90 days past due',  pct: 0, tone: 'orange' },
        { label: '90+ days / Write-off', pct: 0, tone: 'error' },
      ]))
    );
  }

  getDepositAnalytics(): Observable<DepositAnalytics> {
    return this.api.get<DepositAnalytics>('/dashboard/analytics/deposits').pipe(
      catchError(() => of<DepositAnalytics>({
        savingsCount: 0, checkingCount: 0, fixedDepositCount: 0, newThisMonth: 0, balances: [],
      }))
    );
  }

  getRepaymentAnalytics(): Observable<RepaymentAnalytics> {
    return this.api.get<RepaymentAnalytics>('/dashboard/analytics/repayments').pipe(
      catchError(() => of<RepaymentAnalytics>({
        installmentsDueThisMonth: 0, installmentsPaidThisMonth: 0, overdueInstallmentCount: 0, amounts: [],
      }))
    );
  }

  getRecentTransactions(): Observable<RecentTransaction[]> {
    return this.api.getPage<RecentTransaction>('/transactions', 0, 10)
      .pipe(map(p => p.content), catchError(() => of([])));
  }

  getKycPendingCustomers(): Observable<KycPendingCustomer[]> {
    return this.api.getPage<{ id: string; firstName?: string; lastName?: string; kycStatus: string; createdAt: string }>(
      '/customers', 0, 5, { kycStatus: 'PENDING_KYC' }
    ).pipe(
        map(p => p.content.map(c => ({
          id: c.id,
          fullName: `${c.firstName ?? ''} ${c.lastName ?? ''}`.trim(),
          initials: this.initials(`${c.firstName ?? ''} ${c.lastName ?? ''}`),
          kycStatus: c.kycStatus,
          createdAt: c.createdAt,
        })))
      );
  }

  private initials(name: string): string {
    return name.split(' ').filter(Boolean).slice(0, 2).map(w => w[0].toUpperCase()).join('');
  }
}
