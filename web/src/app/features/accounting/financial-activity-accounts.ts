import {
  Component,
  inject,
  OnInit,
  ChangeDetectionStrategy,
  TemplateRef,
  ViewChild,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatSelectModule } from '@angular/material/select';
import { StatusBadgeComponent } from '../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent } from '../../shared/ui/data-grid';
import { provideFormFieldDefaults } from '../../shared/ui/form-field';
import { DialogComponent } from '../../shared/ui/overlay';
import { ComboboxComponent, ComboOption } from '../../shared/ui/combobox';
import {
  AccountingService,
  FinancialActivityAccount,
  FinancialActivityRequest,
  FinancialActivityType,
  GlAccountType,
} from './accounting.service';

/** The backend's reason (envelope `errors[0].message`), or the fallback. */
function apiMessage(err: unknown, fallback: string): string {
  return (err as HttpErrorResponse)?.error?.errors?.[0]?.message ?? fallback;
}

/**
 * One label per backend `FinancialActivity` constant (38). The backend rejects any other value, and an activity
 * missing here could be neither picked nor read on screen — twelve were, until 3c-1b (external payments, cards,
 * prepaid wallets, term deposits, interest payable, withholding tax).
 */
export const ACTIVITY_LABELS: Record<FinancialActivityType, string> = {
  ASSET_FUND_SOURCE: 'Asset — Fund Source (Cash at Bank)',
  ASSET_CASH_AT_TELLER: 'Asset — Cash at Teller',
  ASSET_EXTERNAL_PAYMENT_NOSTRO: 'Asset — Nostro (Correspondent Bank Account)',
  ASSET_CARD_SCHEME_SETTLEMENT: 'Asset — Card Scheme Settlement Account',
  ASSET_CARD_SETTLEMENT_DIFFERENCES: 'Asset — Card Settlement Differences',
  ASSET_INTEREST_RECEIVABLE: 'Asset — Interest Receivable',
  ASSET_LOAN_PORTFOLIO: 'Asset — Loan Portfolio',
  ASSET_FEES_RECEIVABLE: 'Asset — Loan Fees and Penalties Receivable',
  ASSET_DEFERRED_LOAN_FEES: 'Asset (contra) — Deferred Loan Origination Fees',
  ASSET_LOAN_LOSS_ALLOWANCE: 'Asset (contra) — Loan Loss Allowance (IFRS 9)',
  ASSET_LOAN_MODIFICATION_DISCOUNT: 'Asset (contra) — Loan Modification Discount (IFRS 9 §5.4.3)',
  ASSET_OVERDRAFT_PORTFOLIO: 'Asset — Overdraft Portfolio',
  ASSET_FX_POSITION: 'Asset — FX Position',
  ASSET_FX_POSITION_EQUIVALENT: 'Asset — FX Position Equivalent',
  LIABILITY_SAVINGS_CONTROL: 'Liability — Savings Control',
  LIABILITY_TIME_DEPOSITS: 'Liability — Time Deposits',
  LIABILITY_INTEREST_PAYABLE: 'Liability — Interest Payable on Deposits',
  LIABILITY_WITHHOLDING_TAX: 'Liability — Withholding Tax Payable',
  LIABILITY_TRANSFER_IN_SUSPENSE: 'Liability — Transfer in Suspense',
  LIABILITY_EXTERNAL_PAYMENT_IN_TRANSIT: 'Liability — Outgoing Payments in Transit',
  LIABILITY_CARD_SETTLEMENT: 'Liability — Card Scheme Settlement Payable',
  LIABILITY_PREPAID_CARD: 'Liability — Prepaid Card Balances (CBN stored value)',
  LIABILITY_INCOME_IN_SUSPENSE: 'Liability — Interest and Fees in Suspense',
  EQUITY_MIGRATION_CLEARING: 'Equity — Legacy Balance Migration Clearing',
  EQUITY_RETAINED_EARNINGS: 'Equity — Retained Earnings',
  EQUITY_REGULATORY_RISK_RESERVE: 'Equity — Regulatory Risk Reserve (CBN, non-distributable)',
  INCOME_INTEREST: 'Income — Interest',
  INCOME_FEES: 'Income — Fees',
  INCOME_PENALTIES: 'Income — Penalties',
  INCOME_CARD_INTERCHANGE: 'Income — Card Interchange',
  INCOME_FX_GAIN_LOSS: 'Income — Net FX Gains',
  EXPENSE_INTEREST_ON_SAVINGS: 'Expense — Interest on Deposits',
  EXPENSE_LOAN_LOSS_PROVISION: 'Expense — Credit Impairment Charge (IFRS 9)',
  EXPENSE_LOAN_MODIFICATION_LOSS: 'Expense — Loan Modification and Waiver Losses',
  EXPENSE_WRITE_OFF: 'Expense — Write-off',
  EXPENSE_CARD_SCHEME_FEES: 'Expense — Card Scheme Fees',
  EXPENSE_CARD_INTERCHANGE: 'Expense — Card Interchange Paid',
  EXPENSE_CASH_OVER_SHORT: 'Expense — Cash Over and Short',
};

