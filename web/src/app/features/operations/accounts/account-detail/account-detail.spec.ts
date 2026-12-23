import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router, provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { of, throwError } from 'rxjs';
import { AccountDetailComponent } from './account-detail';
import {
  AccountService,
  Account,
  AccountTerm,
  Transaction,
  AccountHold,
  InterestCalculation,
  OpenAccountTemplate,
  InstalmentSchedule,
  PreclosureQuote,
  termError,
} from '../account.service';
import { CustomerService } from '../../customers/customer.service';
import { ProductService } from '../../../products/product.service';
import { TellerService } from '../../teller/teller.service';
import { environment } from '../../../../../environments/environment';

type AccSvc = Record<
  | 'get'
  | 'getOpenAccountTemplate'
  | 'create'
  | 'approve'
  | 'activate'
  | 'reject'
  | 'freeze'
  | 'unfreeze'
  | 'close'
  | 'getTransactions'
  | 'deposit'
  | 'withdraw'
  | 'reactivate'
  | 'postInterest'
  | 'calculateInterest'
  | 'getHolds'
  | 'placeHold'
  | 'releaseHold'
  | 'getStatement'
  | 'list'
  | 'changeMaturityInstruction'
  | 'preclosureQuote'
  | 'prematureClose'
  | 'instalmentSchedule'
  | 'payInstalment',
  ReturnType<typeof vi.fn>
>;
type CustSvc = Record<'getImageMeta' | 'uploadImage' | 'get', ReturnType<typeof vi.fn>>;

function account(over: Partial<Account> = {}): Account {
  return {
    id: 'acc-1',
    accountNumber: '001-SAV-0001',
    customerId: 'cust-1',
    customerName: 'Jane Doe',
    accountType: 'SAVINGS',
    status: 'ACTIVE',
    balance: 5000,
    currencyCode: 'USD',
    productId: 'p1',
    productName: 'Savings',
    openedDate: '2026-01-01',
    ...over,
  };
}
function term(over: Partial<AccountTerm> = {}): AccountTerm {
  return {
    status: 'ACTIVE',
    principal: 5000,
    bookedRate: 5,
    depositPeriod: 12,
    depositPeriodType: 'MONTHS',
    startDate: '2026-06-21',
    maturityDate: '2999-06-21',
    maturityInstruction: 'HOLD',
    maturityTargetAccountId: null,
    interestAccrued: 125.3425,
    interestAccruedThrough: '2026-12-21',
    renewalCount: 0,
    closedOn: null,
    paidRate: null,
    ...over,
  };
}
function termDeposit(over: Partial<Account> = {}, termOver: Partial<AccountTerm> = {}): Account {
  return account({
    id: 'fd-1',
    accountNumber: '001-FXD-0001',
    accountType: 'FIXED_DEPOSIT',
    term: term(termOver),
    ...over,
  });
}
/** 12 monthly instalments of 50; two paid, one missed (GL PR 3e). */
function recurringDeposit(
  over: Partial<Account> = {},
  termOver: Partial<AccountTerm> = {},
): Account {
  return account({
    id: 'rd-1',
    accountNumber: '001-RCD-0001',
    accountType: 'RECURRING_DEPOSIT',
    balance: 100,
    term: term({
      principal: 100,
      instalmentAmount: 50,
      recurringFrequency: 1,
      recurringFrequencyType: 'MONTHS',
      instalmentsTotal: 12,
      instalmentsPaid: 2,
      instalmentsMissed: 1,
      amountOverdue: 50,
      nextDueDate: '2026-12-21',
      totalPaidIn: 100,
      ...termOver,
    }),
    ...over,
  });
}
const schedule: InstalmentSchedule = {
  instalmentAmount: 50,
  recurringFrequency: 1,
  recurringFrequencyType: 'MONTHS',
  instalmentsTotal: 3,
  instalmentsPaid: 1,
  instalmentsMissed: 1,
  amountOverdue: 50,
  nextDueDate: '2026-12-21',
  totalPaidIn: 50,
  remaining: 100,
  instalments: [
    { number: 1, dueDate: '2026-10-21', amount: 50, paid: 50, status: 'PAID' },
    { number: 2, dueDate: '2026-11-21', amount: 50, paid: 0, status: 'MISSED' },
    { number: 3, dueDate: '2026-12-21', amount: 50, paid: 0, status: 'DUE' },
  ],
};
const quote: PreclosureQuote = {
  date: '2026-12-21',
  daysHeld: 183,
  principal: 5000,
  bookedRate: 5,
  penalRate: 3,
  interestAtBookedRate: 125.3425,
  interestPaid: 75.2055,
  reversal: 50.137,
  withholdingTax: 7.52,
  payout: 5067.6855,
};
function txn(over: Partial<Transaction> = {}): Transaction {
  return {
    id: 'tx-1',
    accountId: 'acc-1',
    transactionType: 'DEPOSIT',
    amount: 100,
    runningBalance: 5100,
    transactionDate: '2026-06-01',
    ...over,
  };
}
function hold(over: Partial<AccountHold> = {}): AccountHold {
  return {
    id: 'h1',
    accountId: 'acc-1',
    amount: 200,
    reason: 'pending cheque',
    status: 'ACTIVE',
    createdAt: '2026-06-01',
    ...over,
  };
}
const interestCalc: InterestCalculation = {
  accountId: 'acc-1',
  accountNumber: '001-SAV-0001',
  currentBalance: 5000,
  annualInterestRate: 4,
  projectedDailyInterest: 0.55,
  interestAccrued: 12.3456,
  interestAccruedThrough: '2026-12-20',
  creditableInterest: 12.34,
  withholdingTax: 1.23,
  netInterest: 11.11,
  postingPeriod: 'MONTHLY',
  nextPostingDate: '2026-12-31',
};
const template: OpenAccountTemplate = {
  depositProducts: [
    { id: 'p1', name: 'Savings', interestRate: 4, minimumBalance: 100, currencyCode: 'USD' },
  ],
  accountTypes: ['SAVINGS', 'CHECKING'],
};

function page<T>(content: T[], total = content.length) {
  return of({ content, totalElements: total, totalPages: 1, size: 20, number: 0 });
}

