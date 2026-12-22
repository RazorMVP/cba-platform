import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { ApiService } from '../../../core/api/api.service';
import { PageResponse } from '../../../core/models/api-response.model';
import { tillError } from '../teller/teller.service';

export interface Account {
  id: string;
  accountNumber: string;
  customerId: string;
  customerName?: string;
  accountType: 'SAVINGS' | 'CHECKING' | 'FIXED_DEPOSIT' | 'RECURRING_DEPOSIT';
  status: 'SUBMITTED' | 'APPROVED' | 'ACTIVE' | 'FROZEN' | 'DORMANT' | 'REJECTED' | 'CLOSED';
  balance: number;
  availableBalance?: number;
  onHoldAmount?: number;
  currencyCode: string;
  productId: string;
  productName?: string;
  openedDate: string;
  lastTransactionDate?: string;
  updatedAt?: string;
  allowOverdraft?: boolean;
  overdraftLimit?: number;
  minimumBalance?: number;
  /** ISO date string; null when the product has no lock-in period. */
  lockinExpiryDate?: string;
  /** A term deposit's current term (GL PR 3a); null for every other account. */
  term?: AccountTerm | null;
  /** Savings interest owed and not yet credited (deposit open items W); null on a term deposit. */
  savingsInterest?: SavingsInterest | null;
}

export type InterestPostingPeriod = 'MONTHLY' | 'QUARTERLY' | 'BIANNUAL' | 'ANNUAL';

/**
 * Savings interest accrues every night and is owed (GL 2003); it is credited to the balance, net of withholding tax,
 * at the end of the product's posting period ({@link nextPostingDate}) or on Post Interest.
 */
export interface SavingsInterest {
  /** 4 decimals: the part below a minor unit waits for the next credit. */
  interestAccrued: number;
  interestAccruedThrough?: string | null;
  postingPeriod: InterestPostingPeriod;
  nextPostingDate: string;
}

export interface AccountHold {
  id: string;
  accountId: string;
  amount: number;
  reason: string;
  referenceNumber?: string;
  status: 'ACTIVE' | 'RELEASED' | 'EXPIRED';
  expiryDate?: string;
  releasedAt?: string;
  releasedBy?: string;
  createdAt: string;
  createdBy?: string;
}

export interface AccountHoldRequest {
  amount: number;
  reason: string;
  expiryDate?: string;
}

export interface Transaction {
  id: string;
  accountId: string;
  transactionType: string;
  amount: number;
  runningBalance: number;
  referenceNumber?: string;
  description?: string;
  transactionDate: string;
}

export interface AccountCreateRequest {
  customerId: string;
  productId: string;
  accountType: Account['accountType'];
  currencyCode?: string;
  /** FIXED_DEPOSIT only (GL PR 3a): principal, term and what happens at maturity. */
  depositAmount?: number;
  depositPeriod?: number;
  depositPeriodType?: TermUnit;
  maturityInstruction?: MaturityInstruction;
  maturityTargetAccountId?: string;
  /** RECURRING_DEPOSIT only (GL PR 3e): the amount due each period, instead of depositAmount. */
  instalmentAmount?: number;
  /** FIXED_DEPOSIT only (deposit open items P): sent only for a periodic payout; left out = at maturity. */
  interestPayout?: InterestPayout;
  interestPayoutAccountId?: string;
}

/** When a term deposit's interest is paid (deposit open items P): at maturity, or monthly / quarterly to an account. */
export type InterestPayout = 'AT_MATURITY' | 'MONTHLY' | 'QUARTERLY';

export type TermUnit = 'DAYS' | 'WEEKS' | 'MONTHS' | 'YEARS';
export type MaturityInstruction =
  'HOLD' | 'TRANSFER_TO_SAVINGS' | 'RENEW_PRINCIPAL' | 'RENEW_PRINCIPAL_AND_INTEREST';

