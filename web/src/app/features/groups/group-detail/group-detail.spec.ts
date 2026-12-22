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

type Svc = Record<
  'getGroup' | 'getGroupMembers' | 'getGlimShares' | 'generateCollectionSheet' | 'listCollectionSheets' |
  'activateGroup' | 'addMember' | 'removeMember' | 'assignStaff' | 'unassignStaff',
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
});
