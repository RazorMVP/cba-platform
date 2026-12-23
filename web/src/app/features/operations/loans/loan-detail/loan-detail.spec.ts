import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { LoanDetailComponent } from './loan-detail';
import {
  LoanService, Loan, RepaymentInstallment, LoanCharge, AvailableCharge,
} from '../loan.service';

type Svc = Record<
  'get' | 'getSchedule' | 'create' | 'approve' | 'disburse' | 'reject' |
  'writeOff' | 'undoWriteOff' | 'waiveInterest' | 'foreclose' | 'getForeclosureQuote' | 'recordRepayment' |
  'getCharges' | 'addCharge' | 'payCharge' | 'waiveCharge' | 'deleteCharge' |
  'listAvailableCharges' | 'getGuarantors' | 'getCollateral' | 'getNotes' | 'addNote' |
  'getDocuments' | 'getAuditLog' | 'listRescheduleRequests' | 'createRescheduleRequest' |
  'approveReschedule' | 'rejectReschedule' | 'listReaging' | 'createReaging' | 'triggerReamortization',
  ReturnType<typeof vi.fn>
>;

function loan(over: Partial<Loan> = {}): Loan {
  return {
    id: 'loan-1', loanAccountNumber: 'L0001', customerId: 'cust-1', customerName: 'Jane Doe',
    productId: 'p1', productName: 'Personal Loan', principalAmount: 10000, outstandingBalance: 4000,
    interestRate: 12, termMonths: 12, status: 'ACTIVE', createdAt: '2026-01-01', ...over,
  };
}
function installment(over: Partial<RepaymentInstallment> = {}): RepaymentInstallment {
  return {
    id: 'i1', loanId: 'loan-1', dueDate: '2026-02-01', principalDue: 800, interestDue: 100,
    totalDue: 900, principalPaid: 0, interestPaid: 0, status: 'PENDING', ...over,
  };
}
function charge(over: Partial<LoanCharge> = {}): LoanCharge {
  return {
    id: 'ch1', name: 'Late Fee', chargeTimeType: 'SPECIFIED_DUE_DATE', chargeCalculation: 'FLAT',
    currencyCode: 'USD', amount: 50, amountPaid: 0, amountWaived: 0, amountOutstanding: 50,
    paid: false, waived: false, ...over,
  };
}
const availCharge: AvailableCharge = {
  id: 'def1', name: 'Late Fee', amount: 50, chargeCalculation: 'FLAT', chargeTimeType: 'SPECIFIED_DUE_DATE',
};