/** Backend `AccountResponse.Term`. `interestAccrued` is owed, not yet paid. */
export interface AccountTerm {
  status: 'PENDING' | 'ACTIVE' | 'MATURED' | 'PRE_CLOSED' | 'RENEWED';
  principal: number;
  bookedRate: number;
  depositPeriod: number;
  depositPeriodType: TermUnit;
  startDate: string | null;
  maturityDate: string | null;
  maturityInstruction: MaturityInstruction;
  maturityTargetAccountId: string | null;
  interestAccrued: number;
  interestAccruedThrough: string | null;
  renewalCount: number;
  /** When the term ended (maturity or pre-closure); null while it runs (3c). */
  closedOn?: string | null;
  /** The rate the interest was paid at: booked at maturity, the penal rate on pre-closure (3c). */
  paidRate?: number | null;
  // Recurring deposits (GL PR 3e); null for a fixed deposit. `principal` is what has been paid in.
  instalmentAmount?: number | null;
  recurringFrequency?: number | null;
  recurringFrequencyType?: TermUnit | null;
  instalmentsTotal?: number | null;
  instalmentsPaid?: number | null;
  /** Due dates passed without the instalment fully paid — derived on every read, never stored. */
  instalmentsMissed?: number | null;
  amountOverdue?: number | null;
  /** The first instalment due today or later that isn't fully paid. */
  nextDueDate?: string | null;
  totalPaidIn?: number | null;
  // Interest payout (deposit open items P). `interestAccrued − interestPaid` is still owed.
  interestPayout?: InterestPayout;
  interestPayoutAccountId?: string | null;
  /** Gross interest already paid out to the payout account. */
  interestPaid?: number;
  /** The last payout date handled; null before the first. */
  interestPaidThrough?: string | null;
  /** The next payout date; null when the rest is paid at maturity. */
  nextInterestPayoutDate?: string | null;
}

/** Interest owed and not yet paid: accrued less what periodic payouts already paid out (deposit open items P). */
export function interestOwed(term: AccountTerm): number {
  return term.interestAccrued - (term.interestPaid ?? 0);
}

export type InstalmentStatus = 'PAID' | 'PARTLY_PAID' | 'MISSED' | 'DUE' | 'UPCOMING';

export interface Instalment {
  number: number;
  dueDate: string;
  amount: number;
  paid: number;
  status: InstalmentStatus;
}

/** `GET /accounts/{id}/term/schedule` (GL PR 3e): a recurring deposit's instalments, derived from the total paid in. */
export interface InstalmentSchedule {
  instalmentAmount: number;
  recurringFrequency: number;
  recurringFrequencyType: TermUnit;
  instalmentsTotal: number;
  instalmentsPaid: number;
  instalmentsMissed: number;
  amountOverdue: number;
  nextDueDate: string | null;
  totalPaidIn: number;
  remaining: number;
  instalments: Instalment[];
}

/** `?command=payInstalment` (GL PR 3e): exactly one source; amount defaults to one instalment. */
export interface PayInstalmentRequest {
  amount?: number;
  fundingAccountId?: string;
  tellerSessionId?: string;
}

/** `?command=activate` of a term deposit: exactly one funding source (GL PR 3a, D5a). */
export interface ActivateTermRequest {
  fundingAccountId?: string;
  tellerSessionId?: string;
}

/** `PUT /accounts/{id}/term/maturity-instruction` (GL PR 3b). */
export interface MaturityInstructionRequest {
  maturityInstruction: MaturityInstruction;
  maturityTargetAccountId?: string;
  /** Deposit open items P: sent only when the payout changes; left out, it stays as it is. */
  interestPayout?: InterestPayout;
  interestPayoutAccountId?: string;
}

/** `GET /accounts/{id}/term/preclosure-quote` (GL PR 3c): what closing early on `date` pays. */
export interface PreclosureQuote {
  date: string;
  daysHeld: number;
  principal: number;
  bookedRate: number;
  penalRate: number;
  interestAtBookedRate: number;
  interestPaid: number;
  reversal: number;
  withholdingTax: number;
  payout: number;
  /** Deposit open items P: penal interest already paid out monthly or quarterly. */
  interestAlreadyPaid?: number;
  /** Paid out above the penal amount, taken back from the deposit. */
  interestRecovered?: number;
  /** The withholding tax taken on the recovered interest, given back. */
  withholdingTaxRefunded?: number;
}

/** `?command=prematureClose` (GL PR 3c). Without a target the money stays in the deposit. */
export interface PrecloseRequest {
  reason: string;
  targetAccountId?: string;
}

/**
 * Plain words for a term deposit's refusals (GL PR 3a–3c), the till's (T.2) for cash funding, else the server's
 * message, else the fallback.
 */
