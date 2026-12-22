import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink, ActivatedRoute, Router } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { StatusBadgeComponent } from '../../../../shared/components/status-badge/status-badge';
import { ProductService, DepositProduct, DepositProductCreateRequest } from '../../product.service';
import type { InterestPayout } from '../../../operations/accounts/account.service';
import { MoneyPipe } from '../../../../shared/ui/money';
import { BankCurrencyService } from '../../../../core/currency/bank-currency.service';
import { RateChartsComponent } from '../rate-charts/rate-charts';

type DetailSection = 'core' | 'interest' | 'lockin' | 'term' | 'overdraft' | 'accounting';

/** A term product's rules (GL PR 3a): sent for FIXED_DEPOSIT and RECURRING_DEPOSIT products only. */
const TERM_FIELDS = [
  'minDepositTerm', 'minDepositTermType', 'maxDepositTerm', 'maxDepositTermType',
  'minDepositAmount', 'maxDepositAmount', 'preClosureRateReduction',
] as const satisfies readonly (keyof DepositProductCreateRequest)[];

/** A recurring product's instalment frequency (GL PR 3e): sent for RECURRING_DEPOSIT products only. */
const FREQUENCY_FIELDS = ['recurringFrequency', 'recurringFrequencyType'] as const satisfies readonly (keyof DepositProductCreateRequest)[];

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-deposit-product-detail',
  standalone: true,
  imports: [CommonModule, RouterLink, FormsModule, StatusBadgeComponent, MoneyPipe, RateChartsComponent],
  templateUrl: './deposit-product-detail.html',
  styleUrl: './deposit-product-detail.scss',
})
export class DepositProductDetailComponent implements OnInit {
  private readonly route  = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly svc    = inject(ProductService);
  private readonly bankCurrency = inject(BankCurrencyService);

  product: DepositProduct | null = null;
  loading = true;
  error = '';
  isNew = false;

  editMode  = false;
  saving    = false;
  saveError = '';
  form!: DepositProductCreateRequest;

  showDeactivateConfirm = false;
  deactivating = false;

  activeSection: DetailSection = 'core';

