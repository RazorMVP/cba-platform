import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { ApiService } from '../../../core/api/api.service';
import { LoanService, RepaymentInstallment, installmentDisplayStatus, isOverdue } from './loan.service';

describe('LoanService', () => {
  let service: LoanService;
  let api: Record<'get' | 'getPage' | 'post' | 'put' | 'delete' | 'command', ReturnType<typeof vi.fn>>;

  beforeEach(() => {
    api = {
      get: vi.fn().mockReturnValue(of({})),
      getPage: vi.fn().mockReturnValue(of({ content: [] })),
      post: vi.fn().mockReturnValue(of({})),
      put: vi.fn().mockReturnValue(of({})),
      delete: vi.fn().mockReturnValue(of({})),
      command: vi.fn().mockReturnValue(of({})),
    };
    TestBed.configureTestingModule({
      providers: [LoanService, { provide: ApiService, useValue: api }],
    });
    service = TestBed.inject(LoanService);
  });

  it('list() pages /loans with status + customerId filters', () => {
    service.list(0, 20, 'ACTIVE', 'c1').subscribe();
    expect(api.getPage).toHaveBeenCalledWith('/loans', 0, 20, { status: 'ACTIVE', customerId: 'c1' });
  });

  it('get() and getSchedule() route correctly', () => {
    service.get('l1').subscribe();
    expect(api.get).toHaveBeenCalledWith('/loans/l1');
    service.getSchedule('l1').subscribe();
    expect(api.get).toHaveBeenCalledWith('/loans/l1/repayment-schedule');
  });

  it('create() posts the loan body', () => {
    const body = { customerId: 'c1', productId: 'p1', linkedAccountId: 'a1', principalAmount: 1000, termMonths: 12 };
    service.create(body).subscribe();
    expect(api.post).toHaveBeenCalledWith('/loans', body);
  });

  // The backend has PUT /{id}/approve|disburse|reject and POST /{id}/repayments, not the
  // ?command= pattern: the old calls had never reached an endpoint.
  describe('lifecycle endpoints', () => {
    it('approve / disburse / reject use PUT on their own paths', () => {
      service.approve('l1').subscribe();
      expect(api.put).toHaveBeenCalledWith('/loans/l1/approve', {});
      service.disburse('l1').subscribe();
      expect(api.put).toHaveBeenCalledWith('/loans/l1/disburse', {});
      service.reject('l1', 'incomplete').subscribe();
      expect(api.put).toHaveBeenCalledWith('/loans/l1/reject', { reason: 'incomplete' });
      expect(api.command).not.toHaveBeenCalled();
    });

    it('recordRepayment() posts amount/paymentDate, from the linked account by default', () => {
      service.recordRepayment('l1', 250, '2026-06-01').subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/repayments', {
        amount: 250,
        paymentDate: '2026-06-01',
        paymentMethod: 'ACCOUNT',
      });
    });

    it('recordRepayment() in cash names the teller session', () => {
      service.recordRepayment('l1', 250, '2026-06-01', { paymentMethod: 'CASH', tellerSessionId: 's1' }).subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/repayments', {
        amount: 250,
        paymentDate: '2026-06-01',
        paymentMethod: 'CASH',
        tellerSessionId: 's1',
      });
    });

    it('getForeclosureQuote() passes the date only when given', () => {
      service.getForeclosureQuote('l1', '2026-06-01').subscribe();
      expect(api.get).toHaveBeenCalledWith('/loans/l1/foreclosure-quote', { date: '2026-06-01' });
      service.getForeclosureQuote('l1').subscribe();
      expect(api.get).toHaveBeenCalledWith('/loans/l1/foreclosure-quote', undefined);
    });
  });

  describe('NPA / restructuring posts', () => {
    it('writeOff() posts reason, board approval reference + date', () => {
      service.writeOff('l1', 'default', 'BRD/2026/14', '2026-06-01').subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/write-off', {
        reason: 'default',
        approvalReference: 'BRD/2026/14',
        writeOffDate: '2026-06-01',
      });
    });

    it('undoWriteOff / waiveInterest / foreclose route correctly', () => {
      service.undoWriteOff('l1').subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/undo-write-off', {});
      service.waiveInterest('l1', { reason: 'goodwill', scope: 'ACCRUED', approvalReference: 'CC/1' }).subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/waive-interest',
        { reason: 'goodwill', scope: 'ACCRUED', approvalReference: 'CC/1' });
      service.foreclose('l1', 'early', '2026-06-01').subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/foreclose', {
        reason: 'early',
        foreclosureDate: '2026-06-01',
        paymentMethod: 'ACCOUNT',
      });
    });
  });

  describe('charges — getPage unwrapped to .content', () => {
    it('getCharges() pages /loans/{id}/charges and returns just the content array', () => {
      api.getPage.mockReturnValue(of({ content: [{ id: 'lc1' }] }));
      let charges: unknown;
      service.getCharges('l1').subscribe(c => (charges = c));

      expect(api.getPage).toHaveBeenCalledWith('/loans/l1/charges', 0, 100);
      expect(charges).toEqual([{ id: 'lc1' }]);
    });

    it('listAvailableCharges() filters /charges by appliesTo=LOAN and returns content', () => {
      api.getPage.mockReturnValue(of({ content: [{ id: 'ch1' }] }));
      let charges: unknown;
      service.listAvailableCharges().subscribe(c => (charges = c));

      expect(api.getPage).toHaveBeenCalledWith('/charges', 0, 100, { appliesTo: 'LOAN' });
      expect(charges).toEqual([{ id: 'ch1' }]);
    });

    it('addCharge() normalises a missing dueDate to null', () => {
      service.addCharge('l1', 'def1', 50).subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/charges', {
        chargeDefinitionId: 'def1',
        amount: 50,
        dueDate: null,
      });
    });

    it('addCharge() sends no amount for a percentage charge — the backend calculates it (L.2)', () => {
      service.addCharge('l1', 'def2', null).subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/charges', { chargeDefinitionId: 'def2', dueDate: null });
    });

    it('payCharge / waiveCharge / deleteCharge route correctly', () => {
      service.payCharge('l1', 'lc1').subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/charges/lc1/pay', { paymentMethod: 'ACCOUNT' });
      service.waiveCharge('l1', 'lc1').subscribe();
      expect(api.post).toHaveBeenCalledWith('/loans/l1/charges/lc1/waive', {});
      service.deleteCharge('l1', 'lc1').subscribe();
      expect(api.delete).toHaveBeenCalledWith('/loans/l1/charges/lc1');
    });
  });

  it('getAuditLog() queries /audits scoped to the loan', () => {
    service.getAuditLog('l1').subscribe();
    expect(api.get).toHaveBeenCalledWith('/audits', { entityType: 'LOAN', entityId: 'l1' });
  });

  describe('reschedule', () => {
    it('list/create route correctly', () => {
      service.listRescheduleRequests('l1').subscribe();
      expect(api.get).toHaveBeenCalledWith('/loanreschedule', { loanId: 'l1' });
      const req = { loanId: 'l1', rescheduleReason: 'x', recalculateInterest: true };
      service.createRescheduleRequest(req).subscribe();
      expect(api.post).toHaveBeenCalledWith('/loanreschedule', req);
    });

    it('approve/reject use the command pattern', () => {
      service.approveReschedule('r1').subscribe();
      expect(api.command).toHaveBeenCalledWith('/loanreschedule/r1', 'approve');
      service.rejectReschedule('r1').subscribe();
      expect(api.command).toHaveBeenCalledWith('/loanreschedule/r1', 'reject');
    });
  });

  it('triggerReamortization() posts an empty body', () => {
    service.triggerReamortization('l1').subscribe();
    expect(api.post).toHaveBeenCalledWith('/loans/l1/reamortization', {});
  });
});

describe('overdue (derived from the due date — the API never stores OVERDUE)', () => {
  const inst = (o: Partial<RepaymentInstallment>) =>
    ({ id: 'i', loanId: 'l1', dueDate: '2000-01-01', principalDue: 0, interestDue: 0, totalDue: 100,
       principalPaid: 0, interestPaid: 0, status: 'PENDING', ...o }) as RepaymentInstallment;

  it('a past-due PENDING or PARTIALLY_PAID instalment is overdue and shows OVERDUE', () => {
    expect(isOverdue(inst({}))).toBe(true);
    expect(installmentDisplayStatus(inst({}))).toBe('OVERDUE');
    expect(installmentDisplayStatus(inst({ status: 'PARTIALLY_PAID' }))).toBe('OVERDUE');
  });

  it('settled or not yet due keeps its own status', () => {
    expect(installmentDisplayStatus(inst({ status: 'PAID' }))).toBe('PAID');
    expect(installmentDisplayStatus(inst({ status: 'WAIVED' }))).toBe('WAIVED');
    expect(installmentDisplayStatus(inst({ dueDate: '2999-12-31' }))).toBe('PENDING');
  });
});
