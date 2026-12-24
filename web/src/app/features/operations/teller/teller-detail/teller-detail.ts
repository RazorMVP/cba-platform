import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink, ActivatedRoute } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { StatusBadgeComponent } from '../../../../shared/components/status-badge/status-badge';
import {
  TellerService, Teller, Cashier, TellerSession, CashTransaction,
  OpenSessionRequest, CloseSessionRequest, CashTransactionRequest, StaffOption, tillError,
} from '../teller.service';
import { toIsoDate } from '../../../../shared/ui/form-field/dmy-date';
import { BankCurrencyService } from '../../../../core/currency/bank-currency.service';
import { MoneyPipe, currencyFormat } from '../../../../shared/ui/money';

type ActiveTab = 'overview' | 'cashiers' | 'sessions';
type ModalType = 'open-session' | 'settle' | 'cash-txn' | 'activate' | 'close-teller' | 'assign-cashier' | null;

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-teller-detail',
  standalone: true,
  imports: [CommonModule, RouterLink, FormsModule, StatusBadgeComponent, MoneyPipe],
  templateUrl: './teller-detail.html',
  styleUrl: './teller-detail.scss',
})
export class TellerDetailComponent implements OnInit {
  /** `number` format for an amount in its currency's own decimals (JPY 0, KWD 3) — 3b-D4. */
  readonly digits = currencyFormat;

  private readonly route = inject(ActivatedRoute);
  private readonly svc   = inject(TellerService);
  private readonly bankCurrency = inject(BankCurrencyService);

  teller:   Teller | null = null;
  loading   = true;
  error     = '';
  activeTab: ActiveTab = 'overview';

  // ── Cashiers ──────────────────────────────────────────────────────────────
  cashiers: Cashier[] = [];
  cashiersLoaded = false;

  // ── Sessions ──────────────────────────────────────────────────────────────
  sessions: TellerSession[] = [];
  sessionsLoaded = false;
  selectedSession: TellerSession | null = null;
  sessionTxns: CashTransaction[] = [];
  sessionTxnsLoading = false;

  // ── Modal ──────────────────────────────────────────────────────────────────
  activeModal: ModalType = null;
  modalWorking = false;
  modalError   = '';

  // Open Session form
  openSessionCashierId = '';
  openSessionBalance   = 0;
  openSessionCurrency  = '';

  // Settle form
  settleActualCash = 0;
  settleNote       = '';

  // Cash transaction form
  cashTxnType: 'CASH_IN' | 'CASH_OUT' = 'CASH_IN';
  cashTxnAmount      = 0;
  cashTxnAccountId   = '';
  cashTxnDescription = '';