describe('LoanDetailComponent', () => {
  let svc: Svc;

  beforeEach(() => {
    svc = {
      get: vi.fn().mockReturnValue(of(loan())),
      getSchedule: vi.fn().mockReturnValue(of([installment()])),
      create: vi.fn().mockReturnValue(of(loan({ id: 'loan-new' }))),
      approve: vi.fn().mockReturnValue(of(loan({ status: 'APPROVED' }))),
      disburse: vi.fn().mockReturnValue(of(loan({ status: 'DISBURSED' }))),
      reject: vi.fn().mockReturnValue(of(loan({ status: 'REJECTED' }))),
      writeOff: vi.fn().mockReturnValue(of(loan({ status: 'WRITTEN_OFF' }))),
      undoWriteOff: vi.fn().mockReturnValue(of(loan({ status: 'ACTIVE' }))),
      waiveInterest: vi.fn().mockReturnValue(of(loan())),
      foreclose: vi.fn().mockReturnValue(of(loan({ status: 'FORECLOSED' }))),
      getForeclosureQuote: vi.fn().mockReturnValue(of({
        loanId: 'loan-1', loanAccountNumber: 'L0001', date: '2026-06-01', currencyCode: 'USD',
        principal: 4000, interest: 100, fees: 0, charges: 0, total: 4100,
      })),
      recordRepayment: vi.fn().mockReturnValue(of(loan({ outstandingBalance: 3000 }))),
      getCharges: vi.fn().mockReturnValue(of([charge()])),
      addCharge: vi.fn().mockReturnValue(of(charge({ id: 'ch2' }))),
      payCharge: vi.fn().mockReturnValue(of(charge({ id: 'ch1', amountOutstanding: 0, paid: true }))),
      waiveCharge: vi.fn().mockReturnValue(of(charge({ id: 'ch1', waived: true, amountOutstanding: 0 }))),
      deleteCharge: vi.fn().mockReturnValue(of(undefined)),
      listAvailableCharges: vi.fn().mockReturnValue(of([availCharge])),
      getGuarantors: vi.fn().mockReturnValue(of([])),
      getCollateral: vi.fn().mockReturnValue(of([])),
      getNotes: vi.fn().mockReturnValue(of([])),
      addNote: vi.fn().mockReturnValue(of({ id: 'n1', note: 'hi', createdBy: 'admin', createdAt: '2026-06-01' })),
      getDocuments: vi.fn().mockReturnValue(of([])),
      getAuditLog: vi.fn().mockReturnValue(of([])),
      listRescheduleRequests: vi.fn().mockReturnValue(of([])),
      createRescheduleRequest: vi.fn().mockReturnValue(of({ id: 'rs1', status: 'PENDING' })),
      approveReschedule: vi.fn().mockReturnValue(of({ id: 'rs1', status: 'APPROVED' })),
      rejectReschedule: vi.fn().mockReturnValue(of({ id: 'rs1', status: 'REJECTED' })),
      listReaging: vi.fn().mockReturnValue(of([])),
      createReaging: vi.fn().mockReturnValue(of({ id: 'ra1' })),
      triggerReamortization: vi.fn().mockReturnValue(of(undefined)),
    };
    configure('loan-1');
  });

  function configure(routeId: string) {
    TestBed.configureTestingModule({
      imports: [LoanDetailComponent],
      providers: [
        provideRouter([]),
        { provide: LoanService, useValue: svc },
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => routeId } } } },
      ],
    });
  }

  function make() {
    const fixture = TestBed.createComponent(LoanDetailComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('loads the loan from the route id on init and renders the summary', () => {
    const c = make();
    expect(svc.get).toHaveBeenCalledWith('loan-1');
    expect(c.loan?.id).toBe('loan-1');
    expect(c.loading).toBe(false);
    expect(c.activeTab).toBe('summary');
  });

  it('eager-loads the schedule when the loan is IN_ARREARS', () => {
    svc.get.mockReturnValue(of(loan({ status: 'IN_ARREARS' })));
    const c = make();
    expect(svc.getSchedule).toHaveBeenCalledWith('loan-1');
    expect(c.schedule).toHaveLength(1);
    expect(c.scheduleLoaded).toBe(true);
  });

  describe('tab navigation lazy-loads tab data once', () => {
    it('charges tab loads charges', () => {
      const c = make();
      c.selectTab('charges');
      expect(svc.getCharges).toHaveBeenCalledWith('loan-1');
      expect(c.charges).toHaveLength(1);
      expect(c.chargesLoaded).toBe(true);
      c.selectTab('summary');
      c.selectTab('charges');
      expect(svc.getCharges).toHaveBeenCalledTimes(1);
    });

    it('collateral tab loads guarantors and collateral', () => {
      const c = make();
      c.selectTab('collateral');
      expect(svc.getGuarantors).toHaveBeenCalledWith('loan-1');
      expect(svc.getCollateral).toHaveBeenCalledWith('loan-1');
      expect(c.collateralLoaded).toBe(true);
    });

    it('schedule tab loads the repayment schedule', () => {
      const c = make();
      c.selectTab('schedule');
      expect(svc.getSchedule).toHaveBeenCalledWith('loan-1');
      expect(c.schedule).toHaveLength(1);
    });
  });

  describe('lifecycle actions', () => {
    it('submitApprove approves the full principal', () => {
      const c = make();
      c.submitApprove();
      expect(svc.approve).toHaveBeenCalledWith('loan-1');
      expect(c.loan?.status).toBe('APPROVED');
      expect(c.showApproveModal).toBe(false);
    });

    it('submitDisburse disburses the loan', () => {
      const c = make();
      c.submitDisburse();
      expect(svc.disburse).toHaveBeenCalledWith('loan-1');
      expect(c.loan?.status).toBe('DISBURSED');
    });

    it('submitReject requires a reason', () => {
      const c = make();
      c.rejectReason = '   ';
      c.submitReject();
      expect(svc.reject).not.toHaveBeenCalled();
      c.rejectReason = 'duplicate';
      c.submitReject();
      expect(svc.reject).toHaveBeenCalledWith('loan-1', 'duplicate');
      expect(c.loan?.status).toBe('REJECTED');
    });

    it('submitRepayment debits the linked account, reloads the loan and invalidates the schedule', () => {
      const c = make();
      svc.get.mockReturnValue(of(loan({ outstandingBalance: 3000 })));
      c.scheduleLoaded = true;
      c.repaymentAmount = 1000;
      c.submitRepayment();
      expect(svc.recordRepayment).toHaveBeenCalledWith('loan-1', 1000, c.repaymentDate, { paymentMethod: 'ACCOUNT' });
      expect(c.loan?.outstandingBalance).toBe(3000);
      expect(c.scheduleLoaded).toBe(false);
      expect(c.showRepaymentModal).toBe(false);
    });

    it('submitRepayment in cash names the teller session', () => {
      const c = make();
      c.repaymentAmount = 500;
      c.repaymentMethod = 'CASH';
      c.repaymentTellerSessionId = ' sess-1 ';
      c.submitRepayment();
      expect(svc.recordRepayment).toHaveBeenCalledWith('loan-1', 500, c.repaymentDate,
        { paymentMethod: 'CASH', tellerSessionId: 'sess-1' });
    });

    it('submitRepayment shows the API error message', () => {
      svc.recordRepayment.mockReturnValue(throwError(() => ({
        error: { errors: [{ code: 'REPAYMENT_EXCEEDS_OUTSTANDING', message: 'Repayment 9 exceeds the 5 still owed' }] },
      })));
      const c = make();
      c.repaymentAmount = 9;
      c.submitRepayment();
      expect(c.repaymentError).toBe('Repayment 9 exceeds the 5 still owed');
      expect(c.repaymentSaving).toBe(false);
    });

    it('openForeclose loads the settlement quote', () => {
      const c = make();
      c.openForeclose();
      expect(svc.getForeclosureQuote).toHaveBeenCalledWith('loan-1', c.forecloseDate);
      expect(c.forecloseQuote?.total).toBe(4100);
      expect(c.showForecloseModal).toBe(true);
    });

    it('submitWriteOff surfaces an error on failure', () => {
      svc.writeOff.mockReturnValue(throwError(() => new Error('boom')));
      const c = make();
      c.writeOffReason = 'uncollectible';
      c.writeOffApprovalRef = 'BRD-1';
      c.submitWriteOff();
      expect(c.writeOffError).toContain('Write-off failed');
      expect(c.writeOffSaving).toBe(false);
    });

    it('submitWriteOff shows the API reason (e.g. the CBN one-year rule)', () => {
      svc.writeOff.mockReturnValue(throwError(() => ({
        error: { errors: [{ message: 'CBN: a loan can be written off only after it has been fully provided for at least a year' }] },
      })));
      const c = make();
      c.writeOffReason = 'uncollectible';
      c.writeOffApprovalRef = 'BRD-1';
      c.submitWriteOff();
      expect(c.writeOffError).toContain('fully provided');
    });

    it('submitWriteOff needs the board approval reference and sends it trimmed', () => {
      const c = make();
      c.writeOffReason = 'uncollectible';
      c.submitWriteOff();
      expect(svc.writeOff).not.toHaveBeenCalled();

      c.writeOffApprovalRef = ' BRD/2026/14 ';
      c.submitWriteOff();
      expect(svc.writeOff).toHaveBeenCalledWith('loan-1', 'uncollectible', 'BRD/2026/14', c.writeOffDate);
      expect(c.loan?.status).toBe('WRITTEN_OFF');
    });

    it('submitWaiveInterest sends scope, optional date and trimmed approval reference', () => {
      const c = make();
      c.waiveInterestReason = ' hardship ';
      c.waiveScope = 'ACCRUED';
      c.waiveApprovalRef = ' CC/2026/07 ';
      c.submitWaiveInterest();
      expect(svc.waiveInterest).toHaveBeenCalledWith('loan-1',
        { reason: 'hardship', scope: 'ACCRUED', approvalReference: 'CC/2026/07' });
      expect(c.showWaiveInterestModal).toBe(false);
      expect(c.waiveScope).toBe('ALL');
    });

    it('submitWaiveInterest shows the API reason', () => {
      svc.waiveInterest.mockReturnValue(throwError(() => ({
        error: { errors: [{ message: 'Loan LN-1 has no accrued interest to waive' }] },
      })));
      const c = make();
      c.waiveInterestReason = 'hardship';
      c.submitWaiveInterest();
      expect(c.waiveInterestError).toContain('no accrued interest');
      expect(c.waiveInterestSaving).toBe(false);
    });

    it('overdue counts unsettled instalments past their due date; waived ones are settled', () => {
      const c = make();
      c.schedule = [
        installment({ status: 'PENDING', dueDate: '2000-01-01', totalDue: 300, totalPaid: 100 }),
        installment({ status: 'WAIVED', dueDate: '2000-02-01', totalDue: 200, totalPaid: 200 }),
        installment({ status: 'PENDING', dueDate: '2999-01-01', totalDue: 400 }),
      ];
      expect(c.overdueCount).toBe(1);
      expect(c.overdueTotal).toBe(200);
    });

    it('submitUndoWriteOff shows why an undo was refused', () => {
      svc.undoWriteOff.mockReturnValue(throwError(() => ({
        error: { errors: [{ message: '100.00 has been recovered on loan LN-1 since the write-off; it cannot be undone' }] },
      })));
      const c = make();
      c.submitUndoWriteOff();
      expect(c.undoWriteOffError).toContain('recovered');
      expect(c.undoWriteOffSaving).toBe(false);
    });
  });

  describe('charge actions', () => {
    it('openAddCharge loads available charges only once', () => {
      const c = make();
      c.openAddCharge();
      expect(svc.listAvailableCharges).toHaveBeenCalledTimes(1);
      expect(c.showAddChargeModal).toBe(true);
      c.openAddCharge();
      expect(svc.listAvailableCharges).toHaveBeenCalledTimes(1);
    });

    it('onAddChargeDefChange copies the definition default amount', () => {
      const c = make();
      c.availableCharges = [availCharge];
      c.addChargeDefinitionId = 'def1';
      c.onAddChargeDefChange();
      expect(c.addChargeAmount).toBe(50);
    });

    it('submitAddCharge appends the new charge', () => {
      const c = make();
      c.charges = [charge()];
      c.addChargeDefinitionId = 'def1';
      c.addChargeAmount = 50;
      c.submitAddCharge();
      expect(svc.addCharge).toHaveBeenCalledWith('loan-1', 'def1', 50, undefined);
      expect(c.charges.map(x => x.id)).toContain('ch2');
      expect(c.showAddChargeModal).toBe(false);
    });

    it('a percentage charge is not prefilled with its percentage and is sent with no amount (L.2)', () => {
      const pct: AvailableCharge = { id: 'def2', name: 'Management fee', amount: 2.5,
        chargeCalculation: 'PERCENT_OF_AMOUNT', chargeTimeType: 'SPECIFIED_DUE_DATE' };
      const c = make();
      c.availableCharges = [availCharge, pct];
      c.addChargeDefinitionId = 'def2';
      c.onAddChargeDefChange();
      expect(c.addChargeAmount).toBeNull();
      expect(c.addChargeIsPercent).toBe(true);
      expect(c.addChargePercentText).toBe('2.5% of the loan amount');
      expect(c.canAddCharge).toBe(true);
      c.submitAddCharge();
      expect(svc.addCharge).toHaveBeenCalledWith('loan-1', 'def2', null, undefined);
    });

    it("a refused charge shows the backend's reason", () => {
      svc.addCharge.mockReturnValue(throwError(() => ({ error: { errors: [
        { code: 'INVALID_AMOUNT', message: 'Charge amount 10.005 has more decimal places than USD has (2)' }] } })));
      const c = make();
      c.availableCharges = [availCharge];
      c.addChargeDefinitionId = 'def1';
      c.addChargeAmount = 10.005;
      c.submitAddCharge();
      expect(c.addChargeError).toContain('more decimal places');
      expect(c.addChargeSaving).toBe(false);
    });

    it('confirmWaiveCharge replaces the charge with the waived version', () => {
      const c = make();
      c.charges = [charge()];
      c.openWaiveCharge(charge());
      c.confirmWaiveCharge();
      expect(svc.waiveCharge).toHaveBeenCalledWith('loan-1', 'ch1');
      expect(c.charges[0].waived).toBe(true);
      expect(c.showWaiveChargeModal).toBe(false);
    });
  });

  describe('helpers', () => {
    let c: LoanDetailComponent;
    beforeEach(() => { c = make(); });

    it('repaidPct reflects the proportion paid off', () => {
      c.loan = loan({ principalAmount: 10000, outstandingBalance: 4000 });
      expect(c.repaidPct).toBe(60);
    });

    it('can* guards reflect the loan status', () => {
      c.loan = loan({ status: 'SUBMITTED' });
      expect(c.canApprove).toBe(true);
      expect(c.canReject).toBe(true);
      expect(c.canDisburse).toBe(false);

      c.loan = loan({ status: 'APPROVED' });
      expect(c.canDisburse).toBe(true);

      c.loan = loan({ status: 'ACTIVE' });
      expect(c.canRepay).toBe(true);
      expect(c.canWriteOff).toBe(true);

      c.loan = loan({ status: 'WRITTEN_OFF' });
      expect(c.canUndoWriteOff).toBe(true);
      expect(c.canRepay).toBe(false);
      expect(c.canRecover).toBe(true);
    });

    it('eclStageLabel names the IFRS 9 stage', () => {
      expect(c.eclStageLabel(1)).toContain('12-month');
      expect(c.eclStageLabel(3)).toContain('credit-impaired');
      expect(c.eclStageLabel(null)).toBe('Not yet measured');
    });

    it('overdue aggregations compute count and outstanding totals', () => {
      c.schedule = [
        installment({ status: 'OVERDUE', totalDue: 900, principalPaid: 100, interestPaid: 50 }),
        installment({ status: 'OVERDUE', totalDue: 500 }),
        installment({ status: 'PAID', totalDue: 900 }),
      ];
      expect(c.overdueCount).toBe(2);
      expect(c.overdueTotal).toBe(900 - 150 + 500); // 1250
    });

    it('sum totals a numeric installment field', () => {
      c.schedule = [installment({ totalDue: 900 }), installment({ totalDue: 100 })];
      expect(c.sum('totalDue')).toBe(1000);
    });

    it('statusVariant / statusLabel map known statuses', () => {
      expect(c.statusVariant('ACTIVE')).toBe('primary');
      expect(c.statusVariant('IN_ARREARS')).toBe('error');
      expect(c.statusVariant('CLOSED_OBLIGATIONS_MET')).toBe('neutral');
      expect(c.statusLabel('IN_ARREARS')).toBe('In Arrears');
    });

    it('installmentVariant maps installment statuses', () => {
      expect(c.installmentVariant('PAID')).toBe('success');
      expect(c.installmentVariant('OVERDUE')).toBe('error');
      expect(c.installmentVariant('PARTIALLY_PAID')).toBe('warning');
      expect(c.installmentVariant('WAIVED')).toBe('success');
      expect(c.installmentVariant('PENDING')).toBe('neutral');
    });

    it('chargeVariant / chargeLabel reflect the outstanding amount', () => {
      expect(c.chargeLabel(charge({ amount: 50, amountOutstanding: 0 }))).toBe('Paid');
      expect(c.chargeLabel(charge({ amount: 50, amountOutstanding: 20 }))).toBe('Partial');
      expect(c.chargeLabel(charge({ amount: 50, amountOutstanding: 50 }))).toBe('Outstanding');
      expect(c.chargeVariant(charge({ amount: 50, amountOutstanding: 0 }))).toBe('success');
    });
  });

  it('marks the selected tab for assistive technology (aria-pressed, restyle 3b-2)', () => {
    const fixture = TestBed.createComponent(LoanDetailComponent);
    fixture.detectChanges();
    const tabs = (): HTMLButtonElement[] =>
      Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('.tab-bar .tab-item'));
    expect(tabs()[0].getAttribute('aria-pressed')).toBe('true');
    expect(tabs().slice(1).every((t) => t.getAttribute('aria-pressed') === 'false')).toBe(true);
    tabs().find((t) => t.textContent?.includes('Notes'))?.click();
    fixture.detectChanges();
    expect(tabs().find((t) => t.textContent?.includes('Notes'))?.getAttribute('aria-pressed')).toBe('true');
    expect(tabs()[0].getAttribute('aria-pressed')).toBe('false');
  });

  it('names the group the loan was taken through, linked to it (G.1)', () => {
    svc.get.mockReturnValue(of(loan({ groupId: 'g7', groupName: 'Ajegunle Women Traders' })));
    const fixture = TestBed.createComponent(LoanDetailComponent);
    fixture.detectChanges();
    const link = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('a'))
      .find(a => a.textContent?.trim() === 'Ajegunle Women Traders');
    expect(link?.getAttribute('href')).toBe('/groups/groups/g7');
  });

  describe('amounts are in the loan\'s own currency (they were always dollars)', () => {
    function render(currencyCode: string | undefined) {
      svc.get.mockReturnValue(of(loan({ currencyCode, principalAmount: 125000 })));
      const fixture = TestBed.createComponent(LoanDetailComponent);
      fixture.detectChanges();
      fixture.componentInstance.showRepaymentModal = true;
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const labels = Array.from(el.querySelectorAll('label.form-label')).map(l => l.textContent?.trim());
      return { text: el.textContent ?? '', labels };
    }

    it('a GBP loan shows pounds and asks for the repayment in GBP', () => {
      const { text, labels } = render('GBP');
      expect(text).toContain('GBP 125,000.00');
      expect(labels).toContain('Payment Amount (GBP)');
      expect(text).not.toContain('$');
      expect(text).not.toContain('USD');
    });

    it('a loan without a currency shows plain numbers, never dollars', () => {
      const { text, labels } = render(undefined);
      expect(text).toContain('125,000.00');
      expect(labels).toContain('Payment Amount');
      expect(text).not.toContain('$');
      expect(text).not.toContain('USD');
    });
  });

  describe('default dates are today in Lagos, not in UTC', () => {
    // `process` isn't in the spec typings (types: vitest/globals); Node re-reads TZ when it changes.
    const env = (globalThis as unknown as { process: { env: Record<string, string | undefined> } }).process.env;
    let tz: string | undefined;

    beforeEach(() => {
      tz = env['TZ'];
      env['TZ'] = 'Africa/Lagos';
      vi.useFakeTimers({ toFake: ['Date'] });
      vi.setSystemTime(new Date('2026-12-14T23:30:00Z')); // 00:30 on 15 Dec in Lagos
    });
    afterEach(() => {
      vi.useRealTimers();
      if (tz === undefined) delete env['TZ']; else env['TZ'] = tz;
    });

    it('repayment, write-off and foreclosure default to 15 Dec at 00:30 Lagos time', () => {
      const c = make();
      // toISOString().slice(0, 10) gave 2026-12-14 here: a back-dated posting.
      expect(c.repaymentDate).toBe('2026-12-15');
      expect(c.writeOffDate).toBe('2026-12-15');
      expect(c.forecloseDate).toBe('2026-12-15');
    });
  });
});
