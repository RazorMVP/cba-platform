import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink, ActivatedRoute, Router } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { StatusBadgeComponent } from '../../../../shared/components/status-badge/status-badge';
import { DialogComponent } from '../../../../shared/ui/overlay';
import { provideFormFieldDefaults } from '../../../../shared/ui/form-field';
import { MoneyPipe } from '../../../../shared/ui/money';
import {
  AccountService,
  Account,
  Transaction,
  AccountCreateRequest,
  AccountHold,
  AccountHoldRequest,
  DepositProductSummary,
  InstalmentSchedule,
  InstalmentStatus,
  InterestCalculation,
  MaturityInstruction,
  PreclosureQuote,
  TermUnit,
  termError,
  interestError,
  POSTING_PERIOD_NAMES,
  InterestPayout,
  AccountTerm,
  MaturityInstructionRequest,
  interestOwed,
} from '../account.service';
import { ProductService, DepositProduct, RateQuote } from '../../../products/product.service';
import { Subscription } from 'rxjs';
import { TellerService, Teller, TellerSession } from '../../teller/teller.service';
import { CustomerService, ImageMeta } from '../../customers/customer.service';
import { PageResponse } from '../../../../core/models/api-response.model';
import { environment } from '../../../../../environments/environment';
import { toIsoDate } from '../../../../shared/ui/form-field/dmy-date';

type ActiveTab = 'overview' | 'transactions' | 'interest' | 'holds' | 'qr' | 'schedule';
/** The term-deposit dialogs (GL PR 3d; `instalment` 3e-2), on `app-dialog`. */
type TermDialog = 'fund' | 'instruction' | 'preclose' | 'instalment' | null;

/** Account types with a term (GL PR 3a, 3e): locked while it runs, never a payout target. */
const TERM_TYPES = new Set(['FIXED_DEPOSIT', 'RECURRING_DEPOSIT']);
const ALL_INSTRUCTIONS: readonly MaturityInstruction[] = [
  'HOLD',
  'TRANSFER_TO_SAVINGS',
  'RENEW_PRINCIPAL',
  'RENEW_PRINCIPAL_AND_INTEREST',
];
/** A recurring deposit is kept or paid out at maturity, never renewed (GL PR 3e, R5a). */
const RECURRING_INSTRUCTIONS: readonly MaturityInstruction[] = ['HOLD', 'TRANSFER_TO_SAVINGS'];

/** Credits to the account. Every other type is a debit, except the two whose side depends on the account. */
const CREDIT_TYPES = new Set([
  'DEPOSIT',
  'TRANSFER_CREDIT',
  'LOAN_DISBURSEMENT',
  'INTEREST_CREDIT',
  'CARD_REFUND',
  'PREPAID_CARD_UNLOAD',
  'TERM_INTEREST_CREDIT',
  // Pre-closure of a deposit that paid interest out (deposit open items P): the tax on interest taken back is returned.
  // TERM_INTEREST_RECOVERY, the interest taken back, is a debit like every type not listed here.
  'WITHHOLDING_TAX_REFUND',
  // Written only by ExternalPaymentOutcomeService: a returned or failed external payment credited back to the
  // source account. Internal payment reversals post TRANSFER_CREDIT / TRANSFER_DEBIT instead.
  'REVERSAL',
]);

const TARGET_REQUIRED: readonly MaturityInstruction[] = ['TRANSFER_TO_SAVINGS', 'RENEW_PRINCIPAL'];

type ModalType =
  | 'approve'
  | 'activate'
  | 'reject'
  | 'freeze'
  | 'unfreeze'
  | 'close'
  | 'deposit'
  | 'withdraw'
  | 'statement'
  | 'placeHold'
  | 'releaseHold'
  | 'reactivate'
  | 'postInterest'
  | null;

/** Backend QrPaymentService.QrResponse. */
export interface QrCode {
  tokenId: string;
  qrBase64: string;
  payload: string;
  accountNumber: string;
  accountName: string;
  presetAmount: number | null;
  currency: string;
  expiresAt: string;
}

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-account-detail',
  standalone: true,
  imports: [
    CommonModule,
    RouterLink,
    FormsModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
    StatusBadgeComponent,
    DialogComponent,
    MoneyPipe,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './account-detail.html',
  styleUrl: './account-detail.scss',
})
export class AccountDetailComponent implements OnInit {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly svc = inject(AccountService);
  private readonly custSvc = inject(CustomerService);
  /** The holder's customer number, shown on the Customer card; null until loaded or when unreadable. */
  customerNumber: string | null = null;
  private readonly http = inject(HttpClient);
  private readonly productSvc = inject(ProductService);
  private readonly tellerSvc = inject(TellerService);
  /** Already ends in /api/v1 (every environment). */
  private readonly apiBase = environment.apiBaseUrl;

  account: Account | null = null;
  loading = true;
  error = '';

  // Creation mode
  isNew = false;
  saving = false;
  saveError = '';
  newForm: AccountCreateRequest = {
    customerId: '',
    productId: '',
    accountType: 'SAVINGS',
    depositPeriodType: 'MONTHS',
    maturityInstruction: 'HOLD',
    interestPayout: 'AT_MATURITY',
  };
  /** The chosen FIXED_DEPOSIT / RECURRING_DEPOSIT product, for its term, amount and frequency. */
  selectedProduct: DepositProduct | null = null;
  /** The rate the new deposit would book, from the backend (deposit open items R). */
  rateQuote: RateQuote | null = null;
  /** Why it can't open: the product's rate chart has no band for its amount and term. */
  rateRefusal = '';
  private rateSub?: Subscription;

