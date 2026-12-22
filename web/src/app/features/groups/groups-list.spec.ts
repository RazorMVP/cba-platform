import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter, Router } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { GroupsListComponent } from './groups-list';
import { GroupsService, Group } from './groups.service';
import { AdminService } from '../admin/admin.service';

type Svc = Record<'listGroups' | 'createGroup', ReturnType<typeof vi.fn>>;

function group(over: Partial<Group> = {}): Group {
  return {
    id: 'g1', name: 'Alpha Group', externalId: null, centerId: null, centerName: null,
    officeId: 'o1', officeName: 'HQ', staffId: null, staffName: null,
    status: 'ACTIVE', activationDate: '2026-01-01', memberCount: 4, ...over,
  };
}

describe('GroupsListComponent', () => {
  let svc: Svc;
  let admin: Record<'listOffices', ReturnType<typeof vi.fn>>;

  beforeEach(() => {
    svc = {
      listGroups: vi.fn().mockReturnValue(of([
        group(),
        group({ id: 'g2', name: 'Beta Circle', officeName: 'Ikeja', status: 'PENDING' }),
      ])),
      createGroup: vi.fn().mockReturnValue(of(group({ id: 'g3', name: 'New Group' }))),
    };
    admin = { listOffices: vi.fn().mockReturnValue(of([{ id: 'o1', name: 'HQ', externalId: 'HO-001' }])) };
    TestBed.configureTestingModule({
      imports: [GroupsListComponent],
      providers: [
        provideRouter([]),
        { provide: GroupsService, useValue: svc },
        { provide: AdminService, useValue: admin },
      ],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(GroupsListComponent);
    fixture.detectChanges();
    return { fixture, c: fixture.componentInstance };
  }

  it('loads groups and offices (as combobox options) on init', () => {
    const { c } = make();
    expect(c.groups).toHaveLength(2);
    expect(c.filtered).toHaveLength(2);
    expect(c.offices).toEqual([{ value: 'o1', label: 'HQ', code: 'HO-001' }]);
    expect(c.loading).toBe(false);
  });

  it('a failed load says so instead of showing an empty grid', () => {
    svc.listGroups.mockReturnValue(throwError(() => new Error('boom')));
    const { fixture, c } = make();
    expect(c.loadFailed).toBe(true);
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('Failed to load groups');
    expect(el.querySelector('app-data-grid')).toBeNull();
  });

  it('filters by status and by name or office', () => {
    const { c } = make();
    c.statusFilter = 'PENDING'; c.applyFilter();
    expect(c.filtered.map(g => g.id)).toEqual(['g2']);
    c.statusFilter = ''; c.searchQuery = 'ikeja'; c.applyFilter();
    expect(c.filtered.map(g => g.id)).toEqual(['g2']);
    expect(c.emptyText).toBe('No groups match your filter.');
  });

  it('opens a group under groups/:id', () => {
    const { c } = make();
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    c.open(group());
    expect(navigate).toHaveBeenCalledWith(['groups', 'g1'], { relativeTo: TestBed.inject(ActivatedRoute) });
  });

  it('creates a group and adds it to the list', () => {
    const { c } = make();
    c.openCreate();
    expect(c.showCreate).toBe(true);
    c.form = { name: 'New Group', officeId: 'o1' };
    c.submitCreate();
    expect(svc.createGroup).toHaveBeenCalledWith({ name: 'New Group', officeId: 'o1' });
    expect(c.groups).toHaveLength(3);
    expect(c.showCreate).toBe(false);
  });

  it('does nothing without a name and an office', () => {
    const { c } = make();
    c.openCreate();
    c.submitCreate();
    expect(svc.createGroup).not.toHaveBeenCalled();
  });

  it("shows the backend's reason when create is refused, and keeps the dialog open", () => {
    svc.createGroup.mockReturnValue(throwError(() => new HttpErrorResponse({
      status: 400, error: { errors: [{ code: 'X', message: 'Office not found' }] },
    })));
    const { c } = make();
    c.openCreate();
    c.form = { name: 'X', officeId: 'o1' };
    c.submitCreate();
    expect(c.createError).toBe('Office not found');
    expect(c.createWorking).toBe(false);
    expect(c.showCreate).toBe(true);
  });

  it('cannot be dismissed while saving', () => {
    const { c } = make();
    c.openCreate();
    c.createWorking = true;
    c.closeCreate();
    expect(c.showCreate).toBe(true);
  });
});
