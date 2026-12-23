import {
  ChangeDetectionStrategy,
  Component,
  inject,
  LOCALE_ID,
  OnInit,
  TemplateRef,
  ViewChild,
} from '@angular/core';
import { CommonModule, formatDate, formatNumber } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent } from '../../../shared/ui/data-grid';
import { DialogComponent } from '../../../shared/ui/overlay';
import { DateInputComponent, provideFormFieldDefaults, toIsoDate } from '../../../shared/ui/form-field';
import { BankCurrencyService } from '../../../core/currency/bank-currency.service';
import {
  CATEGORY_BASES,
  CATEGORY_LABELS,
  ChargeCap,
  ChargeCapRequest,
  CurrencyScope,
  RegulatoryCategory,
  SystemService,
} from '../system.service';

/** A rule as the grid shows it: every column already in words. */
export interface CapRow {
  id: string;
  cap: ChargeCap;
  feeType: string;
  currency: string;
  maximum: string;
  dates: string;
  source: string;
}

interface RuleForm {
  category: RegulatoryCategory;
  currencyScope: CurrencyScope;
  maxPercent: number | null;
  graceDays: number | null;
  effectiveFrom: string | null;
  effectiveTo: string | null;
  source: string;
}

type View = 'inForce' | 'all';

const CATEGORIES: RegulatoryCategory[] = [
  'MANAGEMENT_FEE',
  'COMMITMENT_FEE',
  'RESTRUCTURING_FEE',
  'FACILITY_ENHANCEMENT_FEE',
  'TOTAL_LENDING_FEES',
  'PENAL_CHARGE',
];