  // ── Term deposits (GL PR 3d) ────────────────────────────────────────────────
  /** The customer's accounts: payout targets, funding sources, the target's number on the Term card. */
  customerAccounts: Account[] = [];
  termDialog: TermDialog = null;
  termWorking = false;
  termErrorText = '';
  // Fund at activation
  fundingSource: 'ACCOUNT' | 'CASH' = 'ACCOUNT';
  fundingAccountId = '';
  tellers: Teller[] = [];
  tellerId = '';
  tellerSessions: TellerSession[] = [];
  tellerSessionId = '';
  // Change the maturity instruction
  instructionForm: {
    maturityInstruction: MaturityInstruction;
    maturityTargetAccountId: string;
    interestPayout: InterestPayout;
    interestPayoutAccountId: string;
  } = {
    maturityInstruction: 'HOLD',
    maturityTargetAccountId: '',
    interestPayout: 'AT_MATURITY',
    interestPayoutAccountId: '',
  };
  /** The deposit's product, for the payouts it offers (deposit open items P-2); loaded with the instruction dialog. */
  instructionProduct: DepositProduct | null = null;
  // Pay an instalment (GL PR 3e-2); the source fields are the funding dialog's
  instalmentPayAmount: number | null = null;
  // Close early
  quote: PreclosureQuote | null = null;
  quoteLoading = false;
  precloseReason = '';
  /** '' keeps the money in the deposit. */
  precloseTargetId = '';

  readonly termUnits: TermUnit[] = ['DAYS', 'WEEKS', 'MONTHS', 'YEARS'];
  readonly termUnitLabels: Record<TermUnit, string> = {
    DAYS: 'days',
    WEEKS: 'weeks',
    MONTHS: 'months',
    YEARS: 'years',
  };
  readonly instructionLabels: Record<MaturityInstruction, string> = {
    HOLD: 'Keep in the deposit',
    TRANSFER_TO_SAVINGS: 'Pay everything to another account',
    RENEW_PRINCIPAL: 'Renew the principal, pay the interest out',
    RENEW_PRINCIPAL_AND_INTEREST: 'Renew principal and interest',
  };
  readonly payoutLabels: Record<InterestPayout, string> = {
    AT_MATURITY: 'At maturity',
    MONTHLY: 'Monthly',
    QUARTERLY: 'Every 3 months',
  };
  /** Interest still owed on a term: accrued less what periodic payouts paid out. */
  readonly interestOwed = interestOwed;

  // Open-account template (product dropdown)
  templateProducts: DepositProductSummary[] = [];
  templateAccountTypes: Account['accountType'][] = [
    'SAVINGS',
    'CHECKING',
    'FIXED_DEPOSIT',
    'RECURRING_DEPOSIT',
  ];
  templateLoading = false;

  // ── Photo (mandatory at account opening) ──────────────────────────────────
  photoMeta: ImageMeta | null = null;
  photoChecking = false;
  photoFile: File | null = null;
  photoPreviewUrl: string | null = null;

  activeTab: ActiveTab = 'overview';

  // Transactions tab (lazy-loaded)
  txns: Transaction[] = [];
  txnPage = 0;
  txnTotal = 0;
  txnLoading = false;
  txnLoaded = false;
  readonly txnPageSize = 20;

  // Interest tab (lazy-loaded)
  intTxns: Transaction[] = [];
  intPage = 0;
  intTotal = 0;
  intLoading = false;
  intLoaded = false;
  readonly intPageSize = 20;

  // Interest actions
  interestPreview: InterestCalculation | null = null;
  interestPreviewLoading = false;

  // Schedule tab (recurring deposit, lazy-loaded)
  schedule: InstalmentSchedule | null = null;
  scheduleLoading = false;
  scheduleLoaded = false;
  scheduleError = '';
  readonly instalmentStatusLabels: Record<InstalmentStatus, string> = {
    PAID: 'Paid',
    PARTLY_PAID: 'Part paid',
    MISSED: 'Missed',
    DUE: 'Due today',
    UPCOMING: 'Upcoming',
  };

  // Holds tab (lazy-loaded)
  holds: AccountHold[] = [];
  holdsLoading = false;
  holdsLoaded = false;
  holdToRelease: AccountHold | null = null;
  holdForm: AccountHoldRequest = { amount: 0, reason: '' };

  // QR tab (lazy-loaded)
  qrData: QrCode | null = null;
  qrLoading = false;
  qrLoaded = false;
  qrError = '';

  // Modal state
  activeModal: ModalType = null;
  modalWorking = false;
  modalError = '';

  // Teller action form
  tellerAmount = 0;
  tellerDescription = '';

  // Statement
  stmtFrom = '';
  stmtTo = '';
  stmtData: Record<string, unknown> | null = null;
  stmtLoading = false;
  stmtError = '';

