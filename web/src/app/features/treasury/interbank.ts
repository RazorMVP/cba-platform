import { Component, inject, OnInit, OnDestroy, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { Subject, takeUntil } from 'rxjs';
import { BankCurrencyService } from '../../core/currency/bank-currency.service';
import { BadgeVariant, StatusBadgeComponent } from '../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent } from '../../shared/ui/data-grid';
import { DateInputComponent, provideFormFieldDefaults } from '../../shared/ui/form-field';
import { DialogComponent } from '../../shared/ui/overlay';
import { TreasuryService, TreasuryInterbankPosition, InterbankRequest } from './treasury.service';

type Modal = 'create' | 'edit' | 'delete' | 'command' | null;

const STATUS_VARIANTS: Record<string, BadgeVariant> = { ACTIVE: 'success', SETTLED: 'info', CANCELLED: 'neutral' };

/** The backend's reason (envelope `errors[0].message`), or the fallback. */
function apiMessage(err: unknown, fallback: string): string {
  return (err as HttpErrorResponse)?.error?.errors?.[0]?.message ?? fallback;
}

/**
 * Interbank positions (restyle 3c-2b): `app-data-grid` over every position; a row opens it in an `app-dialog`,
 * where it is edited, settled, cancelled or deleted. The request bodies are byte for byte what they were
 * (treasury.spec.ts, plan decision 3c-D7a).
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-treasury-interbank',
  standalone: true,
  imports: [
    CommonModule, FormsModule, MatFormFieldModule, MatInputModule, MatSelectModule,
    StatusBadgeComponent, DataGridComponent, DialogComponent, DateInputComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './interbank.html',
  styleUrl: './interbank.scss',
})
export class TreasuryInterbankComponent implements OnInit, OnDestroy {
  private readonly destroy$ = new Subject<void>();

  @ViewChild('counterpartyCell', { static: true }) counterpartyCell!: TemplateRef<CellContext<TreasuryInterbankPosition>>;
  @ViewChild('directionCell', { static: true }) directionCell!: TemplateRef<CellContext<TreasuryInterbankPosition>>;
  @ViewChild('rateCell', { static: true }) rateCell!: TemplateRef<CellContext<TreasuryInterbankPosition>>;
  @ViewChild('maturityCell', { static: true }) maturityCell!: TemplateRef<CellContext<TreasuryInterbankPosition>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<TreasuryInterbankPosition>>;

  readonly rowId = (p: TreasuryInterbankPosition): string => p.id;
  columns: CbaColumn<TreasuryInterbankPosition>[] = [];

  positions: TreasuryInterbankPosition[] = [];
  loading = true;
  error = '';

  activeModal: Modal = null;
  modalError = '';
  modalWorking = false;
  /** The position open in the dialog (edit, delete, command). */
  editing: TreasuryInterbankPosition | null = null;

  formReference = '';
  formCounterparty = '';
  formBic = '';
  formDirection = 'LENDING';
  formAmount: number | null = null;
  formCurrency = '';
  formRate: number | null = null;
  formStartDate: string | null = null;
  formMaturityDate: string | null = null;
  formNotes = '';

  commandVerb = '';
  commandLabel = '';

  /** The bank's currency is put first once known (C.1). */
  currencies = ['USD', 'EUR', 'GBP', 'KES', 'GHS', 'NGN'];

  private readonly svc = inject(TreasuryService);
  private readonly bankCurrency = inject(BankCurrencyService);

  get editingId(): string { return this.editing?.id ?? ''; }
  get deletingRef(): string { return this.editing?.reference ?? ''; }

  ngOnInit(): void {
    this.columns = [
      col.text<TreasuryInterbankPosition>('reference', 'Reference', { width: 130, sortable: true, cellClass: 'ref-cell' }),
      col.template<TreasuryInterbankPosition>('counterparty', 'Counterparty', this.counterpartyCell,
        { field: 'counterpartyName', flex: 1, minWidth: 200, sortable: true }),
      col.template<TreasuryInterbankPosition>('direction', 'Direction', this.directionCell, { field: 'direction', width: 125, sortable: true }),
      col.money<TreasuryInterbankPosition>('amount', 'Amount', { width: 175, sortable: true, currency: p => p.currencyCode }),
      col.template<TreasuryInterbankPosition>('rate', 'Rate', this.rateCell, { field: 'interestRate', width: 80, cellClass: 'cba-cell--num' }),
      col.date<TreasuryInterbankPosition>('startDate', 'Start', { width: 120, sortable: true }),
      col.template<TreasuryInterbankPosition>('maturity', 'Maturity', this.maturityCell, { field: 'maturityDate', width: 120, sortable: true }),
      col.status<TreasuryInterbankPosition>('status', 'Status', v => STATUS_VARIANTS[v] ?? 'neutral', { width: 115, sortable: true }),
      col.template<TreasuryInterbankPosition>('open', 'Open', this.openCell, { width: 48, hideHeader: true }),
    ];
    this.load();
    this.bankCurrency.code().subscribe(c => {
      if (c) this.currencies = [c, ...this.currencies.filter(x => x !== c)];
    });
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
  }

  load(): void {
    this.loading = true;
    this.error = '';
    this.svc.listPositions().pipe(takeUntil(this.destroy$)).subscribe({
      next: p => { this.positions = p; this.loading = false; },
      error: e => { this.error = apiMessage(e, 'Failed to load positions'); this.loading = false; },
    });
  }

  openCreate(): void {
    this.resetForm();
    this.bankCurrency.fillIfEmpty(this, 'formCurrency');
    this.editing = null;
    this.modalError = '';
    this.activeModal = 'create';
  }

  openEdit(pos: TreasuryInterbankPosition): void {
    this.formReference = pos.reference;
    this.formCounterparty = pos.counterpartyName;
    this.formBic = pos.counterpartyBic ?? '';
    this.formDirection = pos.direction;
    this.formAmount = pos.amount;
    this.formCurrency = pos.currencyCode;
    if (pos.currencyCode && !this.currencies.includes(pos.currencyCode)) this.currencies = [...this.currencies, pos.currencyCode];
    this.formRate = pos.interestRate;
    this.formStartDate = pos.startDate;
    this.formMaturityDate = pos.maturityDate ?? null;
    this.formNotes = pos.notes ?? '';
    this.editing = pos;
    this.modalError = '';
    this.activeModal = 'edit';
  }

  openDelete(): void {
    this.modalError = '';
    this.activeModal = 'delete';
  }

  openCommand(cmd: { label: string; cmd: string }): void {
    this.commandVerb = cmd.cmd;
    this.commandLabel = cmd.label;
    this.modalError = '';
    this.activeModal = 'command';
  }

  closeModal(): void {
    if (this.modalWorking) return;
    this.activeModal = null;
  }

  submitModal(): void {
    if (!this.formReference || !this.formCounterparty || !this.formAmount || !this.formRate || !this.formStartDate) {
      this.modalError = 'Please fill in all required fields.';
      return;
    }
    const req: InterbankRequest = {
      reference: this.formReference,
      counterpartyName: this.formCounterparty,
      counterpartyBic: this.formBic || undefined,
      direction: this.formDirection,
      amount: this.formAmount,
      currencyCode: this.formCurrency,
      interestRate: this.formRate,
      startDate: this.formStartDate,
      maturityDate: this.formMaturityDate || undefined,
      notes: this.formNotes || undefined,
    };
    this.modalWorking = true;
    this.modalError = '';
    const obs = this.activeModal === 'create'
      ? this.svc.createPosition(req)
      : this.svc.updatePosition(this.editingId, req);
    obs.pipe(takeUntil(this.destroy$)).subscribe({
      next: () => { this.activeModal = null; this.modalWorking = false; this.load(); },
      error: e => { this.modalError = apiMessage(e, 'Save failed'); this.modalWorking = false; },
    });
  }

  submitDelete(): void {
    this.modalWorking = true;
    this.svc.deletePosition(this.editingId).pipe(takeUntil(this.destroy$)).subscribe({
      next: () => { this.activeModal = null; this.modalWorking = false; this.load(); },
      error: e => { this.modalError = apiMessage(e, 'Delete failed'); this.modalWorking = false; },
    });
  }

  submitCommand(): void {
    this.modalWorking = true;
    this.svc.commandPosition(this.editingId, this.commandVerb).pipe(takeUntil(this.destroy$)).subscribe({
      next: () => { this.activeModal = null; this.modalWorking = false; this.load(); },
      error: e => { this.modalError = apiMessage(e, 'Command failed'); this.modalWorking = false; },
    });
  }

  /** What the backend accepts from each status (TreasuryService.commandPosition). */
  availableCommands(pos: TreasuryInterbankPosition): { label: string; cmd: string }[] {
    if (pos.status === 'ACTIVE') return [{ label: 'Settle', cmd: 'settle' }, { label: 'Cancel position', cmd: 'cancel' }];
    return [];
  }

  /** The backend refuses to delete an ACTIVE position (INVALID_STATE): settle or cancel it first. */
  canDelete(pos: TreasuryInterbankPosition | null): boolean {
    return !!pos && pos.status !== 'ACTIVE';
  }

  directionLabel(d: string): string {
    return d === 'LENDING' ? 'Lending' : d === 'BORROWING' ? 'Borrowing' : d;
  }

  /** Lending is money placed out (an asset), borrowing money taken in (a liability). */
  directionVariant(d: string): BadgeVariant {
    return d === 'LENDING' ? 'info' : 'warning';
  }

  statusVariant(s: string): BadgeVariant {
    return STATUS_VARIANTS[s] ?? 'neutral';
  }

  private resetForm(): void {
    this.formReference = '';
    this.formCounterparty = '';
    this.formBic = '';
    this.formDirection = 'LENDING';
    this.formAmount = null;
    this.formCurrency = '';
    this.formRate = null;
    this.formStartDate = null;
    this.formMaturityDate = null;
    this.formNotes = '';
  }
}
