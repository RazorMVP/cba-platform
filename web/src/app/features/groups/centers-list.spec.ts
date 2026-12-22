import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter, Router } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { CentersListComponent } from './centers-list';
import { GroupsService, Center } from './groups.service';
import { AdminService } from '../admin/admin.service';

type Svc = Record<'listCenters' | 'createCenter', ReturnType<typeof vi.fn>>;

function center(over: Partial<Center> = {}): Center {
  return {
    id: 'c1', name: 'Alpha Center', externalId: null, officeId: 'o1', officeName: 'HQ',
    staffId: null, staffName: null, status: 'ACTIVE', activationDate: '2026-01-01',
    meetingDayOfWeek: 'TUESDAY', groupCount: 2, ...over,
  };
}

describe('CentersListComponent', () => {
  let svc: Svc;
  let admin: Record<'listOffices', ReturnType<typeof vi.fn>>;

  beforeEach(() => {
    svc = {
      listCenters: vi.fn().mockReturnValue(of([
        center(),
        center({ id: 'c2', name: 'Beta Center', officeName: 'Ikeja', status: 'PENDING' }),
      ])),
      createCenter: vi.fn().mockReturnValue(of(center({ id: 'c3', name: 'New Center' }))),
    };
    admin = { listOffices: vi.fn().mockReturnValue(of([{ id: 'o1', name: 'HQ', externalId: 'HO-001' }])) };
    TestBed.configureTestingModule({
      imports: [CentersListComponent],
      providers: [
        provideRouter([]),
        { provide: GroupsService, useValue: svc },
        { provide: AdminService, useValue: admin },
      ],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(CentersListComponent);
    fixture.detectChanges();
    return { fixture, c: fixture.componentInstance };
  }

  it('loads groups and offices (as combobox options) on init', () => {
    const { c } = make();
    expect(c.centers).toHaveLength(2);
    expect(c.filtered).toHaveLength(2);
    expect(c.offices).toEqual([{ value: 'o1', label: 'HQ', code: 'HO-001' }]);
    expect(c.loading).toBe(false);
  });

  it('a failed load says so instead of showing an empty grid', () => {
    svc.listCenters.mockReturnValue(throwError(() => new Error('boom')));
    const { fixture, c } = make();
    expect(c.loadFailed).toBe(true);
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('Failed to load centers');
    expect(el.querySelector('app-data-grid')).toBeNull();
  });

  it('filters by status and by name or office', () => {
    const { c } = make();
    c.statusFilter = 'PENDING'; c.applyFilter();
    expect(c.filtered.map(x => x.id)).toEqual(['c2']);
    c.statusFilter = ''; c.searchQuery = 'ikeja'; c.applyFilter();
    expect(c.filtered.map(x => x.id)).toEqual(['c2']);
    expect(c.emptyText).toBe('No centers match your filter.');
  });

  it('opens a center under centers/:id', () => {
    const { c } = make();
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    c.open(center());
    expect(navigate).toHaveBeenCalledWith(['c1'], { relativeTo: TestBed.inject(ActivatedRoute) });
  });

  it('creates a center and adds it to the list', () => {
    const { c } = make();
    c.openCreate();
    expect(c.showCreate).toBe(true);
    c.form = { name: 'New Center', officeId: 'o1' };
    c.submitCreate();
    expect(svc.createCenter).toHaveBeenCalledWith({ name: 'New Center', officeId: 'o1' });
    expect(c.centers).toHaveLength(3);
    expect(c.showCreate).toBe(false);
  });

  it('does nothing without a name and an office', () => {
    const { c } = make();
    c.openCreate();
    c.submitCreate();
    expect(svc.createCenter).not.toHaveBeenCalled();
  });

  it("shows the backend's reason when create is refused, and keeps the dialog open", () => {
    svc.createCenter.mockReturnValue(throwError(() => new HttpErrorResponse({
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
