import { Component, inject, OnInit, OnDestroy, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { Subject } from 'rxjs';
import { takeUntil } from 'rxjs/operators';
import { BankCurrencyService } from '../../core/currency/bank-currency.service';
import { BadgeVariant, StatusBadgeComponent } from '../../shared/components/status-badge/status-badge';
import { provideFormFieldDefaults } from '../../shared/ui/form-field';
import { MoneyPipe } from '../../shared/ui/money';
import { DialogComponent } from '../../shared/ui/overlay';
import {
  TreasuryService,
  LiquidityPosition,
  CashFlowEntry,
  ReserveRequirement,
  ReserveRequest,
  LiquiditySnapshot,
} from './treasury.service';

type ActiveTab = 'position' | 'cashflow' | 'reserves' | 'history';
type ActiveModal = 'createReserve' | 'editReserve' | 'deleteReserve' | 'snapshot' | null;

/** The backend's reason (envelope `errors[0].message`), or the fallback. */
function apiMessage(err: unknown, fallback: string): string {
  return (err as HttpErrorResponse)?.error?.errors?.[0]?.message ?? fallback;
}

/**
 * Liquidity management (restyle 3c-2b). The position and the snapshots keep their tables (grouped figures and
 * subtotals — rule 4); tabs and currencies are `aria-pressed` picks; the dialogs are `app-dialog`. Amounts in their
 * currency's own decimals. Saves, deletes and snapshots that the backend refuses now say why (they failed silently).
 * The reserve and snapshot bodies are byte for byte what they were (treasury.spec.ts).
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-treasury-liquidity',
  standalone: true,
  imports: [
    CommonModule, FormsModule, MatFormFieldModule, MatInputModule, MatSelectModule,
    StatusBadgeComponent, DialogComponent, MoneyPipe,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './liquidity.html',
  styleUrl: './liquidity.scss',
})
export class TreasuryLiquidityComponent implements OnInit, OnDestroy {
  private readonly destroy$ = new Subject<void>();

  activeTab: ActiveTab = 'position';
  activeModal: ActiveModal = null;

  readonly tabs: { id: ActiveTab; label: string }[] = [
    { id: 'position', label: 'Position' },
    { id: 'cashflow', label: 'Cash Flow Forecast' },
    { id: 'reserves', label: 'Reserve Requirements' },
    { id: 'history', label: 'Snapshot History' },
  ];
  readonly forecastWindows = [14, 30, 60, 90];

  // Position tab
  positions: LiquidityPosition[] = [];
  selectedCurrency = '';
  loadingPositions = false;
  positionsError = '';

  // Cash flow tab
  cashFlow: CashFlowEntry[] = [];
  forecastDays = 30;
  loadingCashFlow = false;
  /** The currency the forecast on screen is for (it is reloaded when the currency changes). */
  private cashFlowCurrency = '';

  // Reserves tab
  reserves: ReserveRequirement[] = [];
  loadingReserves = false;
  reserveForm: ReserveRequest = this.blankReserveForm();
  editingReserve: ReserveRequirement | null = null;
  deletingReserve: ReserveRequirement | null = null;
  savingReserve = false;
  modalError = '';

  // History tab
  snapshots: LiquiditySnapshot[] = [];
  snapshotCurrency = '';
  loadingSnapshots = false;
  takingSnapshot = false;

  private readonly svc = inject(TreasuryService);
  private readonly bankCurrency = inject(BankCurrencyService);

  ngOnInit(): void {
    // The bank's currency is shown first (C.1); positions load once it is known (or unknown).
    this.bankCurrency.code().pipe(takeUntil(this.destroy$)).subscribe(c => {
      if (c) {
        this.selectedCurrency = this.selectedCurrency || c;
        this.snapshotCurrency = this.snapshotCurrency || c;
      }
      this.loadPositions();
    });
    this.loadReserves();
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
  }

  // ── Tab / currency ───────────────────────────────────────────────────────────

  selectTab(tab: ActiveTab): void {
    this.activeTab = tab;
    if (tab === 'cashflow' && this.cashFlowCurrency !== this.selectedCurrency) this.loadCashFlow();
    if (tab === 'history' && this.snapshots.length === 0) this.loadSnapshots();
  }

  /** A currency pick: the position follows at once, and an open forecast is reloaded for it. */
  selectCurrency(c: string): void {
    this.selectedCurrency = c;
    if (this.activeTab === 'cashflow') this.loadCashFlow();
  }

  // ── Position ─────────────────────────────────────────────────────────────────

  loadPositions(): void {
    this.loadingPositions = true;
    this.positionsError = '';
    this.svc.getLiquidityPositions().pipe(takeUntil(this.destroy$)).subscribe({
      next: (data) => {
        this.positions = data;
        this.loadingPositions = false;
        // Bank currency unreadable: start on the first currency the bank holds, never a guess.
        this.selectedCurrency = this.selectedCurrency || (data[0]?.currency ?? '');
        this.snapshotCurrency = this.snapshotCurrency || (data[0]?.currency ?? '');
      },
      error: (e) => { this.positionsError = apiMessage(e, 'The liquidity position could not be loaded.'); this.loadingPositions = false; },
    });
  }

  get selectedPosition(): LiquidityPosition | undefined {
    return this.positions.find(p => p.currency === this.selectedCurrency);
  }

  get currenciesAvailable(): string[] {
    return this.positions.map(p => p.currency);
  }

  alertLabel(level: string): string {
    if (level === 'BREACH') return 'Below Reserve';
    if (level === 'WARN')   return 'Near Threshold';
    return 'Adequate';
  }

  alertVariant(level: string): BadgeVariant {
    if (level === 'BREACH') return 'error';
    if (level === 'WARN')   return 'warning';
    return 'success';
  }

  // ── Cash Flow ─────────────────────────────────────────────────────────────────

  loadCashFlow(): void {
    if (!this.selectedCurrency) return;
    this.loadingCashFlow = true;
    this.cashFlowCurrency = this.selectedCurrency;
    this.svc.getCashFlowForecast(this.selectedCurrency, this.forecastDays)
      .pipe(takeUntil(this.destroy$)).subscribe({
        next: (data) => { this.cashFlow = data; this.loadingCashFlow = false; },
        error: () => { this.cashFlow = []; this.loadingCashFlow = false; },
      });
  }

  cashFlowInflows(): number {
    return this.cashFlow.filter(e => e.direction === 'INFLOW').reduce((s, e) => s + e.amount, 0);
  }

  cashFlowOutflows(): number {
    return this.cashFlow.filter(e => e.direction === 'OUTFLOW').reduce((s, e) => s + e.amount, 0);
  }

  typeLabel(type: string): string {
    const map: Record<string, string> = {
      PLACEMENT_MATURITY:  'Placement Maturity',
      INTERBANK_REPAYMENT: 'Interbank Repayment',
      LOAN_REPAYMENT:      'Loan Repayment',
    };
    return map[type] ?? type;
  }

  // ── Reserves ─────────────────────────────────────────────────────────────────

  loadReserves(): void {
    this.loadingReserves = true;
    this.svc.listReserveRequirements().pipe(takeUntil(this.destroy$)).subscribe({
      next: (data) => { this.reserves = data; this.loadingReserves = false; },
      error: () => { this.loadingReserves = false; },
    });
  }

  openCreateReserve(): void {
    this.reserveForm = this.blankReserveForm();
    this.bankCurrency.fillIfEmpty(this.reserveForm, 'currencyCode');
    this.editingReserve = null;
    this.modalError = '';
    this.activeModal = 'createReserve';
  }

  openEditReserve(r: ReserveRequirement): void {
    this.editingReserve = r;
    this.reserveForm = {
      currencyCode:           r.currencyCode,
      minimumBalance:         r.minimumBalance,
      minimumRatioPercent:    r.minimumRatioPercent,
      alertThresholdPercent:  r.alertThresholdPercent,
      regulatoryReference:    r.regulatoryReference,
    };
    this.modalError = '';
    this.activeModal = 'editReserve';
  }

  openDeleteReserve(r: ReserveRequirement): void {
    this.deletingReserve = r;
    this.modalError = '';
    this.activeModal = 'deleteReserve';
  }

  saveReserve(): void {
    this.savingReserve = true;
    this.modalError = '';
    const obs = this.editingReserve
      ? this.svc.updateReserveRequirement(this.editingReserve.id, this.reserveForm)
      : this.svc.createReserveRequirement(this.reserveForm);
    obs.pipe(takeUntil(this.destroy$)).subscribe({
      next: () => { this.activeModal = null; this.savingReserve = false; this.loadReserves(); this.loadPositions(); },
      error: (e) => { this.modalError = apiMessage(e, 'The reserve requirement could not be saved.'); this.savingReserve = false; },
    });
  }

  confirmDeleteReserve(): void {
    if (!this.deletingReserve) return;
    this.savingReserve = true;
    this.modalError = '';
    this.svc.deleteReserveRequirement(this.deletingReserve.id)
      .pipe(takeUntil(this.destroy$)).subscribe({
        next: () => { this.activeModal = null; this.savingReserve = false; this.loadReserves(); this.loadPositions(); },
        error: (e) => { this.modalError = apiMessage(e, 'The reserve requirement could not be deactivated.'); this.savingReserve = false; },
      });
  }

  // ── Snapshots ─────────────────────────────────────────────────────────────────

  loadSnapshots(): void {
    if (!this.snapshotCurrency) return;
    this.loadingSnapshots = true;
    this.svc.getLiquiditySnapshots(this.snapshotCurrency)
      .pipe(takeUntil(this.destroy$)).subscribe({
        next: (data) => { this.snapshots = data; this.loadingSnapshots = false; },
        error: () => { this.loadingSnapshots = false; },
      });
  }

  openSnapshot(): void {
    this.modalError = '';
    this.activeModal = 'snapshot';
  }

  triggerSnapshot(): void {
    this.takingSnapshot = true;
    this.modalError = '';
    this.svc.takeSnapshot().pipe(takeUntil(this.destroy$)).subscribe({
      next: () => {
        this.takingSnapshot = false;
        this.activeModal = null;
        if (this.activeTab === 'history') this.loadSnapshots();
      },
      error: (e) => { this.modalError = apiMessage(e, 'The snapshot could not be taken.'); this.takingSnapshot = false; },
    });
  }

  // ── Shared ───────────────────────────────────────────────────────────────────

  closeModal(): void {
    if (this.savingReserve || this.takingSnapshot) return;
    this.activeModal = null;
  }

  pct(part: number, total: number): string {
    if (!total || total === 0) return '—';
    return (Math.abs(part / total) * 100).toFixed(1) + '%';
  }

  private blankReserveForm(): ReserveRequest {
    return { currencyCode: '', minimumBalance: 0 };
  }
}
