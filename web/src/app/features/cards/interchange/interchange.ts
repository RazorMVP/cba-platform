import { Component, OnInit, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { BankCurrencyService } from '../../../core/currency/bank-currency.service';
import { CardsService, InterchangeRate, InterchangeRateRequest, SchemeFee, SchemeType, CardType, TransactionType, ChannelType } from '../cards.service';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-interchange',
  standalone: true,
  imports: [CommonModule, FormsModule],
  templateUrl: './interchange.html',
  styleUrl: './interchange.scss',
})
export class InterchangeComponent implements OnInit {
  private readonly svc = inject(CardsService);
  private readonly bankCurrency = inject(BankCurrencyService);

  rates: InterchangeRate[] = [];
  fees: SchemeFee[] = [];
  loading = true;
  activeTab: 'rates' | 'fees' = 'rates';
  showModal = false;
  editId: string | null = null;
  schemeFilter: SchemeType | '' = '';

  form: InterchangeRateRequest = {
    scheme: 'VISA', cardType: 'DEBIT', transactionType: 'PURCHASE', channel: 'CARD_PRESENT',
    ratePercent: 1.5, fixedFee: 0, currencyCode: '', effectiveFrom: '',
  };

  readonly schemes: SchemeType[] = ['VISA', 'MASTERCARD', 'VERVE', 'AFRIGO', 'UNIONPAY'];
  readonly cardTypes: CardType[] = ['DEBIT', 'PREPAID', 'CREDIT'];
  readonly txnTypes: TransactionType[] = ['PURCHASE', 'CASH', 'REFUND'];
  readonly channels: ChannelType[] = ['CARD_PRESENT', 'CNP'];

  ngOnInit(): void { this.load(); }

  load(): void {
    this.loading = true;
    this.svc.listRates().subscribe({ next: r => { this.rates = r; this.loading = false; }, error: () => { this.loading = false; } });
    this.svc.listSchemeFees().subscribe({ next: f => this.fees = f, error: () => {} });
  }

  get filteredRates(): InterchangeRate[] {
    return this.schemeFilter ? this.rates.filter(r => r.scheme === this.schemeFilter) : this.rates;
  }

  openCreate(): void { this.editId = null; this.form = { scheme: 'VISA', cardType: 'DEBIT', transactionType: 'PURCHASE', channel: 'CARD_PRESENT', ratePercent: 1.5, fixedFee: 0, currencyCode: '', effectiveFrom: '' }; this.bankCurrency.fillIfEmpty(this.form, 'currencyCode'); this.showModal = true; }
  openEdit(r: InterchangeRate): void {
    this.editId = r.id;
    this.form = { scheme: r.scheme, cardType: r.cardType, transactionType: r.transactionType, channel: r.channel, ratePercent: r.ratePercent, fixedFee: r.fixedFee, currencyCode: r.currencyCode, effectiveFrom: r.effectiveFrom, effectiveTo: r.effectiveTo ?? undefined, mccCategory: r.mccCategory ?? undefined };
    this.showModal = true;
  }
  closeModal(): void { this.showModal = false; }

  submit(): void {
    const obs$ = this.editId ? this.svc.updateRate(this.editId, this.form) : this.svc.createRate(this.form);
    obs$.subscribe({ next: () => { this.closeModal(); this.load(); } });
  }

  deleteRate(id: string): void { this.svc.deleteRate(id).subscribe({ next: () => this.load() }); }

  totalFeePercent(amount: number, rate: InterchangeRate): number { return rate.ratePercent + (rate.fixedFee / amount * 100); }

  /** Plain-words name of a scheme fee type. */
  feeTypeLabel(type: string): string {
    return FEE_TYPES[type]?.label ?? type;
  }

  /** When a scheme fee type is charged (card-service, backlog 15d). */
  feeTypeHint(type: string): string {
    return FEE_TYPES[type]?.hint ?? '';
  }
}

/** Scheme fee types: every one is charged to the bank by the scheme, never to the cardholder. */
const FEE_TYPES: Record<string, { label: string; hint: string }> = {
  ASSESSMENT: { label: 'Assessment', hint: 'Every transaction, as a percentage of the amount.' },
  NETWORK: { label: 'Network', hint: 'Every transaction, a fixed processing fee.' },
  CROSS_BORDER: {
    label: 'Cross-border',
    hint: "When the merchant's acquirer is in another country than the card's. Not charged when the country is unknown.",
  },
  INTERNATIONAL_SERVICE: {
    label: 'Currency conversion',
    hint: "When the transaction currency is different from the card's currency.",
  },
};
