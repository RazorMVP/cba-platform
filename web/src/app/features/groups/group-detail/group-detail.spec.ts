import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { GroupDetailComponent } from './group-detail';
import {
  GroupsService, Group, GroupMember, CollectionSheet, GlimShare,
} from '../groups.service';
import { AdminService } from '../../admin/admin.service';
import { CustomerService } from '../../operations/customers/customer.service';
import { AccountService } from '../../operations/accounts/account.service';
import { TellerService } from '../../operations/teller/teller.service';

type Svc = Record<
  'getGroup' | 'getGroupMembers' | 'getGlimShares' | 'generateCollectionSheet' | 'listCollectionSheets' |
  'activateGroup' | 'addMember' | 'removeMember' | 'assignStaff' | 'unassignStaff' |
  'saveCollectionSheet' | 'deleteCollectionSheet',
  ReturnType<typeof vi.fn>
>;

function group(over: Partial<Group> = {}): Group {
  return {
    id: 'g1', name: 'Alpha', externalId: null, centerId: null, centerName: null,
    officeId: 'o1', officeName: 'HQ', staffId: null, staffName: null,
    status: 'PENDING', activationDate: null, memberCount: 0, ...over,
  };
}
function member(over: Partial<GroupMember> = {}): GroupMember {
  return { customerId: 'c1', customerNumber: 'CUST-1', customerName: 'Jo', groupId: 'g1', groupName: 'Alpha',
           joinedDate: '2026-01-01', ...over };
}
const sheet: CollectionSheet = {
  id: 's1', groupId: 'g1', meetingDate: '2026-06-01', status: 'PENDING',
  items: [
    { customerId: 'c1', customerName: 'Jo', loanId: 'l1', loanAccountNumber: 'LN1', currencyCode: 'NGN',
      dueAmount: 100, collectedAmount: 40, collected: false },
    { customerId: 'c2', customerName: 'Al', loanId: 'l2', loanAccountNumber: 'LN2', currencyCode: 'NGN',
      dueAmount: 50, collectedAmount: 50, collected: true },
  ],
  totals: [{ currencyCode: 'NGN', due: 150, collected: 90 }],
};
function share(over: Partial<GlimShare> = {}): GlimShare {
  return { id: 'sh1', loanId: 'l9', loanAccountNumber: 'LN9', loanStatus: 'ACTIVE', customerId: 'c1',
           customerName: 'Jo', individualAmount: 300, currencyCode: 'NGN', ...over };
}

