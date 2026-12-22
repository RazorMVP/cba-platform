import {
  ChangeDetectionStrategy,
  Component,
  forwardRef,
  inject,
  Input,
  LOCALE_ID,
  OnChanges,
  SimpleChanges,
} from '@angular/core';
import { CommonModule, formatDate, formatNumber } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { StatusBadgeComponent } from '../../../../shared/components/status-badge/status-badge';
import { CbaColumn, col, DataGridComponent } from '../../../../shared/ui/data-grid';
import { DialogComponent } from '../../../../shared/ui/overlay';
import {
  DateInputComponent,
  provideFormFieldDefaults,
  toIsoDate,
} from '../../../../shared/ui/form-field';
import {
  DepositProduct,
  ProductService,
  RateChart,
  RateChartRequest,
  RateSlab,
  TermUnit,
} from '../../product.service';

/** One band of the selected chart, in words, as the grid shows it. */
export interface SlabRow {
  id: string;
  term: string;
  amount: string;
  rate: number;
}

/** A band being edited: blanks are null (no limit / not yet typed). */
interface SlabForm {
  termOver: number | null;
  termUpTo: number | null;
  amountOver: number | null;
  amountUpTo: number | null;
  annualRate: number | null;
}

interface ChartForm {
  name: string;
  termType: TermUnit;
  effectiveFrom: string | null;
  effectiveTo: string | null;
  slabs: SlabForm[];
}

const UNIT_WORDS: Record<TermUnit, string> = {
  DAYS: 'days',
  WEEKS: 'weeks',
  MONTHS: 'months',
  YEARS: 'years',
};

