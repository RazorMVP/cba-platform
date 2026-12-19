import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, Subject } from 'rxjs';
import { LoansListComponent } from './loans-list';
import { Loan, LoanService, RepaymentInstallment } from './loan.service';

describe('LoansListComponent', () => {
  let svc: { list: ReturnType<typeof vi.fn>; getSchedule: ReturnType<typeof vi.fn> };

  beforeEach(() => {
    svc = {
      list: vi.fn().mockReturnValue(
        of({ content: [{ id: 'l1', status: 'ACTIVE' }], totalElements: 1, totalPages: 1, size: 20, number: 0 }),
      ),
      getSchedule: vi.fn().mockReturnValue(of([])),
    };
    TestBed.configureTestingModule({
      imports: [LoansListComponent],
      providers: [provideRouter([]), { provide: LoanService, useValue: svc }],
    });
  });

  function render() {
    const fixture = TestBed.createComponent(LoansListComponent);
    fixture.detectChanges();
    return { fixture, c: fixture.componentInstance, el: fixture.nativeElement as HTMLElement };
  }

  it('the grid asks for the first page with no status filter on init', () => {
    render();
    expect(svc.list).toHaveBeenCalledWith(0, 20, undefined);
  });

  it('builds the columns; amounts carry the loan\'s own currency; none sorts', () => {
    const { c } = render();
    expect(c.columns.map(x => x.colId)).toEqual(
      ['loanAccountNumber', 'customerName', 'productName', 'principalAmount', 'outstandingBalance', 'interestRate', 'status', 'createdAt']);
    expect(c.columns.filter(x => x.sortable)).toHaveLength(0);
    const principal = c.columns.find(x => x.colId === 'principalAmount')!;
    const fmt = principal.valueFormatter as (p: unknown) => string;
    const row = { principalAmount: 125000, currencyCode: 'NGN' } as Loan;
    expect(fmt({ value: row.principalAmount, data: row, context: { locale: 'en-NG' } })).toBe('NGN 125,000.00');
  });

  it('each pipeline stage asks the server for its count (size 1) and shows it', () => {
    const totals: Record<string, number> = { SUBMITTED: 4, UNDER_REVIEW: 2, APPROVED: 1, ACTIVE: 1530, IN_ARREARS: 9, CLOSED_OBLIGATIONS_MET: 0 };
    svc.list.mockImplementation((_p: number, size: number, status?: string) =>
      of({ content: [], totalElements: size === 1 ? totals[status ?? ''] : 0, totalPages: 1, size, number: 0 }));
    const { fixture, el } = render();
    for (const s of Object.keys(totals)) expect(svc.list).toHaveBeenCalledWith(0, 1, s);
    fixture.detectChanges();
    const counts = Array.from(el.querySelectorAll('.pipeline-count')).map(x => x.textContent?.trim());
    expect(counts).toEqual(['4', '2', '1', '1,530', '9', '0']);
  });

  it('pipeline stages are toggle buttons with a token tone, not clickable divs with hex colours', () => {
    const { fixture, c, el } = render();
    const stages = Array.from(el.querySelectorAll('button.pipeline-stage')) as HTMLButtonElement[];
    expect(stages).toHaveLength(6);
    expect(stages[3].classList).toContain('pipeline-stage--primary');
    expect(stages.every(s => !s.getAttribute('style'))).toBe(true);
    stages[4].click();
    fixture.detectChanges();
    expect(c.statusFilter).toBe('IN_ARREARS');
    const pressed = Array.from(el.querySelectorAll('button[aria-pressed="true"]')).map(b => b.textContent?.trim());
    expect(pressed).toEqual([expect.stringContaining('In Arrears'), 'In Arrears']); // the stage and the tab
  });

  it('status tabs read as words, not enum names', () => {
    const { el } = render();
    const tabs = Array.from(el.querySelectorAll('button.tab')).map(b => b.textContent?.trim());
    expect(tabs).toEqual(['All', 'Submitted', 'Under Review', 'Approved', 'Active', 'In Arrears', 'Closed']);
  });

  it('a filter gives the grid a new source with the status (so it restarts at page 1); All clears it', () => {
    const { c } = render();
    const before = c.source;
    c.onFilter('APPROVED');
    expect(c.source).not.toBe(before);
    c.source({ page: 2, size: 20 }).subscribe();
    expect(svc.list).toHaveBeenLastCalledWith(2, 20, 'APPROVED');
    c.onFilter('');
    c.source({ page: 0, size: 20 }).subscribe();
    expect(svc.list).toHaveBeenLastCalledWith(0, 20, undefined);
  });

  it('selectLoan loads the repayment schedule; closing clears it', () => {
    svc.getSchedule.mockReturnValue(of([{ id: 'i1', status: 'OVERDUE' }]));
    const { c } = render();
    c.selectLoan({ id: 'l9' } as Loan);
    expect(c.selectedLoan?.id).toBe('l9');
    expect(svc.getSchedule).toHaveBeenCalledWith('l9');
    expect(c.schedule).toHaveLength(1);
    expect(c.scheduleLoading).toBe(false);
    c.closeLoan();
    expect(c.selectedLoan).toBeNull();
    expect(c.schedule).toEqual([]);
  });

  it('a late schedule for a loan no longer open is dropped', () => {
    const first = new Subject<RepaymentInstallment[]>();
    svc.getSchedule.mockReturnValueOnce(first).mockReturnValueOnce(of([]));
    const { c } = render();
    c.selectLoan({ id: 'a' } as Loan);
    c.selectLoan({ id: 'b' } as Loan);
    first.next([{ id: 'stale' } as RepaymentInstallment]);
    expect(c.selectedLoan?.id).toBe('b');
    expect(c.schedule).toEqual([]);
  });

  describe('the sheet', () => {
    function open(loan: Partial<Loan>) {
      const r = render();
      r.c.selectLoan({ id: 'l9', loanAccountNumber: 'L-9', principalAmount: 1000, outstandingBalance: 400,
                       interestRate: 12, termMonths: 12, ...loan } as Loan);
      r.fixture.detectChanges();
      return document.querySelector('.app-sheet') as HTMLElement;
    }
    afterEach(() => document.querySelectorAll('.cdk-overlay-container').forEach(n => (n.innerHTML = '')));

    it('shows amounts in the loan\'s currency, and a plain number when it has none — never dollars', () => {
      let sheet = open({ currencyCode: 'GBP', status: 'ACTIVE' });
      expect(sheet.textContent).toContain('GBP 1,000.00');
      expect(sheet.textContent).not.toContain('$');
      TestBed.resetTestingModule();
      TestBed.configureTestingModule({ imports: [LoansListComponent], providers: [provideRouter([]), { provide: LoanService, useValue: svc }] });
      sheet = open({ currencyCode: undefined, status: 'ACTIVE' });
      expect(sheet.textContent).toContain('1,000.00');
      expect(sheet.textContent).not.toContain('$');
    });

    it('decisions are links to the loan page (the list never approved or disbursed anything)', () => {
      const labels = (s: Loan['status']) => {
        TestBed.resetTestingModule();
        TestBed.configureTestingModule({ imports: [LoansListComponent], providers: [provideRouter([]), { provide: LoanService, useValue: svc }] });
        const sheet = open({ status: s });
        const actions = Array.from(sheet.querySelectorAll('.detail-actions a')) as HTMLAnchorElement[];
        expect(sheet.querySelectorAll('.detail-actions button')).toHaveLength(0);
        actions.forEach(a => expect(a.getAttribute('href')).toBe('/l9'));
        document.querySelectorAll('.cdk-overlay-container').forEach(n => (n.innerHTML = ''));
        return actions.map(a => a.textContent?.trim());
      };
      expect(labels('UNDER_REVIEW')).toEqual(['Review and approve →', 'Full Details →']);
      expect(labels('APPROVED')).toEqual(['Disburse →', 'Full Details →']);
      expect(labels('IN_ARREARS')).toEqual(['Record Repayment →', 'Full Details →']);
      expect(labels('CLOSED_OBLIGATIONS_MET')).toEqual(['Full Details →']);
    });
  });

  describe('computed values', () => {
    let c: LoansListComponent;
    beforeEach(() => { c = TestBed.createComponent(LoansListComponent).componentInstance; });

    it('repaidPct = round((1 - outstanding/principal) * 100), 0 when no principal', () => {
      expect(c.repaidPct({ principalAmount: 1000, outstandingBalance: 250 } as Loan)).toBe(75);
      expect(c.repaidPct({ principalAmount: 0, outstandingBalance: 0 } as Loan)).toBe(0);
    });

    it('statusVariant + statusLabel map known statuses', () => {
      expect(c.statusVariant('ACTIVE')).toBe('primary');
      expect(c.statusVariant('IN_ARREARS')).toBe('error');
      expect(c.statusVariant('CLOSED_OBLIGATIONS_MET')).toBe('neutral');
      expect(c.statusLabel('UNDER_REVIEW')).toBe('Under Review');
      expect(c.statusLabel('CLOSED_OBLIGATIONS_MET')).toBe('Closed');
      expect(c.statusLabel('')).toBe('All');
    });

    it('installmentVariant: settled green, overdue red, part-paid amber, else neutral', () => {
      expect(c.installmentVariant({ status: 'PAID' } as RepaymentInstallment)).toBe('success');
      expect(c.installmentVariant({ status: 'PARTIALLY_PAID', dueDate: '2999-01-01' } as RepaymentInstallment)).toBe('warning');
      expect(c.installmentVariant({ status: 'PENDING', dueDate: '2000-01-01' } as RepaymentInstallment)).toBe('error');
      expect(c.installmentVariant({ status: 'PENDING', dueDate: '2999-01-01' } as RepaymentInstallment)).toBe('neutral');
    });

    it('overdueCount + overdueTotal aggregate only installments past due and unsettled', () => {
      c.schedule = [
        { status: 'PENDING', dueDate: '2000-01-01', totalDue: 100, principalPaid: 10, interestPaid: 5 },
        { status: 'PAID', dueDate: '2000-01-01', totalDue: 50, principalPaid: 50, interestPaid: 0 },
        { status: 'PENDING', dueDate: '2000-02-01', totalDue: 80, principalPaid: 0, interestPaid: 0 },
      ] as never;
      expect(c.overdueCount).toBe(2);
      expect(c.overdueTotal).toBe(165); // (100-10-5) + (80-0-0)
    });
  });
});