  // Assign cashier form
  assignStaffId    = '';
  /** Active staff to choose the cashier from (T.2: a cashier is a staff record). */
  staffOptions: StaffOption[] = [];
  assignStartDate  = '';
  assignFullDay    = true;
  assignDescription = '';

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id')!;
    this.svc.get(id).subscribe({
      next: t => {
        this.teller  = t;
        this.loading = false;
        this.loadCashiers();
      },
      error: () => { this.error = 'Teller not found.'; this.loading = false; },
    });
  }

  setTab(tab: ActiveTab): void {
    this.activeTab = tab;
    if (tab === 'cashiers' && !this.cashiersLoaded) this.loadCashiers();
    if (tab === 'sessions' && !this.sessionsLoaded) this.loadSessions();
  }

  // ── Cashiers ───────────────────────────────────────────────────────────────

  loadCashiers(): void {
    if (!this.teller) return;
    this.svc.getCashiers(this.teller.id).subscribe({
      next: c => { this.cashiers = c; this.cashiersLoaded = true; },
    });
  }

  openAssignCashierModal(): void {
    this.activeModal      = 'assign-cashier';
    this.assignStaffId    = '';
    this.assignStartDate  = toIsoDate(new Date());
    this.assignFullDay    = true;
    this.assignDescription = '';
    this.modalWorking = false;
    this.modalError   = '';
    this.svc.listStaff().subscribe({ next: s => this.staffOptions = s.filter(x => x.active) });
  }

  submitAssignCashier(): void {
    if (!this.teller || !this.assignStaffId || !this.assignStartDate) return;
    this.modalWorking = true;
    this.svc.assignCashier(this.teller.id, {
      staffId:     this.assignStaffId,
      startDate:   this.assignStartDate,
      fullDay:     this.assignFullDay,
      description: this.assignDescription || undefined,
    }).subscribe({
      next: c => {
        this.cashiers = [...this.cashiers, c];
        this.modalWorking = false;
        this.activeModal  = null;
      },
      error: err => { this.modalError = tillError(err, 'Failed to assign cashier.'); this.modalWorking = false; },
    });
  }

  // ── Sessions ───────────────────────────────────────────────────────────────

  loadSessions(): void {
    if (!this.teller) return;
    this.svc.getSessions(this.teller.id).subscribe({
      next: s => {
        this.sessions       = s.sort((a, b) => b.sessionDate.localeCompare(a.sessionDate));
        this.sessionsLoaded = true;
      },
    });
  }

  selectSession(s: TellerSession): void {
    if (this.selectedSession?.id === s.id) {
      this.selectedSession = null;
      this.sessionTxns     = [];
      return;
    }
    this.selectedSession    = s;
    this.sessionTxns        = [];
    this.sessionTxnsLoading = true;
    this.svc.getSessionTransactions(this.teller!.id, s.id).subscribe({
      next: t => { this.sessionTxns = t; this.sessionTxnsLoading = false; },
      error: () => { this.sessionTxnsLoading = false; },
    });
  }

  get openSession(): TellerSession | null {
    return this.sessions.find(s => s.status === 'OPEN') ?? null;
  }

  // ── Open Session modal ─────────────────────────────────────────────────────

  openOpenSessionModal(): void {
    this.activeModal          = 'open-session';
    this.openSessionCashierId = this.cashiers.find(c => c.active)?.id ?? (this.cashiers[0]?.id ?? '');
    this.openSessionBalance   = 0;
    this.openSessionCurrency  = '';
    this.bankCurrency.fillIfEmpty(this, 'openSessionCurrency');
    this.modalWorking = false;
    this.modalError   = '';
  }

  submitOpenSession(): void {
    if (!this.teller || !this.openSessionCashierId || this.openSessionBalance < 0) return;
    this.modalWorking = true;
    const req: OpenSessionRequest = {
      openingBalance: this.openSessionBalance,
      // empty → left out: the backend opens the session in the bank's currency (C.1)
      currencyCode:   this.openSessionCurrency.trim().toUpperCase() || undefined,
    };
    this.svc.openSession(this.teller.id, this.openSessionCashierId, req).subscribe({
      next: s => {
        this.sessions       = [s, ...this.sessions];
        this.sessionsLoaded = true;
        this.modalWorking   = false;
        this.activeModal    = null;
        this.selectSession(s);
        if (this.activeTab !== 'sessions') this.activeTab = 'sessions';
      },
      error: err => { this.modalError = tillError(err, 'Could not open session. A session may already be open today for this cashier.'); this.modalWorking = false; },
    });
  }

  // ── Cash Transaction modal ─────────────────────────────────────────────────

  openCashTxnModal(type: 'CASH_IN' | 'CASH_OUT'): void {
    this.activeModal        = 'cash-txn';
    this.cashTxnType        = type;
    this.cashTxnAmount      = 0;
    this.cashTxnAccountId   = '';
    this.cashTxnDescription = '';
    this.modalWorking = false;
    this.modalError   = '';
  }

  submitCashTxn(): void {
    // Every till movement is posted against a customer account (Cash at Teller ↔ savings
    // control), so the backend rejects a cash transaction without one.
    const accountId = this.cashTxnAccountId.trim();
    if (!this.teller || !this.selectedSession || this.cashTxnAmount <= 0 || !accountId) return;
    this.modalWorking = true;
    const req: CashTransactionRequest = {
      transactionType: this.cashTxnType,
      amount:          this.cashTxnAmount,
      currencyCode:    this.selectedSession.currencyCode,
      accountId,
      description:     this.cashTxnDescription || undefined,
    };
    this.svc.recordTransaction(this.teller.id, this.selectedSession.id, req).subscribe({
      next: t => {
        this.sessionTxns  = [...this.sessionTxns, t];
        this.modalWorking = false;
        this.activeModal  = null;
      },
      error: err => { this.modalError = tillError(err, 'Transaction failed. Check account balance and session status.'); this.modalWorking = false; },
    });
  }

  // ── Settle modal ───────────────────────────────────────────────────────────

  openSettleModal(): void {
    this.activeModal      = 'settle';
    this.settleActualCash = this.sessionRunningBalance;
    this.settleNote       = '';
    this.modalWorking     = false;
    this.modalError       = '';
  }

  submitSettle(): void {
    if (!this.teller || !this.selectedSession || this.settleActualCash < 0) return;
    this.modalWorking = true;
    const req: CloseSessionRequest = {
      actualCash:     this.settleActualCash,
      settlementNote: this.settleNote || undefined,
    };
    this.svc.closeSession(this.teller.id, this.selectedSession.id, req).subscribe({
      next: s => {
        this.sessions        = this.sessions.map(x => x.id === s.id ? s : x);
        this.selectedSession = s;
        this.modalWorking    = false;
        this.activeModal     = null;
      },
      error: err => { this.modalError = tillError(err, 'Settlement failed.'); this.modalWorking = false; },
    });
  }

  // ── Teller lifecycle ───────────────────────────────────────────────────────

  submitActivate(): void {
    if (!this.teller) return;
    this.modalWorking = true;
    this.svc.activate(this.teller.id).subscribe({
      next: t => { this.teller = t; this.modalWorking = false; this.activeModal = null; },
      error: () => { this.modalError = 'Activation failed.'; this.modalWorking = false; },
    });
  }

  submitCloseTeller(): void {
    if (!this.teller) return;
    this.modalWorking = true;
    this.svc.close(this.teller.id).subscribe({
      next: t => { this.teller = t; this.modalWorking = false; this.activeModal = null; },
      error: () => { this.modalError = 'Cannot close teller while a session is open.'; this.modalWorking = false; },
    });
  }

  closeModal(): void { if (!this.modalWorking) this.activeModal = null; }

  // ── Display helpers ────────────────────────────────────────────────────────

  tellerStatusVariant(s: string): 'success' | 'warning' | 'neutral' {
    return s === 'ACTIVE' ? 'success' : s === 'INACTIVE' ? 'warning' : 'neutral';
  }

  sessionStatusVariant(s: string): 'success' | 'neutral' {
    return s === 'OPEN' ? 'success' : 'neutral';
  }

  get sessionRunningBalance(): number {
    if (!this.selectedSession) return 0;
    const opening = this.selectedSession.openingBalance ?? 0;
    return this.sessionTxns.reduce((bal, t) =>
      t.transactionType === 'CASH_IN' ? bal + t.amount : bal - t.amount, opening);
  }

  txnSign(t: CashTransaction): string { return t.transactionType === 'CASH_IN' ? '+' : '−'; }
  txnClass(t: CashTransaction): string { return t.transactionType === 'CASH_IN' ? 'amount--in' : 'amount--out'; }
}