describe('AccountDetailComponent', () => {
  let svc: AccSvc;
  let custSvc: CustSvc;
  let productSvc: Record<'getDepositProduct' | 'quoteRate', ReturnType<typeof vi.fn>>;
  let tellerSvc: Record<'list' | 'getSessions', ReturnType<typeof vi.fn>>;

  beforeEach(() => {
    svc = {
      get: vi.fn().mockReturnValue(of(account())),
      getOpenAccountTemplate: vi.fn().mockReturnValue(of(template)),
      create: vi.fn().mockReturnValue(of(account({ id: 'acc-new' }))),
      approve: vi.fn().mockReturnValue(of(account({ status: 'APPROVED' }))),
      activate: vi.fn().mockReturnValue(of(account({ status: 'ACTIVE' }))),
      reject: vi.fn().mockReturnValue(of(account({ status: 'REJECTED' }))),
      freeze: vi.fn().mockReturnValue(of(account({ status: 'FROZEN' }))),
      unfreeze: vi.fn().mockReturnValue(of(account({ status: 'ACTIVE' }))),
      close: vi.fn().mockReturnValue(of(account({ status: 'CLOSED' }))),
      getTransactions: vi.fn().mockReturnValue(page([txn()])),
      deposit: vi.fn().mockReturnValue(of(txn())),
      withdraw: vi.fn().mockReturnValue(of(txn({ transactionType: 'WITHDRAWAL' }))),
      reactivate: vi.fn().mockReturnValue(of(account({ status: 'ACTIVE' }))),
      postInterest: vi.fn().mockReturnValue(of(account({ balance: 5100 }))),
      calculateInterest: vi.fn().mockReturnValue(of(interestCalc)),
      getHolds: vi.fn().mockReturnValue(of([hold()])),
      placeHold: vi.fn().mockReturnValue(of(hold({ id: 'h2' }))),
      releaseHold: vi.fn().mockReturnValue(of(hold({ status: 'RELEASED' }))),
      getStatement: vi.fn().mockReturnValue(of({ openingBalance: 0 })),
      list: vi
        .fn()
        .mockReturnValue(
          page([
            account({ id: 'sav-1', accountNumber: '001-SAV-0001' }),
            account({ id: 'sav-ngn', accountNumber: '001-SAV-0002', currencyCode: 'NGN' }),
            account({ id: 'sav-frozen', accountNumber: '001-SAV-0003', status: 'FROZEN' }),
            termDeposit({ id: 'fd-other' }),
          ]),
        ),
      changeMaturityInstruction: vi.fn().mockReturnValue(of(termDeposit())),
      preclosureQuote: vi.fn().mockReturnValue(of(quote)),
      prematureClose: vi
        .fn()
        .mockReturnValue(of(termDeposit({ balance: 5067.6855 }, { status: 'PRE_CLOSED' }))),
      instalmentSchedule: vi.fn().mockReturnValue(of(schedule)),
      payInstalment: vi
        .fn()
        .mockReturnValue(
          of(
            recurringDeposit(
              { balance: 150 },
              { instalmentsPaid: 3, instalmentsMissed: 0, amountOverdue: 0, totalPaidIn: 150 },
            ),
          ),
        ),
    };
    productSvc = {
      getDepositProduct: vi
        .fn()
        .mockReturnValue(of({ id: 'fd-p', accountType: 'FIXED_DEPOSIT', minDepositTerm: 12 })),
      quoteRate: vi
        .fn()
        .mockReturnValue(
          of({
            rate: 12,
            source: 'PRODUCT',
            rateChartId: null,
            rateChartName: null,
            bandAmount: 5000,
            date: '2026-12-22',
          }),
        ),
    };
    tellerSvc = {
      list: vi.fn().mockReturnValue(
        of([
          { id: 't1', name: 'Main till', status: 'ACTIVE' },
          { id: 't2', name: 'Old', status: 'CLOSED' },
        ]),
      ),
      getSessions: vi.fn().mockReturnValue(
        of([
          { id: 's-open', status: 'OPEN', currencyCode: 'USD', sessionDate: '2026-12-21' },
          { id: 's-ngn', status: 'OPEN', currencyCode: 'NGN', sessionDate: '2026-12-21' },
          { id: 's-closed', status: 'CLOSED', currencyCode: 'USD', sessionDate: '2026-12-20' },
        ]),
      ),
    };
    custSvc = {
      getImageMeta: vi.fn().mockReturnValue(of({ hasImage: true })),
      get: vi.fn().mockReturnValue(of({ id: 'cust-1', externalId: 'CUST-000101' })),
      uploadImage: vi.fn().mockReturnValue(of({ hasImage: true })),
    };
    configure('acc-1');
  });

  function configure(routeId: string) {
    TestBed.configureTestingModule({
      imports: [AccountDetailComponent],
      providers: [
        provideRouter([]),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AccountService, useValue: svc },
        { provide: CustomerService, useValue: custSvc },
        { provide: ProductService, useValue: productSvc },
        { provide: TellerService, useValue: tellerSvc },
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => routeId } } } },
      ],
    });
  }

  function make() {
    const fixture = TestBed.createComponent(AccountDetailComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('loads the account from the route id on init and renders the overview', () => {
    const c = make();
    expect(svc.get).toHaveBeenCalledWith('acc-1');
    expect(c.account?.id).toBe('acc-1');
    expect(c.loading).toBe(false);
    expect(c.activeTab).toBe('overview');
  });

  it('marks the selected tab for assistive technology (aria-pressed, restyle 3b-1)', () => {
    const fixture = TestBed.createComponent(AccountDetailComponent);
    fixture.detectChanges();
    const tabs = (): HTMLButtonElement[] =>
      Array.from(fixture.nativeElement.querySelectorAll('.tab-bar .tab-item'));
    expect(tabs().map((t) => t.getAttribute('aria-pressed'))[0]).toBe('true');
    expect(tabs().slice(1).every((t) => t.getAttribute('aria-pressed') === 'false')).toBe(true);
    fixture.componentInstance.setTab('holds');
    fixture.detectChanges();
    const holds = tabs().find((t) => t.textContent?.includes('Holds'));
    expect(holds?.getAttribute('aria-pressed')).toBe('true');
    expect(tabs()[0].getAttribute('aria-pressed')).toBe('false');
  });

  it('the QR tab calls /accounts/{id}/qr under apiBaseUrl (it already ends in /api/v1)', () => {
    const c = make();
    const http = TestBed.inject(HttpTestingController);
    c.setTab('qr');
    const req = http.expectOne(`${environment.apiBaseUrl}/accounts/acc-1/qr`);
    expect(req.request.method).toBe('GET');
    req.flush({ data: { tokenId: 't1' } });
    expect(c.qrData).toEqual({ tokenId: 't1' });
    expect(environment.apiBaseUrl.endsWith('/api/v1')).toBe(true);
    http.verify();
  });

  it('sets an error when the account is not found', () => {
    svc.get.mockReturnValue(throwError(() => new Error('404')));
    const c = make();
    expect(c.account).toBeNull();
    expect(c.error).toBe('Account not found.');
    expect(c.loading).toBe(false);
  });

  it('loads the open-account template in creation mode', () => {
    TestBed.resetTestingModule();
    configure('new');
    const c = make();
    expect(svc.get).not.toHaveBeenCalled();
    expect(svc.getOpenAccountTemplate).toHaveBeenCalled();
    expect(c.isNew).toBe(true);
    expect(c.templateProducts).toHaveLength(1);
    expect(c.templateAccountTypes).toEqual(['SAVINGS', 'CHECKING']);
  });

  describe('tab navigation lazy-loads tab data once', () => {
    it('transactions tab loads paged transactions', () => {
      const c = make();
      c.setTab('transactions');
      expect(svc.getTransactions).toHaveBeenCalledWith('acc-1', 0, 20);
      expect(c.txns).toHaveLength(1);
      expect(c.txnLoaded).toBe(true);
      c.setTab('overview');
      c.setTab('transactions');
      expect(svc.getTransactions).toHaveBeenCalledTimes(1);
    });

    it('interest tab filters by INTEREST_CREDIT', () => {
      const c = make();
      c.setTab('interest');
      expect(svc.getTransactions).toHaveBeenCalledWith('acc-1', 0, 20, 'INTEREST_CREDIT');
      expect(c.intLoaded).toBe(true);
    });

    it('holds tab loads holds', () => {
      const c = make();
      c.setTab('holds');
      expect(svc.getHolds).toHaveBeenCalledWith('acc-1');
      expect(c.holds).toHaveLength(1);
      expect(c.holdsLoaded).toBe(true);
    });
  });

  describe('teller actions', () => {
    it('doTellerAction deposits when the deposit modal is active', () => {
      const c = make();
      c.openModal('deposit');
      c.tellerAmount = 100;
      c.tellerDescription = 'cash';
      c.doTellerAction();
      expect(svc.deposit).toHaveBeenCalledWith('acc-1', 100, 'cash');
      expect(c.activeModal).toBeNull();
    });

    it('doTellerAction withdraws when the withdraw modal is active', () => {
      const c = make();
      c.openModal('withdraw');
      c.tellerAmount = 50;
      c.doTellerAction();
      expect(svc.withdraw).toHaveBeenCalledWith('acc-1', 50, undefined);
    });

    it('doTellerAction is a no-op for a non-positive amount', () => {
      const c = make();
      c.openModal('deposit');
      c.tellerAmount = 0;
      c.doTellerAction();
      expect(svc.deposit).not.toHaveBeenCalled();
    });
  });

  describe('status actions', () => {
    it('doFreeze freezes the account', () => {
      const c = make();
      c.doFreeze();
      expect(svc.freeze).toHaveBeenCalledWith('acc-1');
      expect(c.account?.status).toBe('FROZEN');
      expect(c.activeModal).toBeNull();
    });

    it('doClose navigates back on success', () => {
      const c = make();
      const router = TestBed.inject(Router);
      const navSpy = vi.spyOn(router, 'navigate').mockResolvedValue(true);
      c.doClose();
      expect(svc.close).toHaveBeenCalledWith('acc-1');
      expect(navSpy).toHaveBeenCalled();
    });

    it('doClose says interest is still owed when the backend refuses for it (deposit open items W)', () => {
      svc.close.mockReturnValue(
        throwError(() => ({
          error: { errors: [{ code: 'ACCOUNT_INTEREST_NOT_CREDITED', message: 'x' }] },
        })),
      );
      const c = make();
      c.doClose();
      expect(c.modalError).toContain('Post the interest and pay it out');
    });

    it('doClose surfaces an error on failure', () => {
      svc.close.mockReturnValue(throwError(() => new Error('balance')));
      const c = make();
      c.doClose();
      expect(c.modalError).toContain('Close failed');
      expect(c.modalWorking).toBe(false);
    });
  });

  describe('holds', () => {
    it('doPlaceHold posts a valid hold and reloads', () => {
      const c = make();
      c.holdForm = { amount: 200, reason: 'cheque' };
      c.doPlaceHold();
      expect(svc.placeHold).toHaveBeenCalledWith('acc-1', { amount: 200, reason: 'cheque' });
      expect(svc.getHolds).toHaveBeenCalled();
      expect(c.activeModal).toBeNull();
    });

    it('doPlaceHold is a no-op for an invalid form', () => {
      const c = make();
      c.holdForm = { amount: 0, reason: '' };
      c.doPlaceHold();
      expect(svc.placeHold).not.toHaveBeenCalled();
    });

    it('doReleaseHold releases the selected hold', () => {
      const c = make();
      c.holdToRelease = hold();
      c.doReleaseHold();
      expect(svc.releaseHold).toHaveBeenCalledWith('acc-1', 'h1');
      expect(c.holdToRelease).toBeNull();
    });
  });

  describe('Customer card', () => {
    it("shows the holder's customer number, not the name, as the number", () => {
      const c = make();
      expect(custSvc.get).toHaveBeenCalledWith(c.account!.customerId);
      expect(c.customerNumber).toBe('CUST-000101');
    });

    it('shows no number when the customer cannot be read', () => {
      custSvc.get.mockReturnValue(throwError(() => new Error('403')));
      const c = make();
      expect(c.customerNumber).toBeNull();
    });
  });

  describe('interest', () => {
    it('openPostInterestModal fetches a preview', () => {
      const c = make();
      c.openPostInterestModal();
      expect(svc.calculateInterest).toHaveBeenCalledWith('acc-1');
      expect(c.activeModal).toBe('postInterest');
      expect(c.interestPreview?.creditableInterest).toBe(12.34);
    });

    it('names the posting period in plain words', () => {
      const c = make();
      c.account = account({
        savingsInterest: {
          interestAccrued: 1,
          postingPeriod: 'QUARTERLY',
          nextPostingDate: '2026-12-31',
        },
      });
      expect(c.postingPeriodName).toBe('quarter');
    });

    it('doPostInterest explains NO_INTEREST_DUE in plain words', () => {
      svc.postInterest.mockReturnValue(
        throwError(() => ({ error: { errors: [{ code: 'NO_INTEREST_DUE' }] } })),
      );
      const c = make();
      c.doPostInterest();
      expect(c.modalError).toContain('Nothing to credit yet');
      expect(c.modalWorking).toBe(false);
    });

    it('doPostInterest posts interest and invalidates the interest cache', () => {
      const c = make();
      c.intLoaded = true;
      c.doPostInterest();
      expect(svc.postInterest).toHaveBeenCalledWith('acc-1');
      expect(c.account?.balance).toBe(5100);
      expect(c.activeModal).toBeNull();
    });
  });

  describe('helpers', () => {
    let c: AccountDetailComponent;
    beforeEach(() => {
      c = make();
    });

    it('statusVariant maps account statuses', () => {
      expect(c.statusVariant('ACTIVE')).toBe('success');
      expect(c.statusVariant('APPROVED')).toBe('info');
      expect(c.statusVariant('SUBMITTED')).toBe('warning');
      expect(c.statusVariant('FROZEN')).toBe('error');
      expect(c.statusVariant('REJECTED')).toBe('error');
      expect(c.statusVariant('CLOSED')).toBe('neutral');
    });

    it('holdStatusVariant maps hold statuses', () => {
      expect(c.holdStatusVariant('ACTIVE')).toBe('warning');
      expect(c.holdStatusVariant('RELEASED')).toBe('success');
      expect(c.holdStatusVariant('EXPIRED')).toBe('neutral');
    });

    it('isCredit / txnSign / txnClass reflect the transaction direction', () => {
      const credit = txn({ transactionType: 'DEPOSIT' });
      const debit = txn({ transactionType: 'WITHDRAWAL' });
      expect(c.isCredit(credit)).toBe(true);
      expect(c.isCredit(debit)).toBe(false);
      expect(c.txnSign(credit)).toBe('+');
      expect(c.txnSign(debit)).toBe('−');
      expect(c.txnClass(credit)).toBe('amount--credit');
      expect(c.txnClass(debit)).toBe('amount--debit');
    });

    it('inLockinPeriod is true when today is on or before the expiry date', () => {
      c.account = account({ lockinExpiryDate: '2999-01-01' });
      expect(c.inLockinPeriod).toBe(true);
      c.account = account({ lockinExpiryDate: '2000-01-01' });
      expect(c.inLockinPeriod).toBe(false);
      c.account = account({ lockinExpiryDate: undefined });
      expect(c.inLockinPeriod).toBe(false);
    });

    it('txn pagination getters compute the visible window', () => {
      c.txnTotal = 50;
      c.txnPage = 0;
      expect(c.txnStartRow).toBe(1);
      expect(c.txnEndRow).toBe(20);
      expect(c.txnTotalPages).toBe(3);
      c.txnTotal = 0;
      expect(c.txnStartRow).toBe(0);
    });
  });
  describe('money direction (it was "the type contains CREDIT": every DEPOSIT showed as money out)', () => {
    it('credits and debits by type', () => {
      const c = make();
      for (const t of [
        'DEPOSIT',
        'TRANSFER_CREDIT',
        'LOAN_DISBURSEMENT',
        'INTEREST_CREDIT',
        'CARD_REFUND',
        'PREPAID_CARD_UNLOAD',
        'TERM_INTEREST_CREDIT',
        'REVERSAL',
      ]) {
        expect(c.isCredit(txn({ transactionType: t })), t).toBe(true);
      }
      for (const t of [
        'WITHDRAWAL',
        'TRANSFER_DEBIT',
        'LOAN_REPAYMENT',
        'FEE_CHARGE',
        'CARD_PURCHASE',
        'CARD_CASH_WITHDRAWAL',
        'PREPAID_CARD_LOAD',
        'WITHHOLDING_TAX',
      ]) {
        expect(c.isCredit(txn({ transactionType: t })), t).toBe(false);
      }
    });

    it('funding and maturity payouts depend on the side: the term deposit receives funding and pays out', () => {
      const c = make();
      c.account = termDeposit();
      expect(c.isCredit(txn({ transactionType: 'TERM_DEPOSIT_FUNDING' }))).toBe(true);
      expect(c.isCredit(txn({ transactionType: 'MATURITY_TRANSFER' }))).toBe(false);
      c.account = account();
      expect(c.isCredit(txn({ transactionType: 'TERM_DEPOSIT_FUNDING' }))).toBe(false);
      expect(c.isCredit(txn({ transactionType: 'MATURITY_TRANSFER' }))).toBe(true);
    });

    it('an instalment is money into the recurring deposit and out of the account that paid it', () => {
      const c = make();
      c.account = recurringDeposit();
      expect(c.isCredit(txn({ transactionType: 'RECURRING_DEPOSIT_INSTALMENT' }))).toBe(true);
      expect(c.isCredit(txn({ transactionType: 'TERM_DEPOSIT_FUNDING' }))).toBe(true);
      expect(c.isCredit(txn({ transactionType: 'MATURITY_TRANSFER' }))).toBe(false);
      c.account = account();
      expect(c.isCredit(txn({ transactionType: 'RECURRING_DEPOSIT_INSTALMENT' }))).toBe(false);
    });
  });

  describe('opening a term deposit', () => {
    beforeEach(() => {
      TestBed.resetTestingModule();
      configure('new');
    });

    it('a FIXED_DEPOSIT product sets the type and fetches its limits', () => {
      const c = make();
      c.templateProducts = [
        {
          id: 'fd-p',
          name: 'FD',
          accountType: 'FIXED_DEPOSIT',
          interestRate: 5,
          minimumBalance: 0,
          currencyCode: 'USD',
        },
      ];
      c.onProductSelected('fd-p');
      expect(c.newForm.accountType).toBe('FIXED_DEPOSIT');
      expect(productSvc.getDepositProduct).toHaveBeenCalledWith('fd-p');
      expect(c.selectedProduct?.minDepositTerm).toBe(12);
    });

    it('asks for the rate once product, amount and term are known, and shows where it comes from (deposit open items R)', () => {
      productSvc.quoteRate.mockReturnValue(
        of({
          rate: 13.5,
          source: 'RATE_CHART',
          rateChartId: 'c1',
          rateChartName: '2026 rate sheet',
          bandAmount: 5000,
          date: '2026-12-22',
        }),
      );
      const fixture = TestBed.createComponent(AccountDetailComponent);
      fixture.detectChanges();
      const c = fixture.componentInstance;
      c.templateProducts = [
        {
          id: 'fd-p',
          name: 'FD',
          accountType: 'FIXED_DEPOSIT',
          interestRate: 5,
          minimumBalance: 0,
          currencyCode: 'USD',
        },
      ];
      c.newForm.productId = 'fd-p';
      c.onProductSelected('fd-p');
      expect(productSvc.quoteRate).not.toHaveBeenCalled();
      Object.assign(c.newForm, {
        depositAmount: 5000,
        depositPeriod: 12,
        depositPeriodType: 'MONTHS',
      });
      c.refreshRate();
      expect(productSvc.quoteRate).toHaveBeenCalledWith('fd-p', 5000, 12, 'MONTHS');
      fixture.detectChanges();
      expect(fixture.nativeElement.textContent).toContain('Rate booked: 13.50% a year');
      expect(fixture.nativeElement.textContent).toContain('from rate chart “2026 rate sheet”');
    });

    it('a rate chart with no band for the deposit keeps Open disabled and says why', () => {
      productSvc.quoteRate.mockReturnValue(
        throwError(() => ({ error: { errors: [{ code: 'RATE_NOT_AVAILABLE', message: 'x' }] } })),
      );
      const c = make();
      c.templateProducts = [
        {
          id: 'fd-p',
          name: 'FD',
          accountType: 'FIXED_DEPOSIT',
          interestRate: 5,
          minimumBalance: 0,
          currencyCode: 'USD',
        },
      ];
      Object.assign(c.newForm, {
        productId: 'fd-p',
        depositAmount: 5000,
        depositPeriod: 36,
        depositPeriodType: 'MONTHS',
        maturityInstruction: 'HOLD',
      });
      c.onProductSelected('fd-p');
      expect(c.rateRefusal).toBe(
        "The product's rate chart has no rate for this amount and term. Choose another amount or term.",
      );
      expect(c.termFieldsReady).toBe(false);
    });

    it('any other quote refusal is left to the opening (term or amount out of range is reported there)', () => {
      productSvc.quoteRate.mockReturnValue(
        throwError(() => ({ error: { errors: [{ code: 'TERM_OUT_OF_RANGE' }] } })),
      );
      const c = make();
      c.templateProducts = [
        {
          id: 'fd-p',
          name: 'FD',
          accountType: 'FIXED_DEPOSIT',
          interestRate: 5,
          minimumBalance: 0,
          currencyCode: 'USD',
        },
      ];
      Object.assign(c.newForm, {
        productId: 'fd-p',
        depositAmount: 5000,
        depositPeriod: 12,
        depositPeriodType: 'MONTHS',
      });
      c.onProductSelected('fd-p');
      expect(c.rateRefusal).toBe('');
      expect(c.rateQuote).toBeNull();
    });

    it('sends the term fields for a term deposit, the payout account only when it is used', () => {
      const c = make();
      Object.assign(c.newForm, {
        customerId: ' cust-1 ',
        productId: 'fd-p',
        accountType: 'FIXED_DEPOSIT',
        currencyCode: 'USD',
        depositAmount: 5000,
        depositPeriod: 12,
        depositPeriodType: 'MONTHS',
        maturityInstruction: 'TRANSFER_TO_SAVINGS',
        maturityTargetAccountId: 'sav-1',
      });
      expect(JSON.stringify(c.createBody())).toBe(
        JSON.stringify({
          customerId: 'cust-1',
          productId: 'fd-p',
          accountType: 'FIXED_DEPOSIT',
          currencyCode: 'USD',
          depositAmount: 5000,
          depositPeriod: 12,
          depositPeriodType: 'MONTHS',
          maturityInstruction: 'TRANSFER_TO_SAVINGS',
          maturityTargetAccountId: 'sav-1',
        }),
      );
      c.newForm.maturityInstruction = 'HOLD';
      expect(c.createBody().maturityTargetAccountId).toBeUndefined();
    });

    it('a savings account sends no term fields even if some were typed', () => {
      const c = make();
      Object.assign(c.newForm, {
        customerId: 'cust-1',
        productId: 'p1',
        accountType: 'SAVINGS',
        depositAmount: 5000,
      });
      expect(JSON.stringify(c.createBody())).toBe(
        JSON.stringify({ customerId: 'cust-1', productId: 'p1', accountType: 'SAVINGS' }),
      );
    });

    it('term fields are required, and a target for TRANSFER_TO_SAVINGS / RENEW_PRINCIPAL', () => {
      const c = make();
      Object.assign(c.newForm, {
        accountType: 'FIXED_DEPOSIT',
        depositAmount: 5000,
        depositPeriod: 12,
        maturityInstruction: 'HOLD',
      });
      expect(c.termFieldsReady).toBe(true);
      c.newForm.maturityInstruction = 'RENEW_PRINCIPAL';
      expect(c.termFieldsReady).toBe(false);
      c.newForm.maturityTargetAccountId = 'sav-1';
      expect(c.termFieldsReady).toBe(true);
      c.newForm.depositPeriod = 0;
      expect(c.termFieldsReady).toBe(false);
    });

    it("the customer's accounts load with the customer id; payout accounts are active, same currency, not term deposits", () => {
      const c = make();
      c.newForm.customerId = 'cust-1';
      c.onCustomerIdChange();
      expect(svc.list).toHaveBeenCalledWith(0, 100, 'cust-1');
      expect(c.payoutAccounts('USD').map((a) => a.id)).toEqual(['sav-1']);
    });
  });

  describe('a running term deposit', () => {
    beforeEach(() => {
      svc.get.mockReturnValue(of(termDeposit()));
    });

    it('is locked: no deposit/withdraw/close, but it can be closed early and its instruction changed', () => {
      const fixture = TestBed.createComponent(AccountDetailComponent);
      fixture.detectChanges();
      const c = fixture.componentInstance;
      expect(c.termRunning).toBe(true);
      expect(c.canPreclose).toBe(true);
      expect(c.canChangeInstruction).toBe(true);
      expect(svc.list).toHaveBeenCalledWith(0, 100, 'cust-1');
      const actions = (fixture.nativeElement as HTMLElement).querySelector(
        '.acct-header__actions',
      )!.textContent!;
      expect(actions).not.toContain('Deposit');
      expect(actions).not.toContain('Withdraw');
      expect(actions).toContain('Close early');
      expect(
        (fixture.nativeElement as HTMLElement).querySelector('.term-card')!.textContent,
      ).toContain('Change instruction');
    });

    it('on or after the maturity date nothing can be changed or closed early', () => {
      svc.get.mockReturnValue(of(termDeposit({}, { maturityDate: '2000-01-01' })));
      const c = make();
      expect(c.canPreclose).toBe(false);
      expect(c.canChangeInstruction).toBe(false);
    });

    it('a frozen deposit can neither be closed early nor have its instruction changed', () => {
      svc.get.mockReturnValue(of(termDeposit({ status: 'FROZEN' })));
      const c = make();
      expect(c.canPreclose).toBe(false);
      expect(c.canChangeInstruction).toBe(false);
    });

    it('the interest tab lists TERM_INTEREST_CREDIT', () => {
      const c = make();
      c.setTab('interest');
      expect(svc.getTransactions).toHaveBeenCalledWith('fd-1', 0, 20, 'TERM_INTEREST_CREDIT');
    });

    it('changes the instruction; HOLD drops the payout account', () => {
      const c = make();
      c.openTermDialog('instruction');
      expect(c.instructionForm).toEqual({
        maturityInstruction: 'HOLD',
        maturityTargetAccountId: '',
        interestPayout: 'AT_MATURITY',
        interestPayoutAccountId: '',
      });
      c.instructionForm = {
        ...c.instructionForm,
        maturityInstruction: 'RENEW_PRINCIPAL',
        maturityTargetAccountId: '',
      };
      expect(c.instructionReady).toBe(false);
      c.instructionForm.maturityTargetAccountId = 'sav-1';
      c.doChangeInstruction();
      expect(JSON.stringify(svc.changeMaturityInstruction.mock.calls[0][1])).toBe(
        JSON.stringify({
          maturityInstruction: 'RENEW_PRINCIPAL',
          maturityTargetAccountId: 'sav-1',
        }),
      );
      expect(c.termDialog).toBeNull();
      c.openTermDialog('instruction');
      c.instructionForm = {
        ...c.instructionForm,
        maturityInstruction: 'HOLD',
        maturityTargetAccountId: 'sav-1',
      };
      c.doChangeInstruction();
      expect(JSON.stringify(svc.changeMaturityInstruction.mock.calls[1][1])).toBe(
        JSON.stringify({ maturityInstruction: 'HOLD' }),
      );
    });

    it('closing early shows the quote, sends the trimmed reason and the payout account', () => {
      const c = make();
      c.openTermDialog('preclose');
      expect(svc.preclosureQuote).toHaveBeenCalledWith('fd-1');
      expect(c.quote?.payout).toBe(5067.6855);
      c.precloseReason = '  customer needs the funds ';
      c.precloseTargetId = 'sav-1';
      c.doPreclose();
      expect(JSON.stringify(svc.prematureClose.mock.calls[0][1])).toBe(
        JSON.stringify({ reason: 'customer needs the funds', targetAccountId: 'sav-1' }),
      );
      expect(c.account?.term?.status).toBe('PRE_CLOSED');
      expect(c.termDialog).toBeNull();
    });

    it('a refusal is shown in plain words and the dialog stays open', () => {
      svc.prematureClose.mockReturnValue(
        throwError(() => ({ error: { errors: [{ code: 'ACCOUNT_HAS_ACTIVE_HOLDS' }] } })),
      );
      const c = make();
      c.openTermDialog('preclose');
      c.precloseReason = 'x';
      c.doPreclose();
      expect(c.termErrorText).toBe('A hold (lien) is on the deposit. Release it first.');
      expect(c.termDialog).toBe('preclose');
      expect(JSON.stringify(svc.prematureClose.mock.calls[0][1])).toBe(
        JSON.stringify({ reason: 'x' }),
      );
    });
  });

  describe('interest paid out monthly or quarterly (deposit open items P-2)', () => {
    const monthly = {
      interestPayout: 'MONTHLY' as const,
      interestPayoutAccountId: 'sav-1',
      interestPaid: 100.5,
      interestPaidThrough: '2026-11-21',
      nextInterestPayoutDate: '2026-12-21',
    };

    it('the Term card counts only what is still owed, and shows the payout', () => {
      svc.get.mockReturnValue(of(termDeposit({}, monthly)));
      const fixture = TestBed.createComponent(AccountDetailComponent);
      fixture.detectChanges();
      const card = (fixture.nativeElement as HTMLElement).querySelector('.term-card')!.textContent!;
      // 125.3425 accrued, 100.50 paid out: 24.84 owed.
      expect(card).toContain('USD 24.84');
      expect(card).toContain('Monthly to');
      expect(card).toContain('USD 100.50');
      expect(card).toContain('Next payout');
    });

    it('opening a fixed deposit: the product offers the choices, a periodic payout needs its account', () => {
      TestBed.resetTestingModule();
      configure('new');
      productSvc.getDepositProduct.mockReturnValue(
        of({
          id: 'fd-p',
          accountType: 'FIXED_DEPOSIT',
          allowedInterestPayouts: ['AT_MATURITY', 'QUARTERLY'],
        }),
      );
      const c = make();
      c.templateProducts = [
        {
          id: 'fd-p',
          name: 'FD',
          accountType: 'FIXED_DEPOSIT',
          interestRate: 5,
          minimumBalance: 0,
          currencyCode: 'USD',
        },
      ];
      c.onProductSelected('fd-p');
      expect(c.payoutChoices(c.selectedProduct, 'FIXED_DEPOSIT')).toEqual([
        'AT_MATURITY',
        'QUARTERLY',
      ]);
      expect(c.payoutChoices(c.selectedProduct, 'RECURRING_DEPOSIT')).toEqual(['AT_MATURITY']);
      Object.assign(c.newForm, {
        customerId: 'cust-1',
        productId: 'fd-p',
        accountType: 'FIXED_DEPOSIT',
        currencyCode: 'USD',
        depositAmount: 5000,
        depositPeriod: 12,
        depositPeriodType: 'MONTHS',
        maturityInstruction: 'HOLD',
      });
      expect(c.createBody().interestPayout).toBeUndefined();
      c.newForm.interestPayout = 'QUARTERLY';
      expect(c.termFieldsReady).toBe(false);
      c.newForm.interestPayoutAccountId = 'sav-1';
      expect(c.termFieldsReady).toBe(true);
      expect(JSON.stringify(c.createBody())).toBe(
        JSON.stringify({
          customerId: 'cust-1',
          productId: 'fd-p',
          accountType: 'FIXED_DEPOSIT',
          currencyCode: 'USD',
          depositAmount: 5000,
          depositPeriod: 12,
          depositPeriodType: 'MONTHS',
          maturityInstruction: 'HOLD',
          interestPayout: 'QUARTERLY',
          interestPayoutAccountId: 'sav-1',
        }),
      );
    });

    it('the instruction dialog sends the payout only when it changes', () => {
      svc.get.mockReturnValue(of(termDeposit({}, monthly)));
      productSvc.getDepositProduct.mockReturnValue(
        of({
          id: 'p1',
          accountType: 'FIXED_DEPOSIT',
          allowedInterestPayouts: ['AT_MATURITY', 'MONTHLY', 'QUARTERLY'],
        }),
      );
      const c = make();
      c.openTermDialog('instruction');
      expect(productSvc.getDepositProduct).toHaveBeenCalledWith('p1');
      expect(c.instructionForm.interestPayout).toBe('MONTHLY');
      expect(JSON.stringify(c.instructionBody(c.account!.term!))).toBe(
        JSON.stringify({ maturityInstruction: 'HOLD' }),
      );
      c.instructionForm.interestPayout = 'QUARTERLY';
      expect(JSON.stringify(c.instructionBody(c.account!.term!))).toBe(
        JSON.stringify({
          maturityInstruction: 'HOLD',
          interestPayout: 'QUARTERLY',
          interestPayoutAccountId: 'sav-1',
        }),
      );
      c.instructionForm.interestPayout = 'AT_MATURITY';
      expect(JSON.stringify(c.instructionBody(c.account!.term!))).toBe(
        JSON.stringify({ maturityInstruction: 'HOLD', interestPayout: 'AT_MATURITY' }),
      );
      c.instructionForm.interestPayout = 'MONTHLY';
      c.instructionForm.interestPayoutAccountId = '';
      expect(c.instructionReady).toBe(false);
    });

    it("the deposit's current payout stays a choice even if the product no longer offers it", () => {
      svc.get.mockReturnValue(of(termDeposit({}, monthly)));
      productSvc.getDepositProduct.mockReturnValue(
        of({ id: 'p1', accountType: 'FIXED_DEPOSIT', allowedInterestPayouts: ['AT_MATURITY'] }),
      );
      const c = make();
      c.openTermDialog('instruction');
      expect(c.instructionPayoutChoices(c.account!.term!)).toEqual(['AT_MATURITY', 'MONTHLY']);
    });

    it('closing early after payouts shows what was already paid and the tax given back', () => {
      svc.get.mockReturnValue(of(termDeposit({}, monthly)));
      svc.preclosureQuote.mockReturnValue(
        of({
          ...quote,
          withholdingTax: 0,
          payout: 4973.37,
          interestAlreadyPaid: 104.79,
          interestRecovered: 29.58,
          withholdingTaxRefunded: 2.95,
        }),
      );
      const fixture = TestBed.createComponent(AccountDetailComponent);
      fixture.detectChanges();
      fixture.componentInstance.openTermDialog('preclose');
      fixture.detectChanges();
      const text = document.body.textContent!;
      expect(text).toContain('Already paid out');
      expect(text).toContain('Tax given back');
      expect(text).toContain('taken back from the deposit');
      expect(text).not.toContain('The principal is always paid in full');
    });

    it('a recovery is money out, the tax refund money in', () => {
      const c = make();
      expect(c.isCredit(txn({ transactionType: 'TERM_INTEREST_RECOVERY' }))).toBe(false);
      expect(c.isCredit(txn({ transactionType: 'WITHHOLDING_TAX_REFUND' }))).toBe(true);
    });

    it('payout refusals in plain words', () => {
      for (const [code, words] of [
        ['PAYOUT_NOT_ALLOWED', "doesn't pay interest that often"],
        ['PAYOUT_ACCOUNT_REQUIRED', 'Choose the account the interest is paid to.'],
        ['INVALID_PAYOUT_ACCOUNT', 'another account of the same customer'],
      ]) {
        expect(termError({ error: { errors: [{ code }] } }, 'x')).toContain(words);
      }
    });
  });

  describe('activating a term deposit funds it', () => {
    beforeEach(() => {
      svc.get.mockReturnValue(
        of(
          termDeposit(
            { status: 'APPROVED' },
            { status: 'PENDING', startDate: null, maturityDate: null },
          ),
        ),
      );
    });

    it('opens the funding dialog instead of the plain activate', () => {
      const c = make();
      c.openActivate();
      expect(c.termDialog).toBe('fund');
      expect(c.activeModal).toBeNull();
    });

    it("from the customer's account: { fundingAccountId }", () => {
      const c = make();
      c.openActivate();
      expect(c.fundReady).toBe(false);
      c.fundingAccountId = 'sav-1';
      c.doFund();
      expect(JSON.stringify(svc.activate.mock.calls[0][1])).toBe(
        JSON.stringify({ fundingAccountId: 'sav-1' }),
      );
    });

    it('cash at a till: active tellers, open sessions in the deposit currency, { tellerSessionId }', () => {
      const c = make();
      c.openActivate();
      c.fundingSource = 'CASH';
      c.onFundingSourceChange();
      expect(c.tellers.map((t) => t.id)).toEqual(['t1']);
      c.tellerId = 't1';
      c.onTellerChange();
      expect(c.tellerSessions.map((s) => s.id)).toEqual(['s-open']);
      c.tellerSessionId = 's-open';
      c.doFund();
      expect(JSON.stringify(svc.activate.mock.calls[0][1])).toBe(
        JSON.stringify({ tellerSessionId: 's-open' }),
      );
    });

    it("a till that isn't the user's is explained", () => {
      svc.activate.mockReturnValue(
        throwError(() => ({ error: { errors: [{ code: 'SESSION_NOT_OWNED' }] } })),
      );
      const c = make();
      c.openActivate();
      c.fundingSource = 'CASH';
      c.tellerSessionId = 's-open';
      c.doFund();
      expect(c.termErrorText).toContain('belongs to another cashier');
    });

    it('a savings account still activates with the plain command', () => {
      svc.get.mockReturnValue(of(account({ status: 'APPROVED' })));
      const c = make();
      c.openActivate();
      expect(c.activeModal).toBe('activate');
      c.doActivate();
      expect(svc.activate).toHaveBeenCalledWith('acc-1');
    });
  });

  describe('opening a recurring deposit (GL PR 3e-2)', () => {
    beforeEach(() => {
      TestBed.resetTestingModule();
      configure('new');
    });

    it('a RECURRING_DEPOSIT product sets the type, fetches its frequency and drops a renewal instruction', () => {
      productSvc.getDepositProduct.mockReturnValue(
        of({
          id: 'rd-p',
          accountType: 'RECURRING_DEPOSIT',
          recurringFrequency: 1,
          recurringFrequencyType: 'MONTHS',
        }),
      );
      const c = make();
      c.templateProducts = [
        {
          id: 'rd-p',
          name: 'RD',
          accountType: 'RECURRING_DEPOSIT',
          interestRate: 6,
          minimumBalance: 0,
          currencyCode: 'USD',
        },
      ];
      c.newForm.maturityInstruction = 'RENEW_PRINCIPAL';
      c.onProductSelected('rd-p');
      expect(c.newForm.accountType).toBe('RECURRING_DEPOSIT');
      expect(c.newForm.maturityInstruction).toBe('HOLD');
      expect(c.selectedProduct?.recurringFrequency).toBe(1);
      expect(c.instructionsFor('RECURRING_DEPOSIT')).toEqual(['HOLD', 'TRANSFER_TO_SAVINGS']);
      expect(c.instructionsFor('FIXED_DEPOSIT')).toHaveLength(4);
    });

    it('sends the instalment amount, never a deposit amount', () => {
      const c = make();
      Object.assign(c.newForm, {
        customerId: 'cust-1',
        productId: 'rd-p',
        accountType: 'RECURRING_DEPOSIT',
        currencyCode: 'USD',
        instalmentAmount: 50,
        depositAmount: 5000,
        depositPeriod: 12,
        depositPeriodType: 'MONTHS',
        maturityInstruction: 'TRANSFER_TO_SAVINGS',
        maturityTargetAccountId: 'sav-1',
      });
      expect(JSON.stringify(c.createBody())).toBe(
        JSON.stringify({
          customerId: 'cust-1',
          productId: 'rd-p',
          accountType: 'RECURRING_DEPOSIT',
          currencyCode: 'USD',
          instalmentAmount: 50,
          depositPeriod: 12,
          depositPeriodType: 'MONTHS',
          maturityInstruction: 'TRANSFER_TO_SAVINGS',
          maturityTargetAccountId: 'sav-1',
        }),
      );
    });

    it('needs the instalment amount and the term', () => {
      const c = make();
      Object.assign(c.newForm, {
        accountType: 'RECURRING_DEPOSIT',
        depositAmount: 5000,
        depositPeriod: 12,
        maturityInstruction: 'HOLD',
      });
      expect(c.termFieldsReady).toBe(false);
      c.newForm.instalmentAmount = 50;
      expect(c.termFieldsReady).toBe(true);
    });

    it('the form shows the instalment field and only the two instructions', () => {
      const fixture = TestBed.createComponent(AccountDetailComponent);
      fixture.detectChanges();
      fixture.componentInstance.newForm.accountType = 'RECURRING_DEPOSIT';
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      expect(el.querySelector('#td-instalment')).not.toBeNull();
      expect(el.querySelector('#td-amount')).toBeNull();
      expect(el.querySelectorAll('#td-instruction option')).toHaveLength(2);
      expect(el.querySelector('.term-fieldset legend')!.textContent).toContain('Recurring deposit');
    });

    it('payout accounts are never a recurring deposit', () => {
      svc.list.mockReturnValue(
        page([account({ id: 'sav-1' }), recurringDeposit({ id: 'rd-other' })]),
      );
      const c = make();
      c.newForm.customerId = 'cust-1';
      c.onCustomerIdChange();
      expect(c.payoutAccounts('USD').map((a) => a.id)).toEqual(['sav-1']);
    });
  });

  describe('a running recurring deposit (GL PR 3e-2)', () => {
    beforeEach(() => {
      svc.get.mockReturnValue(of(recurringDeposit()));
    });

    it('shows Pay instalment and the schedule summary on the Term card; Deposit / Withdraw stay hidden', () => {
      const fixture = TestBed.createComponent(AccountDetailComponent);
      fixture.detectChanges();
      const c = fixture.componentInstance;
      const el = fixture.nativeElement as HTMLElement;
      expect(c.isRecurring).toBe(true);
      expect(c.instalmentsLeft).toBe(500);
      expect(c.canPayInstalment).toBe(true);
      const actions = el.querySelector('.acct-header__actions')!.textContent!;
      expect(actions).toContain('Pay instalment');
      expect(actions).not.toContain('Deposit');
      const card = el.querySelector('.term-card')!.textContent!;
      expect(card).toContain('every month');
      expect(c.everyLabel(2, 'WEEKS')).toBe('every 2 weeks');
      expect(card).toContain('2 of 12 paid');
      expect(card).toContain('overdue');
      expect(card).not.toContain('Principal');
      expect(el.querySelector('.tab-bar')!.textContent).toContain('1 missed');
    });

    it('nothing left to pay: no Pay instalment', () => {
      svc.get.mockReturnValue(of(recurringDeposit({}, { totalPaidIn: 600, instalmentsPaid: 12 })));
      const c = make();
      expect(c.instalmentsLeft).toBe(0);
      expect(c.canPayInstalment).toBe(false);
    });

    it('the Schedule tab loads once and lists each instalment with its status', () => {
      const fixture = TestBed.createComponent(AccountDetailComponent);
      fixture.detectChanges();
      const c = fixture.componentInstance;
      c.setTab('schedule');
      c.setTab('overview');
      c.setTab('schedule');
      fixture.detectChanges();
      expect(svc.instalmentSchedule).toHaveBeenCalledTimes(1);
      expect(svc.instalmentSchedule).toHaveBeenCalledWith('rd-1');
      const rows = (fixture.nativeElement as HTMLElement).querySelectorAll(
        '.schedule-table tbody tr',
      );
      expect(rows).toHaveLength(3);
      expect(rows[1].classList).toContain('schedule-row--missed');
      expect(rows[1].textContent).toContain('Missed');
      expect(c.instalmentVariant('PAID')).toBe('success');
      expect(c.instalmentVariant('MISSED')).toBe('error');
      expect(c.instalmentVariant('UPCOMING')).toBe('neutral');
    });

    it('a fixed deposit has no Schedule tab', () => {
      svc.get.mockReturnValue(of(termDeposit()));
      const fixture = TestBed.createComponent(AccountDetailComponent);
      fixture.detectChanges();
      expect(
        (fixture.nativeElement as HTMLElement).querySelector('.tab-bar')!.textContent,
      ).not.toContain('Schedule');
    });

    it("pays from the customer's account: { amount, fundingAccountId }, defaulting to one instalment", () => {
      const c = make();
      c.openTermDialog('instalment');
      expect(c.instalmentPayAmount).toBe(50);
      expect(c.instalmentReady).toBe(false);
      c.fundingAccountId = 'sav-1';
      expect(c.instalmentReady).toBe(true);
      c.doPayInstalment();
      expect(svc.payInstalment.mock.calls[0][0]).toBe('rd-1');
      expect(JSON.stringify(svc.payInstalment.mock.calls[0][1])).toBe(
        JSON.stringify({ amount: 50, fundingAccountId: 'sav-1' }),
      );
      expect(c.termDialog).toBeNull();
      expect(c.account?.term?.instalmentsMissed).toBe(0);
    });

    it('pays cash at a till: { amount, tellerSessionId }', () => {
      const c = make();
      c.openTermDialog('instalment');
      c.instalmentPayAmount = 100;
      c.fundingSource = 'CASH';
      c.tellerSessionId = 's-open';
      c.doPayInstalment();
      expect(JSON.stringify(svc.payInstalment.mock.calls[0][1])).toBe(
        JSON.stringify({ amount: 100, tellerSessionId: 's-open' }),
      );
    });

    it('more than the schedule expects is not sent', () => {
      const c = make();
      c.openTermDialog('instalment');
      c.fundingAccountId = 'sav-1';
      c.instalmentPayAmount = 550;
      expect(c.instalmentReady).toBe(false);
      c.doPayInstalment();
      expect(svc.payInstalment).not.toHaveBeenCalled();
    });

    it('a refusal is shown in plain words and the dialog stays open', () => {
      svc.payInstalment.mockReturnValue(
        throwError(() => ({ error: { errors: [{ code: 'EXCEEDS_SCHEDULE' }] } })),
      );
      const c = make();
      c.openTermDialog('instalment');
      c.fundingAccountId = 'sav-1';
      c.doPayInstalment();
      expect(c.termErrorText).toContain('more than the deposit still expects');
      expect(c.termDialog).toBe('instalment');
    });

    it('the instruction dialog offers only keeping or paying out', () => {
      const fixture = TestBed.createComponent(AccountDetailComponent);
      fixture.detectChanges();
      expect(
        fixture.componentInstance.instructionsFor(fixture.componentInstance.account!.accountType),
      ).toEqual(['HOLD', 'TRANSFER_TO_SAVINGS']);
    });
  });
});