/**
 * The regulator's caps on loan fees (L.4b) as dated rules the bank keeps up to date: a rule in force keeps its
 * numbers — when the regulator revises a cap, the bank ends the rule and adds the next one, so what an older charge
 * was checked against stays on record. A rule not yet in force can be edited or deleted.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-charge-caps',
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
  templateUrl: './charge-caps.html',
  styleUrl: './charge-caps.scss',
})
export class ChargeCapsComponent implements OnInit {
  private readonly svc = inject(SystemService);
  private readonly bankCurrency = inject(BankCurrencyService);
  private readonly locale = inject(LOCALE_ID);

  @ViewChild('feeCell', { static: true }) feeCell!: TemplateRef<CellContext<CapRow>>;
  @ViewChild('statusCell', { static: true }) statusCell!: TemplateRef<CellContext<CapRow>>;
  @ViewChild('actionsCell', { static: true }) actionsCell!: TemplateRef<CellContext<CapRow>>;

  caps: ChargeCap[] = [];
  rows: CapRow[] = [];
  columns: CbaColumn<CapRow>[] = [];
  loading = true;
  loadError = '';
  view: View = 'inForce';
  /** The bank's own currency, for "Bank currency (NGN)"; null until known (or when it can't be read). */
  bankCode: string | null = null;

  readonly rowId = (r: CapRow): string => r.id;
  readonly categories = CATEGORIES;
  readonly categoryLabels = CATEGORY_LABELS;
  readonly scopes: CurrencyScope[] = ['LOCAL', 'FOREIGN', 'ANY'];

  dialog: 'rule' | 'end' | 'delete' | null = null;
  /** The rule being edited, ended or deleted; null while adding one. */
  target: ChargeCap | null = null;
  form: RuleForm = this.blankForm();
  /** End dialog: the rule's last day in force. */
  endDate: string | null = null;
  saving = false;
  formError = '';

  ngOnInit(): void {
    // Text wraps rather than being cut off: a rule is read whole (its limit and the circular it comes from).
    this.columns = [
      col.template<CapRow>('fee', 'Fee', this.feeCell, { flex: 1.2, minWidth: 170, wrap: true }),
      col.text<CapRow>('maximum', 'Maximum', { flex: 1.5, minWidth: 200, wrap: true }),
      col.text<CapRow>('dates', 'In force', { flex: 1, minWidth: 150, wrap: true, cellClass: 'caps-secondary' }),
      col.template<CapRow>('status', 'Status', this.statusCell, { width: 150 }),
      col.text<CapRow>('source', 'Source', { flex: 2, minWidth: 220, wrap: true, cellClass: 'caps-secondary' }),
      col.template<CapRow>('actions', 'Open', this.actionsCell, { width: 90, hideHeader: true }),
    ];
    this.bankCurrency.code().subscribe((c) => {
      this.bankCode = c;
      this.buildRows();
    });
    this.load();
  }

  load(): void {
    this.loading = true;
    this.loadError = '';
    this.svc.listChargeCaps().subscribe({
      next: (caps) => {
        this.caps = caps;
        this.loading = false;
        this.buildRows();
      },
      error: () => {
        this.loading = false;
        this.loadError = 'The fee caps could not be loaded.';
      },
    });
  }

  setView(v: View): void {
    this.view = v;
    this.buildRows();
  }

  get inForceCount(): number {
    return this.caps.filter((c) => c.inForce).length;
  }

  /** Rebuilt only when the data or the view changes, so the grid isn't re-fed on every check. */
  private buildRows(): void {
    const shown = this.view === 'inForce' ? this.caps.filter((c) => c.inForce) : this.caps;
    this.rows = shown.map((c) => ({
      id: c.id,
      cap: c,
      feeType: CATEGORY_LABELS[c.category],
      currency: this.scopeLabel(c.currencyScope),
      maximum: c.category === 'PENAL_CHARGE'
        ? `${this.maximumLabel(c)}, after ${c.graceDays ?? 0} days' grace`
        : this.maximumLabel(c),
      dates: this.datesLabel(c),
      source: c.source,
    }));
  }

  scopeLabel(s: CurrencyScope): string {
    if (s === 'LOCAL') return this.bankCode ? `Bank currency (${this.bankCode})` : 'Bank currency';
    return s === 'FOREIGN' ? 'Foreign currency' : 'Any currency';
  }

  /** "1% of the principal disbursed", "0.25% a month of the unpaid amount". */
  maximumLabel(c: Pick<ChargeCap, 'category' | 'maxPercent'>): string {
    return `${formatNumber(c.maxPercent, this.locale, '1.0-4')}% ${CATEGORY_BASES[c.category]}`;
  }

  datesLabel(c: ChargeCap): string {
    const from = this.day(c.effectiveFrom);
    return c.effectiveTo ? `${from} – ${this.day(c.effectiveTo)}` : `From ${from}`;
  }

  private day(iso: string): string {
    // No-break spaces: a date never splits across two lines of a wrapped cell.
    return formatDate(iso, 'd MMM yyyy', this.locale).replace(/ /g, '\u00a0');
  }

  statusOf(c: ChargeCap): { label: string; variant: 'success' | 'info' | 'neutral' } {
    if (c.inForce) return { label: 'In force', variant: 'success' };
    if (c.editable) return { label: 'Starts later', variant: 'info' };
    return { label: 'Ended', variant: 'neutral' };
  }

  /** A rule that has started can still be ended — or its end moved — until its last day has passed. */
  canEnd(c: ChargeCap): boolean {
    return !c.editable && (!c.effectiveTo || c.effectiveTo >= this.today());
  }

  /** The last column's cue: what opening the row does. */
  actionWord(c: ChargeCap): string {
    if (c.editable) return 'Edit';
    return this.canEnd(c) ? 'End' : '';
  }

  /** A row opens by click or Enter: a rule not yet in force to edit (or delete), one in force to end. */
  openRow(c: ChargeCap): void {
    if (c.editable) this.openEdit(c);
    else if (this.canEnd(c)) this.openEnd(c);
  }

  private today(): string {
    return toIsoDate(new Date());
  }

  // ── Adding and editing a rule ─────────────────────────────────────────────

  openNew(): void {
    this.target = null;
    this.form = this.blankForm();
    this.formError = '';
    this.dialog = 'rule';
  }

  openEdit(c: ChargeCap): void {
    this.target = c;
    this.form = {
      category: c.category,
      currencyScope: c.currencyScope,
      maxPercent: c.maxPercent,
      graceDays: c.graceDays,
      effectiveFrom: c.effectiveFrom,
      effectiveTo: c.effectiveTo,
      source: c.source,
    };
    this.formError = '';
    this.dialog = 'rule';
  }

  get isPenal(): boolean {
    return this.form.category === 'PENAL_CHARGE';
  }

  /** Grace days belong to penal rules only; a new penal rule starts at the banks' 7 days. */
  onCategoryChange(): void {
    if (!this.isPenal) this.form.graceDays = null;
    else if (this.form.graceDays == null) this.form.graceDays = 7;
  }

  get formReady(): boolean {
    const f = this.form;
    const percentOk = f.maxPercent != null && f.maxPercent >= 0 && f.maxPercent <= 100;
    const graceOk = !this.isPenal || (f.graceDays != null && f.graceDays >= 0 && f.graceDays <= 365);
    return percentOk && graceOk && !!f.effectiveFrom && !!f.source.trim();
  }

  /** The request, in the order the backend's record lists its fields; grace days null on a fee rule. */
  requestBody(): ChargeCapRequest {
    const f = this.form;
    return {
      category: f.category,
      currencyScope: f.currencyScope,
      maxPercent: f.maxPercent!,
      graceDays: this.isPenal ? f.graceDays : null,
      effectiveFrom: f.effectiveFrom!,
      effectiveTo: f.effectiveTo || null,
      source: f.source.trim(),
    };
  }

  saveRule(): void {
    if (this.saving || !this.formReady) return;
    this.saving = true;
    this.formError = '';
    const body = this.requestBody();
    const req$ = this.target
      ? this.svc.updateChargeCap(this.target.id, body)
      : this.svc.createChargeCap(body);
    req$.subscribe({
      next: (saved) => this.done(saved.inForce ? 'inForce' : 'all'),
      error: (e: HttpErrorResponse) => this.failed(e, 'The rule could not be saved.'),
    });
  }

  // ── Ending a rule ─────────────────────────────────────────────────────────

  openEnd(c: ChargeCap): void {
    this.target = c;
    this.endDate = c.effectiveTo ?? this.today();
    this.formError = '';
    this.dialog = 'end';
  }

  /** The whole rule as it is, with only its end date changed — the backend refuses any other change. */
  endBody(): ChargeCapRequest {
    const c = this.target!;
    return {
      category: c.category,
      currencyScope: c.currencyScope,
      maxPercent: c.maxPercent,
      graceDays: c.graceDays,
      effectiveFrom: c.effectiveFrom,
      effectiveTo: this.endDate,
      source: c.source,
    };
  }

  saveEnd(): void {
    if (this.saving || !this.target || !this.endDate) return;
    this.saving = true;
    this.formError = '';
    this.svc.updateChargeCap(this.target.id, this.endBody()).subscribe({
      next: () => this.done(this.view),
      error: (e: HttpErrorResponse) => this.failed(e, 'The rule could not be ended.'),
    });
  }

  // ── Deleting a rule not yet in force ──────────────────────────────────────

  askDelete(c: ChargeCap): void {
    this.target = c;
    this.formError = '';
    this.dialog = 'delete';
  }

  delete(): void {
    if (this.saving || !this.target) return;
    this.saving = true;
    this.svc.deleteChargeCap(this.target.id).subscribe({
      next: () => this.done(this.view),
      error: (e: HttpErrorResponse) => this.failed(e, 'The rule could not be deleted.'),
    });
  }

  dismiss(): void {
    if (!this.saving) this.dialog = null;
  }

  /** A rule saved to start later isn't in force today: switch to all rules so it shows. */
  private done(view: View): void {
    this.saving = false;
    this.dialog = null;
    this.view = view;
    this.load();
  }

  private failed(e: HttpErrorResponse, fallback: string): void {
    this.saving = false;
    this.formError = chargeCapError(e, fallback);
  }

  private blankForm(): RuleForm {
    return {
      category: 'MANAGEMENT_FEE',
      currencyScope: 'LOCAL',
      maxPercent: null,
      graceDays: null,
      effectiveFrom: toIsoDate(new Date()),
      effectiveTo: null,
      source: '',
    };
  }
}

/**
 * The backend's refusal in plain words: its messages name the overlapping rule or the date at fault. A 403 means the
 * user isn't an administrator (tellers can read the caps, only administrators change them).
 */
export function chargeCapError(e: HttpErrorResponse, fallback: string): string {
  if (e.status === 403) return 'Only administrators can change fee caps.';
  const message = (e.error as { errors?: { message?: string }[] } | null)?.errors?.[0]?.message;
  return message || fallback;
}
