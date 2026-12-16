import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule, CurrencyPipe, DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { KpiCardComponent } from '../../../shared/components/kpi-card/kpi-card';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { AvatarComponent } from '../../../shared/ui/avatar';
import { DashboardService, DashboardKpi, LoanPortfolioItem, PortfolioTone, RecentTransaction, KycPendingCustomer, DepositAnalytics, RepaymentAnalytics } from './dashboard.service';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-dashboard',
  standalone: true,
  imports: [CommonModule, RouterLink, KpiCardComponent, StatusBadgeComponent, AvatarComponent, CurrencyPipe, DatePipe],
  templateUrl: './dashboard.html',
  styleUrl: './dashboard.scss',
})
export class DashboardComponent implements OnInit {
  private readonly svc = inject(DashboardService);

  kpis: Partial<DashboardKpi> = {};
  recentTransactions: RecentTransaction[] = [];
  kycPending: KycPendingCustomer[] = [];
  depositAnalytics: DepositAnalytics | null = null;
  repaymentAnalytics: RepaymentAnalytics | null = null;
  loading = true;

  readonly today = new Date();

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

  get depositBalanceFormatted(): string {
    const bal = (this.kpis as DashboardKpi).depositBalance;
    if (!bal) return '—';
    return this.fmt(Number(bal));
  }

  fmt(v: number): string {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', maximumFractionDigits: 0 }).format(v);
  }

  collectionTone(rate: number): PortfolioTone {
    if (rate >= 90) return 'success';
    if (rate >= 70) return 'warning';
    return 'error';
  }
}