const GROUPS: { prefix: string; label: string }[] = [
  { prefix: 'ASSET_', label: 'Assets' },
  { prefix: 'LIABILITY_', label: 'Liabilities' },
  { prefix: 'EQUITY_', label: 'Equity' },
  { prefix: 'INCOME_', label: 'Income' },
  { prefix: 'EXPENSE_', label: 'Expenses' },
];

type Dialog = 'mapping' | 'remove' | null;

/**
 * Financial activity accounts (restyle 3c-1b): which GL account each kind of automatic posting goes to. A posting
 * whose activity has no mapping (and no product GL link) is refused, so the screen says how many are mapped. A row
 * opens its mapping in an `app-dialog`; Remove asks first in an `alertdialog`.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-financial-activity-accounts',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    MatFormFieldModule,
    MatSelectModule,
    StatusBadgeComponent,
    DataGridComponent,
    DialogComponent,
    ComboboxComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './financial-activity-accounts.html',
  styleUrl: './financial-activity-accounts.scss',
})
export class FinancialActivityAccountsComponent implements OnInit {
  private readonly svc = inject(AccountingService);

  @ViewChild('activityCell', { static: true }) activityCell!: TemplateRef<
    CellContext<FinancialActivityAccount>
  >;
  @ViewChild('typeCell', { static: true }) typeCell!: TemplateRef<
    CellContext<FinancialActivityAccount>
  >;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<
    CellContext<FinancialActivityAccount>
  >;

  readonly rowId = (m: FinancialActivityAccount): string => m.id;
  columns: CbaColumn<FinancialActivityAccount>[] = [];

  items: FinancialActivityAccount[] = [];
  loading = true;
  error = '';

  dialog: Dialog = null;
  editing: FinancialActivityAccount | null = null;
  working = false;
  modalError = '';

  form: FinancialActivityRequest = { financialActivity: 'ASSET_FUND_SOURCE', glAccountId: '' };

  /** DETAIL accounts (the ones that take postings), for the picker. */
  glOptions: ComboOption[] = [];

  readonly activityLabels = ACTIVITY_LABELS;
  readonly activities = Object.keys(ACTIVITY_LABELS) as FinancialActivityType[];

  get editingId(): string | null {
    return this.editing?.id ?? null;
  }

  ngOnInit(): void {
    this.columns = [
      col.template<FinancialActivityAccount>('activity', 'Financial Activity', this.activityCell, {
        field: 'financialActivity',
        flex: 2,
        minWidth: 300,
        sortable: true,
      }),
      col.text<FinancialActivityAccount>('glCode', 'GL Code', {
        width: 110,
        sortable: true,
        cellClass: 'gl-code-cell',
      }),
      col.text<FinancialActivityAccount>('glAccountName', 'GL Account', {
        flex: 1.2,
        sortable: true,
      }),
      col.template<FinancialActivityAccount>('type', 'Type', this.typeCell, {
        field: 'glAccountType',
        width: 130,
      }),
      col.template<FinancialActivityAccount>('open', 'Open', this.openCell, {
        width: 56,
        hideHeader: true,
      }),
    ];
    this.load();
    this.svc.listGlAccounts({ usage: 'DETAIL' }).subscribe({
      next: (list) => {
        this.glOptions = list.map((g) => ({ value: g.id, label: g.name, code: g.glCode }));
      },
    });
  }

  load(): void {
    this.loading = true;
    this.error = '';
    this.svc.listFinancialActivityAccounts().subscribe({
      next: (items) => {
        this.items = items;
        this.loading = false;
      },
      error: () => {
        this.error = 'Failed to load financial activity accounts.';
        this.loading = false;
      },
    });
  }

  /** Activities in chart order, grouped by type; a new mapping offers only those not mapped yet. */
  activityGroups(): { label: string; activities: FinancialActivityType[] }[] {
    const mapped = new Set(this.items.map((i) => i.financialActivity));
    const offered = this.activities.filter((a) =>
      this.editing ? a === this.editing.financialActivity : !mapped.has(a),
    );
    return GROUPS.map((g) => ({
      label: g.label,
      activities: offered.filter((a) => a.startsWith(g.prefix)),
    })).filter((g) => g.activities.length > 0);
  }

  get unmappedCount(): number {
    const mapped = new Set(this.items.map((i) => i.financialActivity));
    return this.activities.filter((a) => !mapped.has(a)).length;
  }

  /** The picker's options, with the mapping's own account even when the DETAIL list leaves it out. */
  pickerOptions(): ComboOption[] {
    const e = this.editing;
    if (!e || this.glOptions.some((o) => o.value === e.glAccountId)) return this.glOptions;
    return [{ value: e.glAccountId, label: e.glAccountName, code: e.glCode }, ...this.glOptions];
  }

  /**
   * What the open dialog offers, worked out once when it opens. The template must not call `pickerOptions()`: for a
   * mapping whose account isn't in the DETAIL list it builds a new array each time, the combobox takes every new array
   * as new options, and change detection never settles — the page hung opening such a mapping.
   */
  dialogGroups: { label: string; activities: FinancialActivityType[] }[] = [];
  dialogOptions: ComboOption[] = [];

  openCreate(): void {
    this.editing = null;
    this.dialogGroups = this.activityGroups();
    this.dialogOptions = this.pickerOptions();
    const first = this.dialogGroups[0]?.activities[0] ?? 'ASSET_FUND_SOURCE';
    this.form = { financialActivity: first, glAccountId: '' };
    this.modalError = '';
    this.dialog = 'mapping';
  }

  openEdit(item: FinancialActivityAccount): void {
    this.editing = item;
    this.dialogGroups = this.activityGroups();
    this.dialogOptions = this.pickerOptions();
    this.form = { financialActivity: item.financialActivity, glAccountId: item.glAccountId };
    this.modalError = '';
    this.dialog = 'mapping';
  }

  askRemove(): void {
    this.modalError = '';
    this.dialog = 'remove';
  }

  closeModal(): void {
    if (!this.working) this.dialog = null;
  }

  save(): void {
    this.working = true;
    this.modalError = '';
    const req$ = this.editingId
      ? this.svc.updateFinancialActivityAccount(this.editingId, this.form)
      : this.svc.createFinancialActivityAccount(this.form);

    req$.subscribe({
      next: () => {
        this.working = false;
        this.dialog = null;
        this.load();
      },
      error: (err) => {
        this.modalError = apiMessage(
          err,
          'Save failed. Check that this financial activity is not already mapped.',
        );
        this.working = false;
      },
    });
  }

  remove(): void {
    if (!this.editing) return;
    this.working = true;
    this.modalError = '';
    this.svc.deleteFinancialActivityAccount(this.editing.id).subscribe({
      next: () => {
        this.working = false;
        this.dialog = null;
        this.load();
      },
      error: (err) => {
        this.modalError = apiMessage(err, 'Failed to remove the mapping.');
        this.working = false;
      },
    });
  }

  activityLabel(activity: string): string {
    return this.activityLabels[activity as FinancialActivityType] ?? activity;
  }

  typeVariant(t: GlAccountType): 'success' | 'warning' | 'neutral' | 'info' {
    return (
      {
        ASSET: 'success',
        LIABILITY: 'warning',
        EQUITY: 'info',
        INCOME: 'success',
        EXPENSE: 'neutral',
      } as const
    )[t];
  }
}