export function termError(err: unknown, fallback: string): string {
  const e = (err as { error?: { errors?: { code?: string; message?: string }[] } })?.error
    ?.errors?.[0];
  switch (e?.code) {
    case 'RATE_NOT_AVAILABLE':
      return "The product's rate chart has no rate for this amount and term. Choose another amount or term.";
    case 'FUNDING_REQUIRED':
      return "Choose where the money comes from: one of the customer's accounts, or cash at your till.";
    case 'FUNDING_ACCOUNT_NOT_OWN':
      return "The principal can only come from the customer's own account.";
    case 'CURRENCY_MISMATCH':
      return 'That account or till is in another currency than the deposit.';
    case 'INSUFFICIENT_AVAILABLE_BALANCE':
    case 'INSUFFICIENT_BALANCE':
    case 'INSUFFICIENT_FUNDS':
      return "There isn't enough money in that account.";
    case 'MATURITY_TARGET_REQUIRED':
      return 'Choose the account the money goes to at maturity.';
    case 'INVALID_MATURITY_TARGET':
      return "The payout account must be another account of the same customer, in the deposit's currency, that isn't a term deposit.";
    case 'MATURITY_TARGET_NOT_ACTIVE':
      return 'The payout account is not active.';
    case 'MATURITY_INSTRUCTION_LOCKED':
      return 'The deposit matures today or has matured: its instruction can no longer be changed.';
    case 'TERM_NOT_RUNNING':
      return 'This deposit has no running term (it has matured or been closed).';
    case 'TERM_MATURED':
      return 'The deposit has reached its maturity date: it matures at the close of business instead.';
    case 'ACCOUNT_NOT_ACTIVE':
      return 'The deposit is not active (frozen or dormant). Lift the freeze first.';
    case 'ACCOUNT_IN_LOCKIN_PERIOD':
      return "The product's lock-in period is still running.";
    case 'ACCOUNT_HAS_ACTIVE_HOLDS':
      return 'A hold (lien) is on the deposit. Release it first.';
    case 'REASON_REQUIRED':
      return 'Give a reason.';
    case 'PRECLOSURE_DATE_INVALID':
      return 'Choose a date within the term, before maturity.';
    case 'EXCEEDS_SCHEDULE':
      return 'That is more than the deposit still expects under its schedule.';
    case 'MATURITY_INSTRUCTION_NOT_ALLOWED':
      return 'A recurring deposit is kept or paid out at maturity; it is not renewed.';
    case 'INVALID_AMOUNT':
      return 'Enter an amount above zero.';
    case 'PAYOUT_NOT_ALLOWED':
      return "The product doesn't pay interest that often. A recurring deposit pays its interest at maturity.";
    case 'PAYOUT_ACCOUNT_REQUIRED':
      return 'Choose the account the interest is paid to.';
    case 'INVALID_PAYOUT_ACCOUNT':
      return "Interest is paid to another account of the same customer, in the deposit's currency, that isn't a term deposit.";
    default:
      return tillError(err, fallback);
  }
}

@Injectable({ providedIn: 'root' })
export class AccountService {
  private readonly api = inject(ApiService);

  /** Every account, or one customer's, optionally of one type (`GET /accounts`; cont. 96). */
  list(
    page = 0,
    size = 20,
    customerId?: string,
    accountType?: Account['accountType'],
  ): Observable<PageResponse<Account>> {
    const params: Record<string, string> = {};
    if (customerId) params['customerId'] = customerId;
    if (accountType) params['accountType'] = accountType;
    return this.api.getPage<Account>('/accounts', page, size, params);
  }

  get(id: string): Observable<Account> {
    return this.api.get<Account>(`/accounts/${id}`);
  }

  create(body: AccountCreateRequest): Observable<Account> {
    return this.api.post<Account>('/accounts', body);
  }

  approve(id: string): Observable<Account> {
    return this.api.post<Account>(`/accounts/${id}?command=approve`, {});
  }

  /** A term deposit is activated with its funding (GL PR 3a); other accounts send an empty body. */
  activate(id: string, funding?: ActivateTermRequest): Observable<Account> {
    return this.api.post<Account>(`/accounts/${id}?command=activate`, funding ?? {});
  }

  changeMaturityInstruction(id: string, body: MaturityInstructionRequest): Observable<Account> {
    return this.api.put<Account>(`/accounts/${id}/term/maturity-instruction`, body);
  }

  preclosureQuote(id: string, date?: string): Observable<PreclosureQuote> {
    return this.api.get<PreclosureQuote>(
      `/accounts/${id}/term/preclosure-quote`,
      date ? { date } : undefined,
    );
  }

  prematureClose(id: string, body: PrecloseRequest): Observable<Account> {
    return this.api.post<Account>(`/accounts/${id}?command=prematureClose`, body);
  }

  /** A recurring deposit's instalments (GL PR 3e). */
  instalmentSchedule(id: string): Observable<InstalmentSchedule> {
    return this.api.get<InstalmentSchedule>(`/accounts/${id}/term/schedule`);
  }

  /** Pays into a recurring deposit from the customer's own account or a till (GL PR 3e). */
  payInstalment(id: string, body: PayInstalmentRequest): Observable<Account> {
    return this.api.post<Account>(`/accounts/${id}?command=payInstalment`, body);
  }

  reject(id: string): Observable<Account> {
    return this.api.post<Account>(`/accounts/${id}?command=reject`, {});
  }

  freeze(id: string): Observable<Account> {
    return this.api.putParams<Account>(`/accounts/${id}/status`, { status: 'FROZEN' });
  }

  unfreeze(id: string): Observable<Account> {
    return this.api.putParams<Account>(`/accounts/${id}/status`, { status: 'ACTIVE' });
  }