/**
 * A term deposit product's rate charts (deposit open items R): the rate a deposit books by its term and amount,
 * chart by chart, each in force for a range of dates. A deposit books the rate of the chart in force the day it opens
 * (or renews); with no chart in force, the product's rate. A chart deposits booked from can only be renamed or ended.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-rate-charts',
  standalone: true,
  // forwardRef: in the unit-test bundle the data-grid chunk can be evaluated after this one (it was undefined here
  // when the whole suite ran); the reference is read when the component compiles, not when this module loads.
  imports: [
    CommonModule,
    FormsModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
    StatusBadgeComponent,
    forwardRef(() => DataGridComponent),
    DialogComponent,
    DateInputComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './rate-charts.html',
  styleUrl: './rate-charts.scss',
})
export class RateChartsComponent implements OnChanges {
  private readonly svc = inject(ProductService);
  private readonly locale = inject(LOCALE_ID);

  @Input({ required: true }) product!: DepositProduct;

  charts: RateChart[] = [];
  loading = true;
  loadError = '';
  selected: RateChart | null = null;
  /** The selected chart's bands; rebuilt only when the selection changes, so the grid isn't re-fed every check. */
  rows: SlabRow[] = [];

  readonly columns: CbaColumn<SlabRow>[] = [
    col.text<SlabRow>('term', 'Term', { flex: 2 }),
    col.text<SlabRow>('amount', 'Amount', { flex: 2 }),
    col.money<SlabRow>('rate', 'Rate (% a year)', { flex: 1 }),
  ];
  readonly rowId = (r: SlabRow): string => r.id;
  readonly termUnits: TermUnit[] = ['MONTHS', 'WEEKS', 'DAYS', 'YEARS'];
  readonly unitWords = UNIT_WORDS;

  dialog: 'edit' | 'delete' | null = null;
  /** The chart being edited; null while adding one. */
  editing: RateChart | null = null;
  form: ChartForm = this.blankForm();
  saving = false;
  formError = '';

  ngOnChanges(changes: SimpleChanges): void {
    const before = changes['product']?.previousValue as DepositProduct | undefined;
    if (changes['product'] && before?.id !== this.product?.id) this.load();
  }

  load(selectId?: string): void {
    this.loading = true;
    this.loadError = '';
    this.svc.listRateCharts(this.product.id).subscribe({
      next: (charts) => {
        this.charts = charts;
        this.loading = false;
        const pick =
          charts.find((c) => c.id === selectId) ??
          charts.find((c) => this.inForceToday(c)) ??
          charts[0] ??
          null;
        this.select(pick);
      },
      error: () => {
        this.loading = false;
        this.loadError = 'The rate charts could not be loaded.';
      },
    });
  }

  select(chart: RateChart | null): void {
    this.selected = chart;
    this.rows = chart
      ? chart.slabs.map((s, i) => ({
          id: `${chart.id}-${i}`,
          term: this.termLabel(s, chart.termType),
          amount: this.amountLabel(s),
          rate: s.annualRate,
        }))
      : [];
  }

  inForceToday(c: RateChart): boolean {
    const today = toIsoDate(new Date());
    return c.effectiveFrom <= today && (!c.effectiveTo || today <= c.effectiveTo);
  }

  datesLabel(c: RateChart): string {
    const from = formatDate(c.effectiveFrom, 'd MMM yyyy', this.locale);
    return c.effectiveTo
      ? `${from} – ${formatDate(c.effectiveTo, 'd MMM yyyy', this.locale)}`
      : `From ${from}, no end`;
  }

  /** "Up to 6 months", "Over 6, up to 12 months", "Over 12 months", "Any term". */
  termLabel(s: RateSlab, unit: TermUnit): string {
    const u = UNIT_WORDS[unit];
    if (s.termOver > 0 && s.termUpTo != null) return `Over ${s.termOver}, up to ${s.termUpTo} ${u}`;
    if (s.termUpTo != null) return `Up to ${s.termUpTo} ${u}`;
    if (s.termOver > 0) return `Over ${s.termOver} ${u}`;
    return 'Any term';
  }

  /** The same for amounts, in the product's currency. */
  amountLabel(s: RateSlab): string {
    const over = s.amountOver != null && s.amountOver > 0 ? this.money(s.amountOver) : null;
    const upTo = s.amountUpTo != null ? this.money(s.amountUpTo) : null;
    if (over && upTo) return `Over ${over}, up to ${upTo}`;
    if (upTo) return `Up to ${upTo}`;
    if (over) return `Over ${over}`;
    return 'Any amount';
  }

  private money(amount: number): string {
    const text = formatNumber(amount, this.locale, '1.2-2');
    return this.product.currencyCode ? `${this.product.currencyCode} ${text}` : text;
  }

  // ── Adding and editing ────────────────────────────────────────────────────

  /** A chart deposits booked from: its bands, unit and start date can't change. */
  get locked(): boolean {
    return !!this.editing?.inUse;
  }

  openNew(): void {
    this.editing = null;
    this.form = this.blankForm();
    this.formError = '';
    this.dialog = 'edit';
  }

  openEdit(c: RateChart): void {
    this.editing = c;
    this.form = {
      name: c.name,
      termType: c.termType,
      effectiveFrom: c.effectiveFrom,
      effectiveTo: c.effectiveTo,
      slabs: c.slabs.map((s) => ({ ...s })),
    };
    this.formError = '';
    this.dialog = 'edit';
  }

  /** A new band starts where the last one ends, so a chart is built term band after term band. */
  addSlab(): void {
    const last = this.form.slabs[this.form.slabs.length - 1];
    this.form.slabs.push({
      termOver: last?.termUpTo ?? 0,
      termUpTo: null,
      amountOver: null,
      amountUpTo: null,
      annualRate: null,
    });
  }

  removeSlab(i: number): void {
    this.form.slabs.splice(i, 1);
  }

  get formReady(): boolean {
    const f = this.form;
    return (
      !!f.name.trim() &&
      !!f.effectiveFrom &&
      f.slabs.length > 0 &&
      f.slabs.every((s) => s.annualRate != null && s.annualRate >= 0 && s.annualRate <= 100)
    );
  }

  /** The request: blanks sent as null (no limit), the lower term as 0 when left blank. */
  requestBody(): RateChartRequest {
    const f = this.form;
    return {
      name: f.name.trim(),
      termType: f.termType,
      effectiveFrom: f.effectiveFrom!,
      effectiveTo: f.effectiveTo || null,
      slabs: f.slabs.map((s) => ({
        termOver: s.termOver ?? 0,
        termUpTo: s.termUpTo ?? null,
        amountOver: s.amountOver ?? null,
        amountUpTo: s.amountUpTo ?? null,
        annualRate: s.annualRate!,
      })),
    };
  }

  save(): void {
    if (this.saving || !this.formReady) return;
    this.saving = true;
    this.formError = '';
    const body = this.requestBody();
    const req$ = this.editing
      ? this.svc.updateRateChart(this.product.id, this.editing.id, body)
      : this.svc.createRateChart(this.product.id, body);
    req$.subscribe({
      next: (saved) => {
        this.saving = false;
        this.dialog = null;
        this.load(saved.id);
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.formError = rateChartError(e, 'The rate chart could not be saved.');
      },
    });
  }

  // ── Deleting ──────────────────────────────────────────────────────────────

  askDelete(c: RateChart): void {
    this.editing = c;
    this.formError = '';
    this.dialog = 'delete';
  }

  delete(): void {
    if (this.saving || !this.editing) return;
    this.saving = true;
    this.svc.deleteRateChart(this.product.id, this.editing.id).subscribe({
      next: () => {
        this.saving = false;
        this.dialog = null;
        this.load();
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.formError = rateChartError(e, 'The rate chart could not be deleted.');
      },
    });
  }

  dismiss(): void {
    if (!this.saving) this.dialog = null;
  }

  private blankForm(): ChartForm {
    return {
      name: '',
      termType: 'MONTHS',
      effectiveFrom: toIsoDate(new Date()),
      effectiveTo: null,
      slabs: [
        {
          termOver: 0,
          termUpTo: null,
          amountOver: null,
          amountUpTo: null,
          annualRate: this.product?.interestRate ?? null,
        },
      ],
    };
  }
}

/**
 * The backend's refusal in plain words. Its messages already name the slab, chart or date at fault; a 403 means the
 * user isn't an administrator (only administrators change rates).
 */
export function rateChartError(e: HttpErrorResponse, fallback: string): string {
  if (e.status === 403) return 'Only administrators can change rate charts.';
  const message = (e.error as { errors?: { message?: string }[] } | null)?.errors?.[0]?.message;
  return message || fallback;
}