describe('GroupDetailComponent', () => {
  let svc: Svc;
  let admin: Record<'listStaff', ReturnType<typeof vi.fn>>;
  let customers: Record<'list', ReturnType<typeof vi.fn>>;
  let accounts: Record<'list', ReturnType<typeof vi.fn>>;
  let tellers: Record<'list' | 'getSessions', ReturnType<typeof vi.fn>>;

  beforeEach(() => {
    svc = {
      getGroup: vi.fn().mockReturnValue(of(group())),
      getGroupMembers: vi.fn().mockReturnValue(of([member()])),
      getGlimShares: vi.fn().mockReturnValue(of([share(), share({ id: 'sh2', customerId: 'c2', individualAmount: 200 })])),
      generateCollectionSheet: vi.fn().mockReturnValue(of(sheet)),
      listCollectionSheets: vi.fn().mockReturnValue(of([sheet])),
      activateGroup: vi.fn().mockReturnValue(of(group({ status: 'ACTIVE' }))),
      addMember: vi.fn().mockReturnValue(of(void 0)),
      removeMember: vi.fn().mockReturnValue(of(void 0)),
      assignStaff: vi.fn().mockReturnValue(of(group({ staffId: 's9', staffName: 'Sam' }))),
      unassignStaff: vi.fn().mockReturnValue(of(group({ staffId: null }))),
      saveCollectionSheet: vi.fn().mockReturnValue(of({ ...sheet, status: 'PROCESSED' })),
      deleteCollectionSheet: vi.fn().mockReturnValue(of(void 0)),
    };
    accounts = { list: vi.fn().mockReturnValue(of({ content: [
      { id: 'a1', customerId: 'c2', accountNumber: '0123', accountType: 'SAVINGS', status: 'ACTIVE', currencyCode: 'NGN' },
      { id: 'a2', customerId: 'c2', accountNumber: '0456', accountType: 'SAVINGS', status: 'ACTIVE', currencyCode: 'USD' },
      { id: 'a3', customerId: 'c2', accountNumber: '0789', accountType: 'SAVINGS', status: 'SUBMITTED', currencyCode: 'NGN' },
    ], totalElements: 3, totalPages: 1 })) };
    tellers = {
      list: vi.fn().mockReturnValue(of([{ id: 't1', name: 'Desk 1', status: 'ACTIVE' }, { id: 't2', name: 'Old', status: 'CLOSED' }])),
      getSessions: vi.fn().mockReturnValue(of([
        { id: 'ss1', currencyCode: 'NGN', status: 'OPEN', sessionDate: '2026-06-01' },
        { id: 'ss2', currencyCode: 'USD', status: 'OPEN', sessionDate: '2026-06-01' },
        { id: 'ss3', currencyCode: 'NGN', status: 'CLOSED', sessionDate: '2026-05-31' },
      ])),
    };
    admin = { listStaff: vi.fn().mockReturnValue(of([
      { id: 's9', displayName: 'Sam Ade', active: true },
      { id: 's8', displayName: 'Left Earlier', active: false },
    ])) };
    customers = { list: vi.fn().mockReturnValue(of({ content: [
      { id: 'c7', firstName: 'Adaeze', lastName: 'Okonkwo', externalId: 'CUST-000101' },
    ], totalElements: 1, totalPages: 1 })) };
    TestBed.configureTestingModule({
      imports: [GroupDetailComponent],
      providers: [
        provideRouter([]),
        { provide: GroupsService, useValue: svc },
        { provide: AdminService, useValue: admin },
        { provide: CustomerService, useValue: customers },
        { provide: AccountService, useValue: accounts },
        { provide: TellerService, useValue: tellers },
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => 'g1' } } } },
      ],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(GroupDetailComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('loads the group + members from the route id on init', () => {
    const c = make();
    expect(svc.getGroup).toHaveBeenCalledWith('g1');
    expect(svc.getGroupMembers).toHaveBeenCalledWith('g1');
    expect(c.group?.id).toBe('g1');
    expect(c.members).toHaveLength(1);
    expect(c.loading).toBe(false);
  });

  it('sets an error when loading fails', () => {
    svc.getGroup.mockReturnValue(throwError(() => new Error('x')));
    const c = make();
    expect(c.error).toBe('Failed to load group.');
    expect(c.loading).toBe(false);
  });

  describe('switchTab', () => {
    it('lazy-loads the group loans only once on the first visit to the tab', () => {
      const c = make();
      c.switchTab('glim');
      expect(svc.getGlimShares).toHaveBeenCalledWith('g1');
      expect(c.glim.map(l => l.loanId)).toEqual(['l9', 'l9']);
      c.switchTab('members');
      c.switchTab('glim');
      expect(svc.getGlimShares).toHaveBeenCalledTimes(1);
    });
  });

  describe('generateSheet', () => {
    it('is a no-op without a date', () => {
      const c = make();
      c.sheetDate = '';
      c.generateSheet();
      expect(svc.generateCollectionSheet).not.toHaveBeenCalled();
    });

    it('generates and stores the sheet', () => {
      const c = make();
      c.sheetDate = '2026-06-01';
      c.generateSheet();
      expect(svc.generateCollectionSheet).toHaveBeenCalledWith('g1', '2026-06-01');
      expect(c.sheet?.id).toBe('s1');
      expect(c.sheetLoading).toBe(false);
    });
  });

  it('a sheet that already exists for the date is loaded and shown (it failed silently)', () => {
    svc.generateCollectionSheet.mockReturnValue(throwError(() => ({ error: { errors: [{ code: 'SHEET_EXISTS' }] } })));
    const c = make();
    c.sheetDate = '2026-06-01';
    c.generateSheet();
    expect(svc.listCollectionSheets).toHaveBeenCalledWith('g1');
    expect(c.sheet?.id).toBe('s1');
    expect(c.sheetError).toBe('');
  });

  it('another refusal is shown in the server\'s words', () => {
    svc.generateCollectionSheet.mockReturnValue(throwError(() => ({ error: { errors: [{ code: 'X', message: 'Group not found' }] } })));
    const c = make();
    c.sheetDate = '2026-06-01';
    c.generateSheet();
    expect(c.sheetError).toBe('Group not found');
    expect(c.sheet).toBeNull();
  });

  it("the Group Loans tab lists each member's loan with a link to it", () => {
    const fixture = TestBed.createComponent(GroupDetailComponent);
    fixture.detectChanges();
    fixture.componentInstance.switchTab('glim');
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('#glim-title')?.textContent).toBe('Group Loans');
    const link = el.querySelector('tbody a') as HTMLAnchorElement;
    expect(link.textContent?.trim()).toBe('LN9');
    expect(link.getAttribute('href')).toBe('/operations/loans/l9');
  });

  it('a refused activation is shown (it failed silently)', () => {
    svc.activateGroup.mockReturnValue(throwError(() => new HttpErrorResponse({
      status: 409, error: { errors: [{ code: 'INVALID_GROUP_STATE', message: 'Only a pending group can be activated' }] },
    })));
    const c = make();
    c.activateGroup();
    expect(c.actionError).toBe('Only a pending group can be activated');
  });

  it('activateGroup replaces the loaded group', () => {
    const c = make();
    c.activateGroup();
    expect(svc.activateGroup).toHaveBeenCalledWith('g1');
    expect(c.group?.status).toBe('ACTIVE');
  });

  describe('members', () => {
    it('submitAddMember is a no-op without a customer id', () => {
      const c = make();
      c.newCustomerId = null;
      c.submitAddMember();
      expect(svc.addMember).not.toHaveBeenCalled();
    });

    it('submitAddMember adds and reloads members', () => {
      const c = make();
      c.openAddMember();
      c.newCustomerId = 'c2';
      c.submitAddMember();
      expect(svc.addMember).toHaveBeenCalledWith('g1', 'c2');
      expect(svc.getGroupMembers).toHaveBeenCalledTimes(2);
      expect(c.addMemberOpen).toBe(false);
      expect(c.group?.memberCount).toBe(1);
    });

    it("submitAddMember shows the backend's reason (e.g. already a member)", () => {
      svc.addMember.mockReturnValue(throwError(() => new HttpErrorResponse({
        status: 400, error: { errors: [{ code: 'MEMBER_EXISTS', message: 'Customer is already a member' }] },
      })));
      const c = make();
      c.newCustomerId = 'c2';
      c.submitAddMember();
      expect(c.memberError).toBe('Customer is already a member');
      expect(c.memberWorking).toBe(false);
    });

    it('removeMember drops the member from the list', () => {
      const c = make();
      c.group = group({ memberCount: 2 });
      c.members = [member({ customerId: 'c1' }), member({ customerId: 'c2' })];
      c.removeMember(c.members[0]);
      expect(svc.removeMember).toHaveBeenCalledWith('g1', 'c1');
      expect(c.members).toHaveLength(1);
      expect(c.members[0].customerId).toBe('c2');
      expect(c.group?.memberCount).toBe(1);
    });

    it('a failed removal says so (it failed silently)', () => {
      svc.removeMember.mockReturnValue(throwError(() => new Error('x')));
      const c = make();
      c.removeMember(member({ customerName: 'Jo Bloggs' }));
      expect(c.actionError).toBe('Failed to remove Jo Bloggs.');
    });

    it('searches customers on the server after typing stops, from 2 letters', () => {
      vi.useFakeTimers();
      try {
        const c = make();
        c.openAddMember();
        c.searchCustomers('a');
        vi.advanceTimersByTime(300);
        expect(customers.list).not.toHaveBeenCalled();
        c.searchCustomers('ada');
        vi.advanceTimersByTime(300);
        expect(customers.list).toHaveBeenCalledWith(0, 20, 'ada');
        expect(c.customerOptions).toEqual([{ value: 'c7', label: 'Adaeze Okonkwo', code: 'CUST-000101' }]);
      } finally {
        vi.useRealTimers();
      }
    });
  });

  describe('staff', () => {
    it('submitAssignStaff assigns and updates the group', () => {
      const c = make();
      c.openStaff();
      c.newStaffId = 's9';
      c.submitAssignStaff();
      expect(svc.assignStaff).toHaveBeenCalledWith('g1', 's9');
      expect(c.group?.staffId).toBe('s9');
      expect(c.staffOpen).toBe(false);
    });

    it("offers the active staff of the group's office (it took a pasted id)", () => {
      const c = make();
      c.openStaff();
      expect(admin.listStaff).toHaveBeenCalledWith('o1');
      expect(c.staffOptions).toEqual([{ value: 's9', label: 'Sam Ade' }]);
    });

    it('removeStaff is a no-op when no staff assigned', () => {
      const c = make();
      c.group = group({ staffId: null });
      c.removeStaff();
      expect(svc.unassignStaff).not.toHaveBeenCalled();
    });

    it('removeStaff unassigns when staff present', () => {
      const c = make();
      c.group = group({ staffId: 's9', staffName: 'Sam' });
      c.removeStaff();
      expect(svc.unassignStaff).toHaveBeenCalledWith('g1');
      expect(c.group?.staffId).toBeNull();
    });
  });

  describe('record collections (G1b-2)', () => {
    function withSheetToday() {
      const c = make();
      c.sheet = { ...sheet, meetingDate: c.today };
      return c;
    }

    it('opening the tab shows the sheet waiting to be saved, loaded once', () => {
      svc.listCollectionSheets.mockReturnValue(of([{ ...sheet, id: 'old', status: 'PROCESSED' }, sheet]));
      const c = make();
      c.switchTab('collection-sheet');
      expect(c.sheet?.id).toBe('s1');
      c.switchTab('members');
      c.switchTab('collection-sheet');
      expect(svc.listCollectionSheets).toHaveBeenCalledTimes(1);
    });

    it('a sheet is recorded only on its meeting day, while not saved', () => {
      const c = make();
      c.sheet = sheet;
      expect(c.canRecord).toBe(false);
      c.sheet = { ...sheet, meetingDate: c.today };
      expect(c.canRecord).toBe(true);
      c.sheet = { ...sheet, meetingDate: c.today, status: 'PROCESSED' };
      expect(c.canRecord).toBe(false);
    });

    it('opens with each line at its due amount, paid in cash, and lists the active desks', () => {
      const c = withSheetToday();
      c.openRecord();
      expect(c.lines.map(l => [l.amount, l.method])).toEqual([[100, 'CASH'], [50, 'CASH']]);
      expect(c.tellers.map(t => t.id)).toEqual(['t1']);
    });

    it('cash needs an open till in its currency before Review', () => {
      const c = withSheetToday();
      c.openRecord();
      expect(c.canReview).toBe(false);
      c.tellerId = 't1';
      c.onTellerChange();
      expect(c.sessionsForCash.map(s => s.id)).toEqual(['ss1']);
      c.sessionId = 'ss1';
      expect(c.canReview).toBe(true);
    });

    it('an account line offers the borrower\'s active accounts in the loan currency', () => {
      const c = withSheetToday();
      c.openRecord();
      const line = c.lines[1];
      line.method = 'ACCOUNT';
      c.onMethodChange(line);
      expect(accounts.list).toHaveBeenCalledWith(0, 100, 'c2');
      expect(line.accounts?.map(a => a.id)).toEqual(['a1']);
    });

    it('refuses more decimal places than the currency has', () => {
      const c = withSheetToday();
      c.openRecord();
      c.lines[0].amount = 10.005;
      expect(c.lineProblem(c.lines[0])).toContain('decimal');
      expect(c.canReview).toBe(false);
    });

    it('saves one line per loan: cash through the till, account from the chosen account, nothing paid as 0', () => {
      const c = withSheetToday();
      c.openRecord();
      c.lines[0].amount = 40;
      c.lines[1].method = 'ACCOUNT';
      c.onMethodChange(c.lines[1]);
      c.lines[1].accountId = 'a1';
      c.tellerId = 't1'; c.onTellerChange(); c.sessionId = 'ss1';
      c.review();
      expect(c.recordStep).toBe('review');
      expect(c.recordTotals).toEqual([{ currencyCode: 'NGN', cash: 40, account: 50, total: 90 }]);
      c.saveRecord();
      expect(svc.saveCollectionSheet).toHaveBeenCalledWith('s1', {
        lines: [
          { loanId: 'l1', amount: 40, paymentMethod: 'CASH' },
          { loanId: 'l2', amount: 50, paymentMethod: 'ACCOUNT', sourceAccountId: 'a1' },
        ],
        tellerSessionId: 'ss1',
      });
      expect(c.sheet?.status).toBe('PROCESSED');
      expect(c.recordOpen).toBe(false);
    });

    it('no till is sent when nothing is paid in cash; an unpaid line carries no method', () => {
      const c = withSheetToday();
      c.openRecord();
      c.lines[0].amount = 0;
      c.lines[1].amount = 0;
      c.review();
      c.saveRecord();
      expect(svc.saveCollectionSheet).toHaveBeenCalledWith('s1', { lines: [{ loanId: 'l1', amount: 0 }, { loanId: 'l2', amount: 0 }] });
    });

    it('each refused line shows its own reason and the dialog goes back to editing', () => {
      svc.saveCollectionSheet.mockReturnValue(throwError(() => new HttpErrorResponse({ status: 400, error: { errors: [
        { code: 'SHEET_LINES_INVALID', message: '1 line could not be saved; nothing was saved.', field: null },
        { code: 'INSUFFICIENT_FUNDS', message: 'Not enough money in the account', field: 'lines[1]' },
        { code: 'SESSION_NOT_OWNED', message: 'Not your till', field: 'tellerSessionId' },
      ] } })));
      const c = withSheetToday();
      c.openRecord();
      c.tellerId = 't1'; c.onTellerChange(); c.sessionId = 'ss1';
      c.review();
      c.saveRecord();
      expect(c.lines[1].error).toBe('Not enough money in the account');
      expect(c.lines[0].error).toBe('');
      expect(c.recordErrors).toEqual(['1 line could not be saved; nothing was saved.', 'Not your till']);
      expect(c.recordStep).toBe('edit');
      expect(c.recordOpen).toBe(true);
    });

    it('another refusal (the meeting day passed) is shown in the server\'s words', () => {
      svc.saveCollectionSheet.mockReturnValue(throwError(() => new HttpErrorResponse({ status: 409, error: { errors: [
        { code: 'SHEET_DATE_PASSED', message: 'The meeting day has passed', field: null },
      ] } })));
      const c = withSheetToday();
      c.openRecord();
      c.lines.forEach(l => l.amount = 0);
      c.review();
      c.saveRecord();
      expect(c.recordErrors).toEqual(['The meeting day has passed']);
    });

    it('deletes an unsaved sheet', () => {
      const c = withSheetToday();
      c.openDelete();
      c.confirmDelete();
      expect(svc.deleteCollectionSheet).toHaveBeenCalledWith('s1');
      expect(c.sheet).toBeNull();
      expect(c.deleteOpen).toBe(false);
    });

    it('a refused delete says why and keeps the sheet', () => {
      svc.deleteCollectionSheet.mockReturnValue(throwError(() => new HttpErrorResponse({ status: 409, error: { errors: [
        { code: 'SHEET_ALREADY_PROCESSED', message: 'The sheet has been saved', field: null },
      ] } })));
      const c = withSheetToday();
      c.openDelete();
      c.confirmDelete();
      expect(c.deleteError).toBe('The sheet has been saved');
      expect(c.sheet?.id).toBe('s1');
    });

    it('a saved line reads how it was paid', () => {
      const c = make();
      expect(c.paidBy({ ...sheet.items[0], paymentMethod: 'ACCOUNT' })).toBe('Account');
      expect(c.paidBy(sheet.items[0])).toBe('—');
    });
  });
});