  close(id: string): Observable<Account> {
    return this.api.putParams<Account>(`/accounts/${id}/status`, { status: 'CLOSED' });
  }

  getTransactions(
    id: string,
    page = 0,
    size = 20,
    transactionType?: string,
  ): Observable<PageResponse<Transaction>> {
    const params: Record<string, string> = {};
    if (transactionType) params['transactionType'] = transactionType;
    return this.api.getPage<Transaction>(`/accounts/${id}/transactions`, page, size, params);
  }

  deposit(id: string, amount: number, description?: string): Observable<Transaction> {
    const params: Record<string, string> = { amount: String(amount) };
    if (description) params['description'] = description;
    return this.api.postParams<Transaction>(`/accounts/${id}/deposit`, params);
  }

  withdraw(id: string, amount: number, description?: string): Observable<Transaction> {
    const params: Record<string, string> = { amount: String(amount) };
    if (description) params['description'] = description;
    return this.api.postParams<Transaction>(`/accounts/${id}/withdraw`, params);
  }

  reactivate(id: string): Observable<Account> {
    return this.api.post<Account>(`/accounts/${id}?command=reactivate`, {});
  }

  postInterest(id: string): Observable<Account> {
    return this.api.post<Account>(`/accounts/${id}?command=postInterest`, {});
  }

  calculateInterest(id: string): Observable<InterestCalculation> {
    return this.api.get<InterestCalculation>(`/accounts/${id}/interest/calculate`);
  }

  getHolds(id: string): Observable<AccountHold[]> {
    return this.api.get<AccountHold[]>(`/accounts/${id}/holds`);
  }

  placeHold(id: string, req: AccountHoldRequest): Observable<AccountHold> {
    return this.api.post<AccountHold>(`/accounts/${id}/holds`, req);
  }

  releaseHold(accountId: string, holdId: string): Observable<AccountHold> {
    return this.api.delete<AccountHold>(`/accounts/${accountId}/holds/${holdId}`);
  }

  getStatement(id: string, from: string, to: string): Observable<Record<string, unknown>> {
    return this.api.get<Record<string, unknown>>(`/accounts/${id}/statement`, { from, to });
  }

  getTemplate(id: string): Observable<Record<string, unknown>> {
    return this.api.get<Record<string, unknown>>(`/accounts/${id}/template`);
  }

  getOpenAccountTemplate(): Observable<OpenAccountTemplate> {
    return this.api.get<OpenAccountTemplate>('/accounts/template');
  }
}

export interface DepositProductSummary {
  id: string;
  name: string;
  /** The product's account type (SAVINGS, CHECKING, FIXED_DEPOSIT, RECURRING_DEPOSIT). */
  accountType?: string;
  interestRate: number;
  minimumBalance: number;
  currencyCode: string;
}

export interface OpenAccountTemplate {
  depositProducts: DepositProductSummary[];
  accountTypes: Account['accountType'][];
}

/** What Post Interest would credit now (deposit open items W). */
export interface InterestCalculation {
  accountId: string;
  accountNumber: string;
  currencyCode?: string;
  currentBalance: number;
  annualInterestRate: number;
  /** One night on today's balance — kept by the backend for older clients. */
  projectedDailyInterest: number;
  interestAccrued: number;
  interestAccruedThrough?: string | null;
  /** Whole minor units, rounded down: what Post Interest credits. */
  creditableInterest: number;
  withholdingTax: number;
  netInterest: number;
  postingPeriod: InterestPostingPeriod;
  nextPostingDate: string;
}

/** The plain-words name of a posting period, e.g. "month". */
export const POSTING_PERIOD_NAMES: Record<InterestPostingPeriod, string> = {
  MONTHLY: 'month',
  QUARTERLY: 'quarter',
  BIANNUAL: 'half-year',
  ANNUAL: 'year',
};

/** A refusal to credit interest or close an account, in plain words (deposit open items W). */
export function interestError(err: unknown, fallback: string): string {
  const e = (err as { error?: { errors?: { code?: string; message?: string }[] } })?.error
    ?.errors?.[0];
  switch (e?.code) {
    case 'NO_INTEREST_DUE':
      return 'Nothing to credit yet: less than one minor unit of interest has accrued since the last credit.';
    case 'ACCOUNT_INTEREST_NOT_CREDITED':
      return 'Interest is still owed on this account. Post the interest and pay it out, then close the account.';
    case 'ACCOUNT_NOT_ZERO_BALANCE':
      return 'The balance must be zero before the account can be closed.';
    case 'ACCOUNT_HAS_ACTIVE_HOLDS':
      return 'A hold is on the account. Release it first.';
    case 'ACCOUNT_NOT_ACTIVE':
      return 'The account is not active.';
    default:
      return fallback;
  }
}