  readonly typeLabels: Record<string, string> = {
    SAVINGS: 'Savings',
    CHECKING: 'Checking',
    FIXED_DEPOSIT: 'Fixed Deposit',
    RECURRING_DEPOSIT: 'Recurring Deposit',
  };
  readonly typeIcons: Record<string, string> = {
    SAVINGS: 'savings',
    CHECKING: 'account_balance_wallet',
    FIXED_DEPOSIT: 'lock_clock',
    RECURRING_DEPOSIT: 'event_repeat',
  };

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id')!;
    if (id === 'new') {
      this.isNew = true;
      this.loading = false;
      this.templateLoading = true;
      this.svc.getOpenAccountTemplate().subscribe({
        next: (t) => {
          this.templateProducts = t.depositProducts;
          this.templateAccountTypes = t.accountTypes;
          this.templateLoading = false;
        },
        error: () => {
          this.templateLoading = false;
        },
      });
      return;
    }
    this.svc.get(id).subscribe({
      next: (a) => {
        this.account = a;
        this.loading = false;
        this.loadCustomerNumber(a.customerId);
        if (a.term) this.loadCustomerAccounts(a.customerId);
      },
      error: () => {
        this.error = 'Account not found.';
        this.loading = false;
      },
    });
  }

  onProductSelected(productId: string): void {
    const product = this.templateProducts.find((p) => p.id === productId);
    if (product?.currencyCode) this.newForm.currencyCode = product.currencyCode;
    this.selectedProduct = null;
    if (product && this.isTermType(product.accountType)) {
      this.newForm.accountType = product.accountType as Account['accountType'];
      if (!this.instructionsFor(product.accountType).includes(this.newForm.maturityInstruction!)) {
        this.newForm.maturityInstruction = 'HOLD';
      }
      this.newForm.interestPayout = 'AT_MATURITY';
      this.newForm.interestPayoutAccountId = '';
      this.productSvc.getDepositProduct(product.id).subscribe({
        next: (p) => {
          this.selectedProduct = p;
          this.refreshRate();
        },
      });
    }
    this.refreshRate();
  }

  /**
   * The rate the deposit being opened would book (deposit open items R): asked of the backend whenever the product,
   * amount or term changes — from the product's rate chart in force today, else the product's rate. A chart with no
   * band for it refuses the deposit, so Open stays disabled and the form says why.
   */
  refreshRate(): void {
    this.rateSub?.unsubscribe();
    this.rateQuote = null;
    this.rateRefusal = '';
    const f = this.newForm;
    const product = this.selectedProduct;
    if (!product || product.id !== f.productId || !this.isTermType(f.accountType)) return;
    const amount = f.accountType === 'RECURRING_DEPOSIT' ? f.instalmentAmount : f.depositAmount;
    if (!amount || amount <= 0 || !f.depositPeriod || f.depositPeriod <= 0 || !f.depositPeriodType)
      return;
    this.rateSub = this.productSvc
      .quoteRate(product.id, amount, f.depositPeriod, f.depositPeriodType)
      .subscribe({
        next: (q) => {
          this.rateQuote = q;
        },
        error: (err) => {
          const code = (err as { error?: { errors?: { code?: string }[] } })?.error?.errors?.[0]
            ?.code;
          // Other refusals (term or amount out of range) are reported when the account is opened.
          if (code === 'RATE_NOT_AVAILABLE') this.rateRefusal = termError(err, '');
        },
      });
  }

  /**
   * The holder's customer number (e.g. CUST-000101) for the Customer card — the account carries only the customer's
   * internal id. Until deposit open items W-2 the card showed the holder's name under "Customer ID".
   */
  private loadCustomerNumber(customerId: string): void {
    this.custSvc.get(customerId).subscribe({
      next: (c) => {
        this.customerNumber = c.externalId ?? null;
      },
      error: () => {
        this.customerNumber = null;
      },
    });
  }

  isTermType(type: string | null | undefined): boolean {
    return !!type && TERM_TYPES.has(type);
  }

  /** The maturity instructions an account type may have. */
  instructionsFor(type: string | null | undefined): readonly MaturityInstruction[] {
    return type === 'RECURRING_DEPOSIT' ? RECURRING_INSTRUCTIONS : ALL_INSTRUCTIONS;
  }

  /** The new account's body: term fields only for a term deposit, the payout account only when it is used. */
  createBody(): AccountCreateRequest {
    const f = this.newForm;
    const body: AccountCreateRequest = {
      customerId: f.customerId.trim(),
      productId: f.productId,
      accountType: f.accountType,
    };
    if (f.currencyCode) body.currencyCode = f.currencyCode;
    if (this.isTermType(f.accountType)) {
      // A fixed deposit is funded once with its amount; a recurring deposit takes an instalment each period.
      if (f.accountType === 'RECURRING_DEPOSIT') body.instalmentAmount = f.instalmentAmount;
      else body.depositAmount = f.depositAmount;
      body.depositPeriod = f.depositPeriod;
      body.depositPeriodType = f.depositPeriodType;
      body.maturityInstruction = f.maturityInstruction;
      if (f.maturityInstruction !== 'HOLD' && f.maturityTargetAccountId) {
        body.maturityTargetAccountId = f.maturityTargetAccountId;
      }
      // Deposit open items P: only a periodic payout is sent — at maturity stays the body it was before P.
      if (f.accountType === 'FIXED_DEPOSIT' && this.isPeriodic(f.interestPayout)) {
        body.interestPayout = f.interestPayout;
        body.interestPayoutAccountId = f.interestPayoutAccountId;
      }
    }
    return body;
  }

  isPeriodic(payout: InterestPayout | null | undefined): boolean {
    return payout === 'MONTHLY' || payout === 'QUARTERLY';
  }

  /** The payouts a fixed deposit on {@code product} may choose: at maturity always; a recurring deposit none other. */
  payoutChoices(
    product: DepositProduct | null,
    accountType: string | null | undefined,
  ): InterestPayout[] {
    if (accountType !== 'FIXED_DEPOSIT') return ['AT_MATURITY'];
    const allowed = product?.allowedInterestPayouts ?? [];
    return (['AT_MATURITY', 'MONTHLY', 'QUARTERLY'] as InterestPayout[]).filter(
      (p) => p === 'AT_MATURITY' || allowed.includes(p),
    );
  }

  get termFieldsReady(): boolean {
    const f = this.newForm;
    if (!this.isTermType(f.accountType)) return true;
    const amount = f.accountType === 'RECURRING_DEPOSIT' ? f.instalmentAmount : f.depositAmount;
    if (!amount || amount <= 0 || !f.depositPeriod || f.depositPeriod <= 0) return false;
    if (
      f.accountType === 'FIXED_DEPOSIT' &&
      this.isPeriodic(f.interestPayout) &&
      !f.interestPayoutAccountId
    )
      return false;
    if (this.rateRefusal) return false;
    return !this.needsTarget(f.maturityInstruction) || !!f.maturityTargetAccountId;
  }

  /** A product's term unit (a plain string there) in words. */
  unitLabel(unit: string | null | undefined): string {
    return unit && unit in this.termUnitLabels ? this.termUnitLabels[unit as TermUnit] : '';
  }

  /** "every month", "every 2 weeks" — a recurring deposit's frequency in words. */
  everyLabel(n: number | null | undefined, type: string | null | undefined): string {
    const unit = (type ?? '').toLowerCase().replace(/s$/, '');
    return !n || n === 1 ? `every ${unit}` : `every ${n} ${unit}s`;
  }

  needsTarget(instruction: MaturityInstruction | undefined): boolean {
    return !!instruction && TARGET_REQUIRED.includes(instruction);
  }

  /** The customer's accounts that can receive a deposit's money: active, same currency, not a term deposit. */
  payoutAccounts(currencyCode: string | undefined, excludeId?: string): Account[] {
    return this.customerAccounts.filter(
      (a) =>
        a.id !== excludeId &&
        a.status === 'ACTIVE' &&
        !this.isTermType(a.accountType) &&
        (!currencyCode || a.currencyCode === currencyCode),
    );
  }

  accountNumberOf(id: string | null | undefined): string {
    if (!id) return '—';
    return this.customerAccounts.find((a) => a.id === id)?.accountNumber ?? id;
  }

  private loadCustomerAccounts(customerId: string): void {
    this.svc.list(0, 100, customerId).subscribe({
      next: (p) => {
        this.customerAccounts = p.content;
      },
      error: () => {
        this.customerAccounts = [];
      },
    });
  }

  onCustomerIdChange(): void {
    const id = this.newForm.customerId?.trim();
    this.photoMeta = null;
    this.photoFile = null;
    this.photoPreviewUrl = null;
    this.customerAccounts = [];
    if (!id) return;
    this.loadCustomerAccounts(id);
    this.photoChecking = true;
    this.custSvc.getImageMeta(id).subscribe({
      next: (meta) => {
        this.photoMeta = meta;
        this.photoChecking = false;
      },
      error: () => {
        this.photoMeta = { hasImage: false };
        this.photoChecking = false;
      },
    });
  }

  get photoReady(): boolean {
    // Passes if the customer already has an image OR a new file has been selected
    return this.photoMeta?.hasImage === true || this.photoFile !== null;
  }

  onPhotoSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) return;
    this.photoFile = file;
    const reader = new FileReader();
    reader.onload = () => (this.photoPreviewUrl = reader.result as string);
    reader.readAsDataURL(file);
  }

  clearPhoto(): void {
    this.photoFile = null;
    this.photoPreviewUrl = null;
  }

  submitCreate(): void {
    if (!this.newForm.customerId || !this.newForm.productId || !this.termFieldsReady) return;
    if (!this.photoReady) {
      this.saveError = 'A customer photo is required before opening an account.';
      return;
    }
    this.saving = true;
    this.saveError = '';

    const doCreate = () =>
      this.svc.create(this.createBody()).subscribe({
        next: (a) => this.router.navigate(['..', a.id], { relativeTo: this.route }),
        error: (err) => {
          this.saveError = termError(err, 'Failed to open account. Please try again.');
          this.saving = false;
        },
      });

    if (this.photoFile && !this.photoMeta?.hasImage) {
      // Upload first, then create account
      this.custSvc.uploadImage(this.newForm.customerId, this.photoFile).subscribe({
        next: () => doCreate(),
        error: () => {
          this.saveError = 'Photo upload failed. Please try again.';
          this.saving = false;
        },
      });
    } else {
      doCreate();
    }
  }

  // ── Tab navigation ──────────────────────────────────────────────────────────

  setTab(tab: ActiveTab): void {
    this.activeTab = tab;
    if (tab === 'transactions' && !this.txnLoaded) this.loadTxns();
    if (tab === 'interest' && !this.intLoaded) this.loadIntTxns();
    if (tab === 'holds' && !this.holdsLoaded) this.loadHolds();
    if (tab === 'qr' && !this.qrLoaded) this.loadQr();
    if (tab === 'schedule' && !this.scheduleLoaded) this.loadSchedule();
  }

  private loadSchedule(): void {
    if (!this.account) return;
    this.scheduleLoading = true;
    this.scheduleError = '';
    this.svc.instalmentSchedule(this.account.id).subscribe({
      next: (s) => {
        this.schedule = s;
        this.scheduleLoading = false;
        this.scheduleLoaded = true;
      },
      error: (err) => {
        this.scheduleError = termError(err, 'Could not load the schedule.');
        this.scheduleLoading = false;
      },
    });
  }

  // ── QR Payment ──────────────────────────────────────────────────────────────

  loadQr(): void {
    if (!this.account) return;
    this.qrLoading = true;
    this.qrError = '';
    this.http.get<{ data: QrCode }>(`${this.apiBase}/accounts/${this.account.id}/qr`).subscribe({
      next: (r) => {
        this.qrData = r.data;
        this.qrLoaded = true;
        this.qrLoading = false;
      },
      error: (err) => {
        this.qrError = err?.error?.errors?.[0]?.message ?? 'Failed to generate QR code';
        this.qrLoading = false;
      },
    });
  }

  refreshQr(): void {
    this.qrLoaded = false;
    this.qrData = null;
    this.loadQr();
  }

  // ── Transactions ────────────────────────────────────────────────────────────

  loadTxns(): void {
    if (!this.account) return;
    this.txnLoading = true;
    this.svc.getTransactions(this.account.id, this.txnPage, this.txnPageSize).subscribe({
      next: (p: PageResponse<Transaction>) => {
        this.txns = p.content;
        this.txnTotal = p.totalElements;
        this.txnLoaded = true;
        this.txnLoading = false;
      },
      error: () => {
        this.txnLoading = false;
      },
    });
  }

  prevTxnPage(): void {
    if (this.txnPage > 0) {
      this.txnPage--;
      this.txnLoaded = false;
      this.loadTxns();
    }
  }

  nextTxnPage(): void {
    if ((this.txnPage + 1) * this.txnPageSize < this.txnTotal) {
      this.txnPage++;
      this.txnLoaded = false;
      this.loadTxns();
    }
  }

  get txnTotalPages(): number {
    return Math.max(1, Math.ceil(this.txnTotal / this.txnPageSize));
  }
  get txnStartRow(): number {
    return this.txnTotal === 0 ? 0 : this.txnPage * this.txnPageSize + 1;
  }
  get txnEndRow(): number {
    return Math.min((this.txnPage + 1) * this.txnPageSize, this.txnTotal);
  }

  // ── Interest ────────────────────────────────────────────────────────────────

  loadIntTxns(): void {
    if (!this.account) return;
    this.intLoading = true;
    // A term deposit's interest is paid as TERM_INTEREST_CREDIT (GL PR 3b).
    const type = this.account.term ? 'TERM_INTEREST_CREDIT' : 'INTEREST_CREDIT';
    this.svc.getTransactions(this.account.id, this.intPage, this.intPageSize, type).subscribe({
      next: (p: PageResponse<Transaction>) => {
        this.intTxns = p.content;
        this.intTotal = p.totalElements;
        this.intLoaded = true;
        this.intLoading = false;
      },
      error: () => {
        this.intLoading = false;
      },
    });
  }

  prevIntPage(): void {
    if (this.intPage > 0) {
      this.intPage--;
      this.intLoaded = false;
      this.loadIntTxns();
    }
  }

  nextIntPage(): void {
    if ((this.intPage + 1) * this.intPageSize < this.intTotal) {
      this.intPage++;
      this.intLoaded = false;
      this.loadIntTxns();
    }
  }

  get intTotalPages(): number {
    return Math.max(1, Math.ceil(this.intTotal / this.intPageSize));
  }
  get intStartRow(): number {
    return this.intTotal === 0 ? 0 : this.intPage * this.intPageSize + 1;
  }
  get intEndRow(): number {
    return Math.min((this.intPage + 1) * this.intPageSize, this.intTotal);
  }

  // ── Holds ──────────────────────────────────────────────────────────────────

  loadHolds(): void {
    if (!this.account) return;
    this.holdsLoading = true;
    this.svc.getHolds(this.account.id).subscribe({
      next: (h) => {
        this.holds = h;
        this.holdsLoaded = true;
        this.holdsLoading = false;
      },
      error: () => {
        this.holdsLoading = false;
      },
    });
  }

  openPlaceHold(): void {
    this.holdForm = { amount: 0, reason: '' };
    this.openModal('placeHold');
  }

  openReleaseHold(hold: AccountHold): void {
    this.holdToRelease = hold;
    this.openModal('releaseHold');
  }

  doPlaceHold(): void {
    if (!this.account || this.holdForm.amount <= 0 || !this.holdForm.reason) return;
    this.modalWorking = true;
    this.svc.placeHold(this.account.id, this.holdForm).subscribe({
      next: () => {
        this.modalWorking = false;
        this.activeModal = null;
        this.holdsLoaded = false;
        this.loadHolds();
        this.svc.get(this.account!.id).subscribe({
          next: (a) => {
            this.account = a;
          },
        });
      },
      error: () => {
        this.modalError = 'Failed to place hold.';
        this.modalWorking = false;
      },
    });
  }

  doReleaseHold(): void {
    if (!this.account || !this.holdToRelease) return;
    this.modalWorking = true;
    this.svc.releaseHold(this.account.id, this.holdToRelease.id).subscribe({
      next: () => {
        this.modalWorking = false;
        this.activeModal = null;
        this.holdToRelease = null;
        this.holdsLoaded = false;
        this.loadHolds();
        this.svc.get(this.account!.id).subscribe({
          next: (a) => {
            this.account = a;
          },
        });
      },
      error: () => {
        this.modalError = 'Failed to release hold.';
        this.modalWorking = false;
      },
    });
  }

  doReactivate(): void {
    if (!this.account) return;
    this.modalWorking = true;
    this.svc.reactivate(this.account.id).subscribe({
      next: (a) => {
        this.account = a;
        this.modalWorking = false;
        this.activeModal = null;
      },
      error: () => {
        this.modalError = 'Reactivation failed.';
        this.modalWorking = false;
      },
    });
  }

  /** "month", "quarter", … — when savings interest is credited (deposit open items W). */
  get postingPeriodName(): string {
    const period = this.account?.savingsInterest?.postingPeriod;
    return period ? POSTING_PERIOD_NAMES[period] : 'period';
  }

  openPostInterestModal(): void {
    if (!this.account) return;
    this.interestPreview = null;
    this.interestPreviewLoading = true;
    this.openModal('postInterest');
    this.svc.calculateInterest(this.account.id).subscribe({
      next: (calc) => {
        this.interestPreview = calc;
        this.interestPreviewLoading = false;
      },
      error: () => {
        this.interestPreviewLoading = false;
        this.modalError = 'Could not fetch interest preview.';
      },
    });
  }

  doPostInterest(): void {
    if (!this.account) return;
    this.modalWorking = true;
    this.svc.postInterest(this.account.id).subscribe({
      next: (a) => {
        this.account = a;
        this.modalWorking = false;
        this.activeModal = null;
        this.intLoaded = false;
        this.loadIntTxns();
      },
      error: (err) => {
        this.modalError = interestError(err, 'The interest could not be credited.');
        this.modalWorking = false;
      },
    });
  }

  holdStatusVariant(s: AccountHold['status']): 'success' | 'warning' | 'neutral' {
    if (s === 'ACTIVE') return 'warning';
    if (s === 'RELEASED') return 'success';
    return 'neutral';
  }

  // ── Modal helpers ──────────────────────────────────────────────────────────

  openModal(type: ModalType): void {
    this.activeModal = type;
    this.modalWorking = false;
    this.modalError = '';
    this.tellerAmount = 0;
    this.tellerDescription = '';
    if (type === 'statement') {
      this.stmtData = null;
      this.stmtError = '';
      this.stmtLoading = false;
    }
  }

  loadStatement(): void {
    if (!this.account || !this.stmtFrom || !this.stmtTo) return;
    this.stmtLoading = true;
    this.stmtData = null;
    this.stmtError = '';
    this.svc.getStatement(this.account.id, this.stmtFrom, this.stmtTo).subscribe({
      next: (data) => {
        this.stmtData = data;
        this.stmtLoading = false;
      },
      error: () => {
        this.stmtError = 'Failed to generate statement.';
        this.stmtLoading = false;
      },
    });
  }

  closeModal(): void {
    if (!this.modalWorking) this.activeModal = null;
  }

  // ── Actions ────────────────────────────────────────────────────────────────

  doApprove(): void {
    if (!this.account) return;
    this.modalWorking = true;
    this.svc.approve(this.account.id).subscribe({
      next: (a) => {
        this.account = a;
        this.modalWorking = false;
        this.activeModal = null;
      },
      error: () => {
        this.modalError = 'Approval failed.';
        this.modalWorking = false;
      },
    });
  }

  doActivate(): void {
    if (!this.account) return;
    this.modalWorking = true;
    this.svc.activate(this.account.id).subscribe({
      next: (a) => {
        this.account = a;
        this.modalWorking = false;
        this.activeModal = null;
      },
      error: () => {
        this.modalError = 'Activation failed.';
        this.modalWorking = false;
      },
    });
  }

  doReject(): void {
    if (!this.account) return;
    this.modalWorking = true;
    this.svc.reject(this.account.id).subscribe({
      next: (a) => {
        this.account = a;
        this.modalWorking = false;
        this.activeModal = null;
      },
      error: () => {
        this.modalError = 'Reject failed.';
        this.modalWorking = false;
      },
    });
  }

  doFreeze(): void {
    if (!this.account) return;
    this.modalWorking = true;
    this.svc.freeze(this.account.id).subscribe({
      next: (a) => {
        this.account = a;
        this.modalWorking = false;
        this.activeModal = null;
      },
      error: () => {
        this.modalError = 'Freeze failed.';
        this.modalWorking = false;
      },
    });
  }

  doUnfreeze(): void {
    if (!this.account) return;
    this.modalWorking = true;
    this.svc.unfreeze(this.account.id).subscribe({
      next: (a) => {
        this.account = a;
        this.modalWorking = false;
        this.activeModal = null;
      },
      error: () => {
        this.modalError = 'Unfreeze failed.';
        this.modalWorking = false;
      },
    });
  }

  doClose(): void {
    if (!this.account) return;
    this.modalWorking = true;
    this.svc.close(this.account.id).subscribe({
      next: () => {
        this.router.navigate(['..'], { relativeTo: this.route });
      },
      error: (err) => {
        this.modalError = interestError(err, 'Close failed. Ensure balance is zero.');
        this.modalWorking = false;
      },
    });
  }

  doTellerAction(): void {
    if (!this.account || this.tellerAmount <= 0) return;
    this.modalWorking = true;
    const req$ =
      this.activeModal === 'deposit'
        ? this.svc.deposit(this.account.id, this.tellerAmount, this.tellerDescription || undefined)
        : this.svc.withdraw(
            this.account.id,
            this.tellerAmount,
            this.tellerDescription || undefined,
          );

    req$.subscribe({
      next: () => {
        this.modalWorking = false;
        this.activeModal = null;
        // Reload account balance and invalidate transaction cache
        this.txnLoaded = false;
        this.svc.get(this.account!.id).subscribe({
          next: (a) => {
            this.account = a;
          },
        });
        if (this.activeTab === 'transactions') {
          this.txnPage = 0;
          this.loadTxns();
        }
      },
      error: () => {
        this.modalError = 'Transaction failed.';
        this.modalWorking = false;
      },
    });
  }

  // ── Display helpers ────────────────────────────────────────────────────────

  statusVariant(s: Account['status']): 'success' | 'warning' | 'error' | 'neutral' | 'info' {
    if (s === 'ACTIVE') return 'success';
    if (s === 'APPROVED') return 'info';
    if (s === 'SUBMITTED') return 'warning';
    if (s === 'FROZEN' || s === 'REJECTED') return 'error';
    return 'neutral'; // DORMANT, CLOSED
  }

  /** True when lockinExpiryDate is present and today is on or before that date. */
  get inLockinPeriod(): boolean {
    const expiry = this.account?.lockinExpiryDate;
    if (!expiry) return false;
    return toIsoDate(new Date()) <= expiry;
  }

  /**
   * Money into the account. It used to be "the type contains CREDIT", which showed every DEPOSIT, disbursement and
   * refund as money out. Funding, instalments and maturity payouts are one type on both sides: the term deposit
   * receives the funding and instalments and pays out at maturity (a source or payout target is never a term deposit).
   */
  isCredit(t: Transaction): boolean {
    const termDeposit = this.isTermType(this.account?.accountType);
    if (
      t.transactionType === 'TERM_DEPOSIT_FUNDING' ||
      t.transactionType === 'RECURRING_DEPOSIT_INSTALMENT'
    ) {
      return termDeposit;
    }
    if (t.transactionType === 'MATURITY_TRANSFER') return !termDeposit;
    return CREDIT_TYPES.has(t.transactionType);
  }

  // ── Term deposits (GL PR 3d) ───────────────────────────────────────────────

  /** The term runs: money is locked until maturity or pre-closure. */
  get termRunning(): boolean {
    return this.account?.term?.status === 'ACTIVE';
  }

  get isRecurring(): boolean {
    return this.account?.accountType === 'RECURRING_DEPOSIT';
  }

  /** What the schedule still expects, from the term summary (the backend refuses more: EXCEEDS_SCHEDULE). */
  get instalmentsLeft(): number {
    const t = this.account?.term;
    if (!t?.instalmentAmount || !t.instalmentsTotal) return 0;
    const left = t.instalmentAmount * t.instalmentsTotal - (t.totalPaidIn ?? 0);
    return Math.max(0, Math.round(left * 100) / 100);
  }

  /** A running recurring deposit with something left to pay (GL PR 3e). */
  get canPayInstalment(): boolean {
    return (
      this.isRecurring &&
      this.account?.status === 'ACTIVE' &&
      this.termRunning &&
      this.instalmentsLeft > 0
    );
  }

  /** Pending or running, and before the maturity date (the backend's rule for changing the instruction). */
  get canChangeInstruction(): boolean {
    const a = this.account;
    const t = a?.term;
    if (!a || !t || !['SUBMITTED', 'APPROVED', 'ACTIVE'].includes(a.status)) return false;
    if (t.status === 'PENDING') return true;
    return t.status === 'ACTIVE' && !!t.maturityDate && toIsoDate(new Date()) < t.maturityDate;
  }

  get canPreclose(): boolean {
    const a = this.account;
    const t = a?.term;
    return (
      !!a &&
      a.status === 'ACTIVE' &&
      t?.status === 'ACTIVE' &&
      !!t.maturityDate &&
      toIsoDate(new Date()) < t.maturityDate
    );
  }

  openActivate(): void {
    if (this.account?.term) {
      this.openTermDialog('fund');
      return;
    }
    this.openModal('activate');
  }

  openTermDialog(dialog: Exclude<TermDialog, null>): void {
    if (!this.account) return;
    this.termDialog = dialog;
    this.termWorking = false;
    this.termErrorText = '';
    if (!this.customerAccounts.length) this.loadCustomerAccounts(this.account.customerId);
    if (dialog === 'fund' || dialog === 'instalment') {
      this.fundingSource = 'ACCOUNT';
      this.fundingAccountId = '';
      this.tellerId = '';
      this.tellerSessionId = '';
      this.tellerSessions = [];
    }
    if (dialog === 'instalment') {
      const t = this.account.term!;
      this.instalmentPayAmount = Math.min(t.instalmentAmount ?? 0, this.instalmentsLeft) || null;
    }
    if (dialog === 'instruction') {
      const t = this.account.term!;
      this.instructionForm = {
        maturityInstruction: t.maturityInstruction,
        maturityTargetAccountId: t.maturityTargetAccountId ?? '',
        interestPayout: t.interestPayout ?? 'AT_MATURITY',
        interestPayoutAccountId: t.interestPayoutAccountId ?? '',
      };
      this.instructionProduct = null;
      if (this.account.accountType === 'FIXED_DEPOSIT') {
        this.productSvc.getDepositProduct(this.account.productId).subscribe({
          next: (p) => {
            this.instructionProduct = p;
          },
          error: () => {
            this.instructionProduct = null;
          },
        });
      }
    }
    if (dialog === 'preclose') {
      this.quote = null;
      this.quoteLoading = true;
      this.precloseReason = '';
      this.precloseTargetId = '';
      this.svc.preclosureQuote(this.account.id).subscribe({
        next: (q) => {
          this.quote = q;
          this.quoteLoading = false;
        },
        error: (err) => {
          this.termErrorText = termError(err, 'Could not get the early-closure figures.');
          this.quoteLoading = false;
        },
      });
    }
  }

  dismissTermDialog(): void {
    if (!this.termWorking) this.termDialog = null;
  }

  onFundingSourceChange(): void {
    if (this.fundingSource === 'CASH' && !this.tellers.length) {
      this.tellerSvc.list().subscribe({
        next: (t) => {
          this.tellers = t.filter((x) => x.status === 'ACTIVE');
        },
      });
    }
  }

  onTellerChange(): void {
    this.tellerSessionId = '';
    this.tellerSessions = [];
    if (!this.tellerId) return;
    const currency = this.account?.currencyCode;
    this.tellerSvc.getSessions(this.tellerId).subscribe({
      next: (s) => {
        this.tellerSessions = s.filter((x) => x.status === 'OPEN' && x.currencyCode === currency);
      },
    });
  }

  get fundReady(): boolean {
    return this.fundingSource === 'ACCOUNT' ? !!this.fundingAccountId : !!this.tellerSessionId;
  }

  doFund(): void {
    if (!this.account || !this.fundReady) return;
    this.termWorking = true;
    this.termErrorText = '';
    const body =
      this.fundingSource === 'ACCOUNT'
        ? { fundingAccountId: this.fundingAccountId }
        : { tellerSessionId: this.tellerSessionId };
    this.svc.activate(this.account.id, body).subscribe({
      next: (a) => {
        this.account = a;
        this.termWorking = false;
        this.termDialog = null;
      },
      error: (err) => {
        this.termErrorText = termError(err, 'Activation failed.');
        this.termWorking = false;
      },
    });
  }

  instalmentVariant(s: InstalmentStatus): 'success' | 'warning' | 'error' | 'neutral' | 'info' {
    if (s === 'PAID') return 'success';
    if (s === 'MISSED') return 'error';
    if (s === 'DUE' || s === 'PARTLY_PAID') return 'warning';
    return 'neutral';
  }

  get instalmentReady(): boolean {
    const amount = this.instalmentPayAmount;
    return this.fundReady && !!amount && amount > 0 && amount <= this.instalmentsLeft;
  }

  doPayInstalment(): void {
    if (!this.account || !this.instalmentReady) return;
    this.termWorking = true;
    this.termErrorText = '';
    const amount = this.instalmentPayAmount!;
    const body =
      this.fundingSource === 'ACCOUNT'
        ? { amount, fundingAccountId: this.fundingAccountId }
        : { amount, tellerSessionId: this.tellerSessionId };
    this.svc.payInstalment(this.account.id, body).subscribe({
      next: (a) => {
        this.account = a;
        this.termWorking = false;
        this.termDialog = null;
        this.txnLoaded = false;
        this.scheduleLoaded = false;
        if (this.activeTab === 'schedule') this.loadSchedule();
        this.loadCustomerAccounts(a.customerId);
      },
      error: (err) => {
        this.termErrorText = termError(err, 'The instalment could not be paid.');
        this.termWorking = false;
      },
    });
  }

  get instructionReady(): boolean {
    const f = this.instructionForm;
    if (this.isPeriodic(f.interestPayout) && !f.interestPayoutAccountId) return false;
    return !this.needsTarget(f.maturityInstruction) || !!f.maturityTargetAccountId;
  }

  /** The instruction dialog's payout choices: the product's, and always the deposit's current one. */
  instructionPayoutChoices(term: AccountTerm): InterestPayout[] {
    const choices = this.payoutChoices(this.instructionProduct, this.account?.accountType);
    const current = term.interestPayout ?? 'AT_MATURITY';
    return choices.includes(current) ? choices : [...choices, current];
  }

  /**
   * The instruction dialog's body. The payout is sent only when it changed (deposit open items P-2): the backend keeps
   * it when left out, so an instruction change alone stays the body it was before P.
   */
  instructionBody(term: AccountTerm): MaturityInstructionRequest {
    const f = this.instructionForm;
    const body: MaturityInstructionRequest =
      f.maturityInstruction !== 'HOLD' && f.maturityTargetAccountId
        ? {
            maturityInstruction: f.maturityInstruction,
            maturityTargetAccountId: f.maturityTargetAccountId,
          }
        : { maturityInstruction: f.maturityInstruction };
    const accountNow = this.isPeriodic(f.interestPayout) ? f.interestPayoutAccountId : '';
    const changed =
      f.interestPayout !== (term.interestPayout ?? 'AT_MATURITY') ||
      accountNow !== (term.interestPayoutAccountId ?? '');
    if (changed) {
      body.interestPayout = f.interestPayout;
      if (accountNow) body.interestPayoutAccountId = accountNow;
    }
    return body;
  }

  doChangeInstruction(): void {
    if (!this.account || !this.instructionReady) return;
    this.termWorking = true;
    this.termErrorText = '';
    const body = this.instructionBody(this.account.term!);
    this.svc.changeMaturityInstruction(this.account.id, body).subscribe({
      next: (a) => {
        this.account = a;
        this.termWorking = false;
        this.termDialog = null;
      },
      error: (err) => {
        this.termErrorText = termError(err, 'The instruction could not be changed.');
        this.termWorking = false;
      },
    });
  }

  doPreclose(): void {
    if (!this.account || !this.precloseReason.trim()) return;
    this.termWorking = true;
    this.termErrorText = '';
    const body = this.precloseTargetId
      ? { reason: this.precloseReason.trim(), targetAccountId: this.precloseTargetId }
      : { reason: this.precloseReason.trim() };
    this.svc.prematureClose(this.account.id, body).subscribe({
      next: (a) => {
        this.account = a;
        this.termWorking = false;
        this.termDialog = null;
        this.txnLoaded = false;
        this.intLoaded = false;
        this.loadCustomerAccounts(a.customerId);
      },
      error: (err) => {
        this.termErrorText = termError(err, 'The deposit could not be closed early.');
        this.termWorking = false;
      },
    });
  }

  txnClass(t: Transaction): string {
    return this.isCredit(t) ? 'amount--credit' : 'amount--debit';
  }

  txnSign(t: Transaction): string {
    return this.isCredit(t) ? '+' : '−';
  }
}
