import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule, DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { KpiCardComponent } from '../../../shared/components/kpi-card/kpi-card';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { AvatarComponent } from '../../../shared/ui/avatar';
import { MoneyPipe } from '../../../shared/ui/money';
import { DashboardService, DashboardKpi, LoanPortfolioItem, PortfolioTone, RecentTransaction, KycPendingCustomer, DepositAnalytics, RepaymentAnalytics, RepaymentAmounts } from './dashboard.service';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-dashboard',
  standalone: true,
  imports: [CommonModule, RouterLink, KpiCardComponent, StatusBadgeComponent, AvatarComponent, MoneyPipe, DatePipe],
  templateUrl: './dashboard.html',
  styleUrl: './dashboard.scss',
})
export class DashboardComponent implements OnInit {
  private readonly svc = inject(DashboardService);
  private readonly money = new MoneyPipe();

  kpis: Partial<DashboardKpi> = {};
  recentTransactions: RecentTransaction[] = [];
  kycPending: KycPendingCustomer[] = [];
  depositAnalytics: DepositAnalytics | null = null;
  repaymentAnalytics: RepaymentAnalytics | null = null;
  loading = true;

  readonly today = new Date();
  /** 1–4. Angular's date pipe has no quarter format: `date:'Q'` printed a literal "Q" ("QQ 2026"). */
  readonly quarter = Math.floor(this.today.getMonth() / 3) + 1;

  loanPortfolio: LoanPortfolioItem[] = [
    { label: 'Current (0–30 days)',   pct: 0, tone: 'success' },
    { label: '30–60 days past due',   pct: 0, tone: 'warning' },
    { label: '60–90 days past due',   pct: 0, tone: 'orange' },
    { label: '90+ days / Write-off',  pct: 0, tone: 'error' },
  ];

  ngOnInit(): void {
    this.svc.getKpis().subscribe({
      next: kpis => { this.kpis = kpis; this.loading = false; },
      error: () => { this.loading = false; },
    });
    this.svc.getLoanPortfolio().subscribe(p => this.loanPortfolio = p);
    this.svc.getRecentTransactions().subscribe(txns => this.recentTransactions = txns);
    this.svc.getKycPendingCustomers().subscribe(list => this.kycPending = list);
    this.svc.getDepositAnalytics().subscribe(d => this.depositAnalytics = d);
    this.svc.getRepaymentAnalytics().subscribe(r => this.repaymentAnalytics = r);
  }

  txnAmountClass(amount: number): string {
    return amount >= 0 ? 'amount--credit' : 'amount--debit';
  }

  txnBadgeVariant(type: string): 'success' | 'warning' | 'error' | 'info' {
    const upper = type?.toUpperCase() ?? '';
    if (upper.includes('COMPLETED')) return 'success';
    if (upper.includes('PENDING'))   return 'warning';
    if (upper.includes('FAILED'))    return 'error';
    return 'info';
  }

  /**
   * The KPI's value: the first currency line's amount (its code is in the title) — the bank's own currency, which the backend lists
   * first (C.2). Amounts in different currencies are never added together.
   */
  get depositBalanceFormatted(): string {
    const first = this.kpis.depositBalances?.[0];
    return first ? (this.money.transform(first.amount, null, '1.0-0') ?? '—') : '—';
  }

  /** "Deposits · NGN" — the code in the title keeps the large figure on one line. */
  get depositBalanceTitle(): string {
    const code = this.kpis.depositBalances?.[0]?.currencyCode;
    return code ? `Deposits · ${code}` : 'Deposit Balance';
  }

  /** The other currencies under the KPI: "Also USD 2,000,000 · KES 3,100,000"; empty when none. */
  get otherDepositBalances(): string {
    const others = (this.kpis.depositBalances ?? []).slice(1);
    if (!others.length) return '';
    return 'Also ' + others.map(b => this.money.transform(b.amount, b.currencyCode, '1.0-0')).join(' · ');
  }

  /** The collection-rate bar shows the bank's currency — the first line. */
  get headlineRepayment(): RepaymentAmounts | null {
    return this.repaymentAnalytics?.amounts[0] ?? null;
  }

  collectionTone(rate: number): PortfolioTone {
    if (rate >= 90) return 'success';
    if (rate >= 70) return 'warning';
    return 'error';
  }
}
