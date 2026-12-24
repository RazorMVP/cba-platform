import {
  Component,
  inject,
  OnInit,
  OnDestroy,
  ChangeDetectionStrategy,
  TemplateRef,
  ViewChild,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { Subject, takeUntil } from 'rxjs';
import { BankCurrencyService } from '../../core/currency/bank-currency.service';
import {
  BadgeVariant,
  StatusBadgeComponent,
} from '../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent } from '../../shared/ui/data-grid';
import { DateInputComponent, provideFormFieldDefaults } from '../../shared/ui/form-field';
import { DialogComponent } from '../../shared/ui/overlay';
import { TreasuryService, TreasuryPlacement, PlacementRequest } from './treasury.service';

type Modal = 'create' | 'edit' | 'delete' | 'command' | null;

const TYPE_LABELS: Record<string, string> = {
  FIXED_DEPOSIT: 'Fixed deposit',
  TREASURY_BILL: 'Treasury bill',
  BOND: 'Bond',
  CALL_MONEY: 'Call money',
  REPO: 'Repo',
};

const STATUS_VARIANTS: Record<string, BadgeVariant> = {
  PENDING: 'warning',
  ACTIVE: 'success',
  MATURED: 'info',
  CANCELLED: 'neutral',
};

/** The backend's reason (envelope `errors[0].message`), or the fallback. */
function apiMessage(err: unknown, fallback: string): string {
  return (err as HttpErrorResponse)?.error?.errors?.[0]?.message ?? fallback;
}

/**
 * Treasury placements (restyle 3c-2b): `app-data-grid` over every placement; a row opens it in an `app-dialog`,
 * where it is edited and taken through its lifecycle (activate, mature, cancel) or deleted. One tab stop per row
 * — the action column that ran past the card at 1440 px is gone. The request bodies are byte for byte what they
 * were (treasury.spec.ts, plan decision 3c-D7a: treasury posts nothing to the GL yet).
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-treasury-placements',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
    StatusBadgeComponent,
    DataGridComponent,
    DialogComponent,
    DateInputComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './placements.html',
  styleUrl: './placements.scss',
})
export class TreasuryPlacementsComponent implements OnInit, OnDestroy {
  private readonly destroy$ = new Subject<void>();

  @ViewChild('counterpartyCell', { static: true }) counterpartyCell!: TemplateRef<
    CellContext<TreasuryPlacement>
  >;
  @ViewChild('typeCell', { static: true }) typeCell!: TemplateRef<CellContext<TreasuryPlacement>>;
  @ViewChild('rateCell', { static: true }) rateCell!: TemplateRef<CellContext<TreasuryPlacement>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<TreasuryPlacement>>;

  readonly rowId = (p: TreasuryPlacement): string => p.id;
  columns: CbaColumn<TreasuryPlacement>[] = [];

  placements: TreasuryPlacement[] = [];
  loading = true;
  error = '';

  activeModal: Modal = null;
  modalError = '';
  modalWorking = false;
  /** The placement open in the dialog (edit, delete, command). */
  editing: TreasuryPlacement | null = null;

  // form state
  formReference = '';
  formCounterparty = '';
  formBic = '';
  formType = 'FIXED_DEPOSIT';
  formPrincipal: number | null = null;
  formRate: number | null = null;
  formCurrency = '';
  formStartDate: string | null = null;
  formMaturityDate: string | null = null;
  formExpectedReturn: number | null = null;
  formNotes = '';

  commandVerb = '';
  commandLabel = '';

  readonly placementTypes = Object.keys(TYPE_LABELS);
  /** The bank's currency is put first once known (C.1). */
  currencies = ['USD', 'EUR', 'GBP', 'KES', 'GHS', 'NGN'];

  private readonly svc = inject(TreasuryService);
  private readonly bankCurrency = inject(BankCurrencyService);

  get editingId(): string {
    return this.editing?.id ?? '';
  }
  get deletingRef(): string {
    return this.editing?.reference ?? '';
  }

  ngOnInit(): void {
    this.columns = [
      col.text<TreasuryPlacement>('reference', 'Reference', {
        width: 130,
        sortable: true,
        cellClass: 'ref-cell',
      }),
      col.template<TreasuryPlacement>('counterparty', 'Counterparty', this.counterpartyCell, {
        field: 'counterpartyName',
        flex: 1,
        minWidth: 200,
        sortable: true,
      }),
      col.template<TreasuryPlacement>('placementType', 'Type', this.typeCell, {
        field: 'placementType',
        width: 135,
        sortable: true,
      }),
      col.money<TreasuryPlacement>('principal', 'Principal', {
        width: 175,
        sortable: true,
        currency: (p) => p.currencyCode,
      }),
      col.template<TreasuryPlacement>('rate', 'Rate', this.rateCell, {
        field: 'interestRate',
        width: 80,
        cellClass: 'cba-cell--num',
      }),
      col.date<TreasuryPlacement>('maturityDate', 'Maturity', { width: 120, sortable: true }),
      col.money<TreasuryPlacement>('expectedReturn', 'Expected Return', {
        width: 160,
        currency: (p) => p.currencyCode,
        cellClass: 'muted-cell',
      }),
      col.status<TreasuryPlacement>('status', 'Status', (v) => STATUS_VARIANTS[v] ?? 'neutral', {
        width: 115,
        sortable: true,
      }),
      col.template<TreasuryPlacement>('open', 'Open', this.openCell, {
        width: 48,
        hideHeader: true,
      }),
    ];
    this.load();
    this.bankCurrency.code().subscribe((c) => {
      if (c) this.currencies = [c, ...this.currencies.filter((x) => x !== c)];
    });
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
  }

  load(): void {
    this.loading = true;
    this.error = '';
    this.svc
      .listPlacements()
      .pipe(takeUntil(this.destroy$))
      .subscribe({
        next: (p) => {
          this.placements = p;
          this.loading = false;
        },
        error: (e) => {
          this.error = apiMessage(e, 'Failed to load placements');
          this.loading = false;
        },
      });
  }

  openCreate(): void {
    this.resetForm();
    this.bankCurrency.fillIfEmpty(this, 'formCurrency');
    this.editing = null;
    this.modalError = '';
    this.activeModal = 'create';
  }

  openEdit(p: TreasuryPlacement): void {
    this.formReference = p.reference;
    this.formCounterparty = p.counterpartyName;
    this.formBic = p.counterpartyBic ?? '';
    this.formType = p.placementType;
    this.formPrincipal = p.principal;
    this.formRate = p.interestRate;
    this.formCurrency = p.currencyCode;
    if (p.currencyCode && !this.currencies.includes(p.currencyCode))
      this.currencies = [...this.currencies, p.currencyCode];
    this.formStartDate = p.startDate;
    this.formMaturityDate = p.maturityDate;
    this.formExpectedReturn = p.expectedReturn ?? null;
    this.formNotes = p.notes ?? '';
    this.editing = p;
    this.modalError = '';
    this.activeModal = 'edit';
  }

  /** From the edit dialog: ask before deleting. */
  openDelete(): void {
    this.modalError = '';
    this.activeModal = 'delete';
  }

  /** From the edit dialog: ask before a lifecycle command. */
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
    if (
      !this.formReference ||
      !this.formCounterparty ||
      !this.formPrincipal ||
      !this.formRate ||
      !this.formStartDate ||
      !this.formMaturityDate
    ) {
      this.modalError = 'Please fill in all required fields.';
      return;
    }
    const req: PlacementRequest = {
      reference: this.formReference,
      counterpartyName: this.formCounterparty,
      counterpartyBic: this.formBic || undefined,
      placementType: this.formType,
      principal: this.formPrincipal,
      interestRate: this.formRate,
      currencyCode: this.formCurrency,
      startDate: this.formStartDate,
      maturityDate: this.formMaturityDate,
      expectedReturn: this.formExpectedReturn ?? undefined,
      notes: this.formNotes || undefined,
    };
    this.modalWorking = true;
    this.modalError = '';
    const obs =
      this.activeModal === 'create'
        ? this.svc.createPlacement(req)
        : this.svc.updatePlacement(this.editingId, req);
    obs.pipe(takeUntil(this.destroy$)).subscribe({
      next: () => {
        this.activeModal = null;
        this.modalWorking = false;
        this.load();
      },
      error: (e) => {
        this.modalError = apiMessage(e, 'Save failed');
        this.modalWorking = false;
      },
    });
  }

  submitDelete(): void {
    this.modalWorking = true;
    this.svc
      .deletePlacement(this.editingId)
      .pipe(takeUntil(this.destroy$))
      .subscribe({
        next: () => {
          this.activeModal = null;
          this.modalWorking = false;
          this.load();
        },
        error: (e) => {
          this.modalError = apiMessage(e, 'Delete failed');
          this.modalWorking = false;
        },
      });
  }

  submitCommand(): void {
    this.modalWorking = true;
    this.svc
      .commandPlacement(this.editingId, this.commandVerb)
      .pipe(takeUntil(this.destroy$))
      .subscribe({
        next: () => {
          this.activeModal = null;
          this.modalWorking = false;
          this.load();
        },
        error: (e) => {
          this.modalError = apiMessage(e, 'Command failed');
          this.modalWorking = false;
        },
      });
  }

  /** What the backend accepts from each status (TreasuryService.commandPlacement). */
  availableCommands(p: TreasuryPlacement): { label: string; cmd: string }[] {
    if (p.status === 'PENDING') return [{ label: 'Activate', cmd: 'activate' }];
    if (p.status === 'ACTIVE')
      return [
        { label: 'Mature', cmd: 'mature' },
        { label: 'Cancel placement', cmd: 'cancel' },
      ];
    return [];
  }

  /** The backend refuses to delete an ACTIVE placement (INVALID_STATE): mature or cancel it first. */
  canDelete(p: TreasuryPlacement | null): boolean {
    return !!p && p.status !== 'ACTIVE';
  }

  typeLabel(t: string): string {
    return TYPE_LABELS[t] ?? t.replace(/_/g, ' ');
  }

  statusVariant(s: string): BadgeVariant {
    return STATUS_VARIANTS[s] ?? 'neutral';
  }

  private resetForm(): void {
    this.formReference = '';
    this.formCounterparty = '';
    this.formBic = '';
    this.formType = 'FIXED_DEPOSIT';
    this.formPrincipal = null;
    this.formRate = null;
    this.formCurrency = '';
    this.formStartDate = null;
    this.formMaturityDate = null;
    this.formExpectedReturn = null;
    this.formNotes = '';
  }
}
