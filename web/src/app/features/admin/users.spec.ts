import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { OverlayContainer } from '@angular/cdk/overlay';
import { of, throwError } from 'rxjs';
import { UsersComponent } from './users';
import { AdminService, PlatformUser } from './admin.service';

type Svc = Record<
  'listUsers' | 'listRoles' | 'listOffices' | 'listStaff' | 'createUser' | 'deleteUser' | 'enableUser'
  | 'disableUser' | 'linkUserStaff',
  ReturnType<typeof vi.fn>
>;

function user(over: Partial<PlatformUser> = {}): PlatformUser {
  return {
    id: 'u1', keycloakId: 'kc1', username: 'jdoe', firstName: 'Jane', lastName: 'Doe', email: 'j@d.com',
    officeId: 'o1', officeName: 'HQ', roles: ['ADMIN'], enabled: true, lastLoginAt: null,
    staffId: null, staffName: null, ...over,
  };
}

describe('UsersComponent', () => {
  let svc: Svc;

  beforeEach(() => {
    svc = {
      listUsers: vi.fn().mockReturnValue(of([user()])),
      listRoles: vi.fn().mockReturnValue(of([{ id: 'r1', name: 'ADMIN' }])),
      listOffices: vi.fn().mockReturnValue(of([{ id: 'o1', name: 'HQ' }])),
      listStaff: vi.fn().mockReturnValue(of([
        { id: 's1', displayName: 'Ada Cashier', active: true },
        { id: 's2', displayName: 'Ben Teller', active: true },
        { id: 's3', displayName: 'Old Staff', active: false },
      ])),
      linkUserStaff: vi.fn().mockReturnValue(of(user({ staffId: 's1', staffName: 'Ada Cashier' }))),
      createUser: vi.fn().mockReturnValue(of(user({ id: 'u2', username: 'new' }))),
      deleteUser: vi.fn().mockReturnValue(of(void 0)),
      enableUser: vi.fn().mockReturnValue(of(void 0)),
      disableUser: vi.fn().mockReturnValue(of(void 0)),
    };
    TestBed.configureTestingModule({
      imports: [UsersComponent],
      providers: [provideRouter([]), { provide: AdminService, useValue: svc }],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(UsersComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('loads users, roles and offices on init', () => {
    const c = make();
    expect(svc.listUsers).toHaveBeenCalled();
    expect(svc.listRoles).toHaveBeenCalled();
    expect(svc.listOffices).toHaveBeenCalled();
    expect(c.users).toHaveLength(1);
    expect(c.roles).toHaveLength(1);
    expect(c.offices).toHaveLength(1);
    expect(c.loading).toBe(false);
  });

  it('sets an error message when user loading fails', () => {
    svc.listUsers.mockReturnValue(throwError(() => new Error('boom')));
    const c = make();
    expect(c.error).toBe('Failed to load users.');
    expect(c.loading).toBe(false);
  });

  describe('filtered getter', () => {
    it('returns all users when query is empty', () => {
      const c = make();
      expect(c.filtered).toHaveLength(1);
    });
    it('matches on username, email and full name', () => {
      const c = make();
      c.users = [user({ username: 'alpha' }), user({ id: 'u2', username: 'beta', email: 'b@x.com' })];
      c.searchQuery = 'beta';
      expect(c.filtered).toHaveLength(1);
      c.searchQuery = 'b@x';
      expect(c.filtered).toHaveLength(1);
      c.searchQuery = 'Jane Doe';
      expect(c.filtered).toHaveLength(2);
    });
  });

  it('toggleRole adds then removes a role name', () => {
    const c = make();
    c.toggleRole('ADMIN');
    expect(c.selectedRoles).toEqual(['ADMIN']);
    c.toggleRole('ADMIN');
    expect(c.selectedRoles).toEqual([]);
  });

  describe('submitCreate', () => {
    it('does nothing when required fields are missing', () => {
      const c = make();
      c.openCreateModal();
      c.submitCreate();
      expect(svc.createUser).not.toHaveBeenCalled();
    });
    it('creates the user with the backend field names, roles by name and the staff record', () => {
      const c = make();
      c.openCreateModal();
      c.form = { username: 'new', firstName: 'N', lastName: 'U', email: 'n@u.com', password: 'pw',
                 roles: [], officeId: '', staffId: 's1' };
      c.selectedRoles = ['TELLER'];
      c.submitCreate();
      expect(svc.createUser).toHaveBeenCalledWith({ username: 'new', firstName: 'N', lastName: 'U', email: 'n@u.com',
        password: 'pw', roles: ['TELLER'], officeId: null, staffId: 's1' });
      expect(c.users).toHaveLength(2);
      expect(c.activeModal).toBeNull();
    });
    it('surfaces an error on failure', () => {
      svc.createUser.mockReturnValue(throwError(() => new Error('x')));
      const c = make();
      c.form = { username: 'new', firstName: 'N', lastName: 'U', email: 'n@u.com', password: 'pw',
                 roles: [], officeId: 'o1', staffId: '' };
      c.selectedRoles = ['ADMIN'];
      c.submitCreate();
      expect(c.modalError).toBe('Failed to create user.');
      expect(c.modalWorking).toBe(false);
    });
  });

  it('submitDelete removes the user', () => {
    const c = make();
    c.openDeleteModal(user());
    c.submitDelete();
    expect(svc.deleteUser).toHaveBeenCalledWith('u1');
    expect(c.users).toHaveLength(0);
    expect(c.activeModal).toBeNull();
  });

  it('toggleEnabled calls disable when enabled, enable when disabled, and flips the row', () => {
    const c = make();
    c.toggleEnabled(c.users[0]);
    expect(svc.disableUser).toHaveBeenCalledWith('u1');
    expect(c.users[0].enabled).toBe(false);
    c.toggleEnabled(c.users[0]);
    expect(svc.enableUser).toHaveBeenCalledWith('u1');
    expect(c.users[0].enabled).toBe(true);
  });

  describe('link staff (T.2)', () => {
    it('offers active staff not linked to another user', () => {
      const c = make();
      c.users = [user(), user({ id: 'u2', username: 'ben', staffId: 's2', staffName: 'Ben Teller' })];
      expect(c.staffChoices(c.users[0]).map(s => s.id)).toEqual(['s1']);
      expect(c.staffChoices(c.users[1]).map(s => s.id)).toEqual(['s1', 's2']);
    });
    it('links the picked staff record and shows it in the row', () => {
      const c = make();
      c.openStaffModal(c.users[0]);
      c.linkStaffId = 's1';
      c.submitStaffLink();
      expect(svc.linkUserStaff).toHaveBeenCalledWith('u1', 's1');
      expect(c.users[0].staffName).toBe('Ada Cashier');
      expect(c.activeModal).toBeNull();
    });
    it('sends null to unlink', () => {
      const c = make();
      c.openStaffModal(user({ staffId: 's1' }));
      c.linkStaffId = '';
      c.submitStaffLink();
      expect(svc.linkUserStaff).toHaveBeenCalledWith('u1', null);
    });
    it('explains STAFF_ALREADY_LINKED in plain words', () => {
      svc.linkUserStaff.mockReturnValue(throwError(() => ({ error: { errors: [{ code: 'STAFF_ALREADY_LINKED', message: 'x' }] } })));
      const c = make();
      c.openStaffModal(c.users[0]);
      c.linkStaffId = 's1';
      c.submitStaffLink();
      expect(c.modalError).toContain('already linked to another user');
      expect(c.activeModal).toBe('staff');
    });
  });

  it('closeModal respects the working flag', () => {
    const c = make();
    c.activeModal = 'create';
    c.modalWorking = true;
    c.closeModal();
    expect(c.activeModal).toBe('create');
    c.modalWorking = false;
    c.closeModal();
    expect(c.activeModal).toBeNull();
  });

  it('the create form opens in a dialog; Esc while saving keeps it open, otherwise closes it', () => {
    const fixture = TestBed.createComponent(UsersComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    const overlay = TestBed.inject(OverlayContainer).getContainerElement();
    const esc = () => document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));

    c.openCreateModal();
    fixture.detectChanges();
    const dialog = overlay.querySelector('[role="dialog"]');
    expect(dialog?.textContent).toContain('New Platform User');
    expect(dialog?.querySelectorAll('.form-input').length).toBeGreaterThan(0);

    c.modalWorking = true;
    esc();
    fixture.detectChanges();
    expect(overlay.querySelector('[role="dialog"]')).not.toBeNull();

    c.modalWorking = false;
    esc();
    fixture.detectChanges();
    expect(c.activeModal).toBeNull();
    expect(overlay.querySelector('[role="dialog"]')).toBeNull();
  });

  it('delete asks for confirmation in an alertdialog', () => {
    const fixture = TestBed.createComponent(UsersComponent);
    fixture.detectChanges();
    fixture.componentInstance.openDeleteModal(user());
    fixture.detectChanges();
    const overlay = TestBed.inject(OverlayContainer).getContainerElement();
    expect(overlay.querySelector('[role="alertdialog"]')?.textContent).toContain('jdoe');
  });

  it('roleNames joins names or falls back to a dash', () => {
    const c = make();
    expect(c.roleNames(user({ roles: ['ADMIN', 'TELLER'] }))).toBe('ADMIN, TELLER');
    expect(c.roleNames(user({ roles: [] }))).toBe('—');
  });
});