  readonly accountTypes          = ['SAVINGS', 'CHECKING', 'FIXED_DEPOSIT', 'RECURRING_DEPOSIT'];
  /** An instalment falls due every N days, weeks or months (a yearly one is a fixed deposit renewed). */
  readonly frequencyTypes        = ['MONTHS', 'WEEKS', 'DAYS'];
  // The backend's InterestCompounding and InterestPostingPeriodType (deposit open items W-2): QUARTERLY compounding,
  // ANNUALLY and SEMI_ANNUAL posting were refused (400 INVALID_FIELD).
  readonly interestCompoundings  = ['DAILY', 'MONTHLY', 'ANNUALLY'];
  readonly interestPostingTypes  = ['MONTHLY', 'QUARTERLY', 'BIANNUAL', 'ANNUAL'];
  readonly daysInYearTypes       = ['ACTUAL', 'DAYS_360', 'DAYS_364', 'DAYS_365'];
  readonly daysInMonthTypes      = ['ACTUAL', 'DAYS_30'];
  readonly lockinFreqTypes       = ['MONTHS', 'WEEKS', 'DAYS', 'YEARS'];
  readonly accountingTypes       = ['NONE', 'CASH'];

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id')!;
    if (id === 'new') {
      this.isNew = true;
      this.loading = false;
      this.enterEditMode(true);
      return;
    }
    this.svc.getDepositProduct(id).subscribe({
      next:  p  => { this.product = p; this.loading = false; },
      error: () => { this.error = 'Product not found.'; this.loading = false; },
    });
  }

  enterEditMode(blank = false): void {
    if (blank || !this.product) {
      this.form = {
        name: '', shortName: '', accountType: 'SAVINGS', currencyCode: '',
        minimumBalance: 0, interestRate: 0,
        interestCompounding: 'MONTHLY', interestPostingPeriodType: 'MONTHLY',
        daysInYearType: 'ACTUAL', daysInMonthType: 'ACTUAL',
        withdrawalFeeForTransfers: false, allowOverdraft: false,
        accountingType: 'NONE', chargeIds: [],
      };
    } else {
      const p = this.product;
      this.form = {
        name: p.name, shortName: p.shortName, description: p.description,
        accountType: p.accountType, currencyCode: p.currencyCode,
        minimumBalance: p.minimumBalance,
        minRequiredOpeningBalance: p.minRequiredOpeningBalance,
        interestRate: p.interestRate,
        interestCompounding: p.interestCompounding,
        interestPostingPeriodType: p.interestPostingPeriodType,
        daysInYearType: p.daysInYearType, daysInMonthType: p.daysInMonthType,
        lockinPeriodFrequency: p.lockinPeriodFrequency,
        lockinPeriodFrequencyType: p.lockinPeriodFrequencyType,
        withdrawalFeeForTransfers: p.withdrawalFeeForTransfers,
        allowOverdraft: p.allowOverdraft,
        overdraftLimit: p.overdraftLimit,
        nominalAnnualInterestRateOverdraft: p.nominalAnnualInterestRateOverdraft,
        minOverdraftForInterestCalculation: p.minOverdraftForInterestCalculation,
        accountingType: p.accountingType,
        savingsReferenceAccountId:          p.savingsReferenceAccount?.id,
        savingsControlAccountId:            p.savingsControlAccount?.id,
        transfersInSuspenseAccountId:       p.transfersInSuspenseAccount?.id,
        interestOnSavingsAccountId:         p.interestOnSavingsAccount?.id,
        incomeFromFeesAccountId:            p.incomeFromFeesAccount?.id,
        incomeFromPenaltiesAccountId:       p.incomeFromPenaltiesAccount?.id,
        writeOffAccountId:                  p.writeOffAccount?.id,
        overdraftPortfolioControlAccountId: p.overdraftPortfolioControlAccount?.id,
        chargeIds: p.charges.map(c => c.id),
        minDepositTerm: p.minDepositTerm,
        minDepositTermType: p.minDepositTermType,
        maxDepositTerm: p.maxDepositTerm,
        maxDepositTermType: p.maxDepositTermType,
        minDepositAmount: p.minDepositAmount,
        maxDepositAmount: p.maxDepositAmount,
        preClosureRateReduction: p.preClosureRateReduction,
        recurringFrequency: p.recurringFrequency,
        recurringFrequencyType: p.recurringFrequencyType,
        allowedInterestPayouts: p.allowedInterestPayouts ?? ['AT_MATURITY'],
        instalmentReminderDays: p.instalmentReminderDays ?? null,
      };
    }
    // A recurring product needs a frequency; monthly is the common one.
    this.form.recurringFrequencyType ??= 'MONTHS';
    if (blank || !this.product) this.bankCurrency.fillIfEmpty(this.form, 'currencyCode');
    this.editMode = true;
    this.saveError = '';
  }

  cancelEdit(): void {
    if (this.isNew) { this.router.navigate(['..'], { relativeTo: this.route }); return; }
    this.editMode = false;
    this.saveError = '';
  }

  save(): void {
    this.saving = true;
    this.saveError = '';
    const body = this.requestBody();
    const req$ = this.isNew
      ? this.svc.createDepositProduct(body)
      : this.svc.updateDepositProduct(this.product!.id, body);

    req$.subscribe({
      next: p => {
        this.product = p;
        this.saving = false;
        this.editMode = false;
        if (this.isNew) {
          this.isNew = false;
          this.router.navigate(['..', p.id], { relativeTo: this.route });
        }
      },
      error: () => { this.saveError = 'Save failed. Check all required fields.'; this.saving = false; },
    });
  }

  /**
   * The form as sent. A FIXED_DEPOSIT or RECURRING_DEPOSIT product sends its term rules — the backend replaces them on
   * every save, so leaving them out cleared them (this form never sent them before GL PR 3d) — and a recurring one its
   * frequency too. Other types send neither: the backend refuses them (TERM_ONLY_FOR_FIXED_DEPOSIT,
   * FREQUENCY_ONLY_FOR_RECURRING_DEPOSIT).
   */
  requestBody(): DepositProductCreateRequest {
    const type = this.form.accountType;
    // Reminders (deposit open items N): a blank field is "no reminders" — sent as 0, since a left-out field keeps
    // the product's setting.
    if (type === 'RECURRING_DEPOSIT') return { ...this.form, instalmentReminderDays: this.form.instalmentReminderDays || 0 };
    const body = { ...this.form };
    delete body.instalmentReminderDays;
    for (const field of FREQUENCY_FIELDS) delete body[field];
    if (type !== 'FIXED_DEPOSIT') for (const field of TERM_FIELDS) delete body[field];
    // Periodic payouts are for fixed deposits only (deposit open items P); others leave the field out.
    if (type !== 'FIXED_DEPOSIT') delete body.allowedInterestPayouts;
    return body;
  }

  /** Whether the product offers {@code payout} (deposit open items P-2); at maturity always. */
  offersPayout(payout: InterestPayout): boolean {
    return payout === 'AT_MATURITY' || (this.form?.allowedInterestPayouts ?? []).includes(payout);
  }

  togglePayout(payout: InterestPayout, offered: boolean): void {
    const now = new Set<InterestPayout>(this.form.allowedInterestPayouts ?? []);
    if (offered) now.add(payout); else now.delete(payout);
    now.add('AT_MATURITY'); // always offered, whatever was toggled
    this.form.allowedInterestPayouts = (['AT_MATURITY', 'MONTHLY', 'QUARTERLY'] as InterestPayout[]).filter(p => now.has(p));
  }

  /** "At maturity, monthly or every 3 months". */
  payoutsLabel(payouts: InterestPayout[] | null | undefined): string {
    const words = (payouts?.length ? payouts : ['AT_MATURITY' as InterestPayout]).map(p => this.payoutWords[p]);
    return words.length === 1 ? words[0] : words.slice(0, -1).join(', ') + ' or ' + words[words.length - 1];
  }

  /** As {@link payoutsLabel}, with a capital first letter: "At maturity, monthly or every 3 months". */
  payoutsSentence(payouts: InterestPayout[] | null | undefined): string {
    const words = this.payoutsLabel(payouts);
    return words.charAt(0).toUpperCase() + words.slice(1);
  }

  readonly payoutWords: Record<InterestPayout, string> = {
    AT_MATURITY: 'at maturity', MONTHLY: 'monthly', QUARTERLY: 'every 3 months',
  };

  private get shownType(): string | undefined {
    return this.editMode ? this.form?.accountType : this.product?.accountType;
  }

  /** A term product: fixed or recurring deposit. */
  get isTermProduct(): boolean {
    return this.shownType === 'FIXED_DEPOSIT' || this.shownType === 'RECURRING_DEPOSIT';
  }

  get isRecurring(): boolean {
    return this.shownType === 'RECURRING_DEPOSIT';
  }

  /** "every month", "every 2 weeks". */
  /** The product's reminders in words (deposit open items N). */
  remindersSentence(days: number | null | undefined): string {
    if (!days) return 'Off';
    return `${days} ${days === 1 ? 'day' : 'days'} before each instalment, and the day after one is missed`;
  }

  everyLabel(n: number | null | undefined, type: string | null | undefined): string {
    const unit = (type ?? '').toLowerCase().replace(/s$/, '');
    return !n || n === 1 ? `every ${unit}` : `every ${n} ${unit}s`;
  }

  confirmDeactivate(): void { this.showDeactivateConfirm = true; }

  deactivate(): void {
    if (!this.product) return;
    this.deactivating = true;
    this.svc.deactivateDepositProduct(this.product.id).subscribe({
      next: () => { this.router.navigate(['..'], { relativeTo: this.route }); },
      error: () => { this.deactivating = false; this.showDeactivateConfirm = false; },
    });
  }

  setSection(s: DetailSection): void { this.activeSection = s; }

  label(map: Record<string, string>, key: string): string { return map[key] ?? key; }

  readonly accountTypeLabels: Record<string, string> = {
    SAVINGS: 'Savings', CHECKING: 'Checking', FIXED_DEPOSIT: 'Fixed Deposit', RECURRING_DEPOSIT: 'Recurring Deposit',
  };
  readonly compoundingLabels: Record<string, string> = {
    DAILY: 'Daily', MONTHLY: 'Monthly', QUARTERLY: 'Quarterly', ANNUALLY: 'Annually',
  };
  readonly postingPeriodLabels: Record<string, string> = {
    MONTHLY: 'Monthly', QUARTERLY: 'Quarterly', BIANNUAL: 'Half-yearly', ANNUAL: 'Annually',
  };
  readonly lockinFreqLabels: Record<string, string> = {
    MONTHS: 'Months', WEEKS: 'Weeks', DAYS: 'Days', YEARS: 'Years',
  };

  readonly glAccountFields: Array<{ key: keyof DepositProduct; label: string }> = [
    { key: 'savingsReferenceAccount',          label: 'Savings Reference'          },
    { key: 'savingsControlAccount',            label: 'Savings Control'            },
    { key: 'transfersInSuspenseAccount',       label: 'Transfers in Suspense'      },
    { key: 'interestOnSavingsAccount',         label: 'Interest on Savings'        },
    { key: 'incomeFromFeesAccount',            label: 'Income from Fees'           },
    { key: 'incomeFromPenaltiesAccount',       label: 'Income from Penalties'      },
    { key: 'writeOffAccount',                  label: 'Write-Off'                  },
    { key: 'overdraftPortfolioControlAccount', label: 'Overdraft Portfolio Control'},
  ];
}
