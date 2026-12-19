import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter, Router } from '@angular/router';
import { of, throwError } from 'rxjs';
import { TellerListComponent } from './teller-list';
import { TellerService, Teller } from './teller.service';

type Svc = Record<'list' | 'create', ReturnType<typeof vi.fn>>;

function teller(over: Partial<Teller> = {}): Teller {
  return {
    id: 't1', name: 'Main Desk', branchCode: '001',
    status: 'ACTIVE', startDate: '2026-01-01', ...over,
  };
}

describe('TellerListComponent', () => {
  let svc: Svc;

  beforeEach(() => {
    svc = {
      list: vi.fn().mockReturnValue(of([
        teller(),
        teller({ id: 't2', name: 'Branch Two', branchCode: '002', status: 'INACTIVE' }),
      ])),
      create: vi.fn().mockReturnValue(of(teller({ id: 't3', name: 'New Desk', branchCode: '003' }))),
    };
    TestBed.configureTestingModule({
      imports: [TellerListComponent],
      providers: [provideRouter([]), { provide: TellerService, useValue: svc }],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(TellerListComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('loads tellers on init and renders without error', () => {
    const c = make();
    expect(svc.list).toHaveBeenCalled();
    expect(c.tellers).toHaveLength(2);
    expect(c.filtered).toHaveLength(2);
    expect(c.loading).toBe(false);
  });

  it('clears the loading flag even when the list errors', () => {
    svc.list.mockReturnValue(throwError(() => new Error('boom')));
    const fixture = TestBed.createComponent(TellerListComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    expect(c.loading).toBe(false);
    expect(c.tellers).toHaveLength(0);
    // A failed load says so; it used to show "No teller desks configured yet."
    expect(c.loadFailed).toBe(true);
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('Failed to load tellers');
    expect(el.querySelector('app-data-grid')).toBeNull();
  });

  it('builds the columns; the whole list is loaded, so they sort in the browser', () => {
    const c = make();
    expect(c.columns.map(x => x.colId)).toEqual(['name', 'branchCode', 'startDate', 'endDate', 'status', 'open']);
    expect(c.columns.filter(x => x.sortable).map(x => x.colId)).toEqual(['name', 'branchCode', 'startDate', 'endDate', 'status']);
  });

  it('the search and status filters are labelled fields', () => {
    const fixture = TestBed.createComponent(TellerListComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const input = el.querySelector('input[matInput]') as HTMLInputElement;
    expect(el.querySelector(`label[for="${input.id}"]`)?.textContent).toContain('Search by name or branch');
    const select = el.querySelector('mat-select') as HTMLElement;
    expect(select.getAttribute('aria-labelledby')).toBeTruthy();
    expect(el.querySelector('select')).toBeNull();
  });

  it('the empty text says whether a filter hides everything or there is nothing yet', () => {
    const c = make();
    expect(c.emptyText).toBe('No teller desks configured yet.');
    c.statusFilter = 'CLOSED';
    expect(c.emptyText).toBe('No tellers match your filter.');
  });

  it('opening a row goes to the teller, relative to the list', () => {
    const c = make();
    const nav = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    c.open(teller({ id: 't9' }));
    expect(nav).toHaveBeenCalledWith(['t9'], { relativeTo: TestBed.inject(ActivatedRoute) });
  });

  describe('filtering', () => {
    it('filters by search query across name and branch code', () => {
      const c = make();
      c.searchQuery = 'branch';
      c.applyFilter();
      expect(c.filtered.map(t => t.id)).toEqual(['t2']);

      c.searchQuery = '001';
      c.applyFilter();
      expect(c.filtered.map(t => t.id)).toEqual(['t1']);
    });

    it('filters by status', () => {
      const c = make();
      c.statusFilter = 'INACTIVE';
      c.applyFilter();
      expect(c.filtered.map(t => t.id)).toEqual(['t2']);
    });

    it('an empty filter returns everything', () => {
      const c = make();
      c.searchQuery = '';
      c.statusFilter = '';
      c.applyFilter();
      expect(c.filtered).toHaveLength(2);
    });
  });

  describe('create modal', () => {
    it('openCreateModal seeds a blank form with today as start date', () => {
      const c = make();
      c.openCreateModal();
      expect(c.showCreateModal).toBe(true);
      expect(c.form.name).toBe('');
      expect(c.form.branchCode).toBe('');
      expect(c.form.startDate).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    });

    it('the start date is today in Lagos even at 00:30 (it was the UTC date, a day early)', () => {
      const env = (globalThis as unknown as { process: { env: Record<string, string | undefined> } }).process.env;
      const tz = env['TZ'];
      env['TZ'] = 'Africa/Lagos';
      vi.useFakeTimers({ toFake: ['Date'] });
      try {
        vi.setSystemTime(new Date('2026-12-14T23:30:00Z')); // 00:30 on 15 Dec in Lagos
        const c = make();
        c.openCreateModal();
        expect(c.form.startDate).toBe('2026-12-15');
      } finally {
        vi.useRealTimers();
        if (tz === undefined) delete env['TZ']; else env['TZ'] = tz;
      }
    });

    it('the dialog is app-dialog with labelled Material fields and a DD/MM/YYYY start date', () => {
      const fixture = TestBed.createComponent(TellerListComponent);
      fixture.detectChanges();
      fixture.componentInstance.openCreateModal();
      fixture.detectChanges();
      const dialog = document.querySelector('[role="dialog"]') as HTMLElement;
      expect(dialog).toBeTruthy();
      const labels = Array.from(dialog.querySelectorAll('mat-label')).map(l => l.textContent?.trim());
      expect(labels).toEqual(expect.arrayContaining(['Name', 'Branch Code', 'Start Date', 'Description (optional)']));
      expect(dialog.querySelector('input[type="date"]')).toBeNull();
      expect(dialog.querySelector('app-date-input')).toBeTruthy();
      document.querySelectorAll('.cdk-overlay-container').forEach(n => (n.innerHTML = ''));
    });

    it('submitCreate is a no-op when required fields are missing', () => {
      const c = make();
      c.form = { name: '', branchCode: '001', startDate: '2026-01-01' };
      c.submitCreate();
      expect(svc.create).not.toHaveBeenCalled();
    });

    it('submitCreate posts the form, appends the result and closes', () => {
      const c = make();
      c.openCreateModal();
      c.form = { name: 'New Desk', branchCode: '003', startDate: '2026-01-01' };
      c.submitCreate();
      expect(svc.create).toHaveBeenCalledWith(c.form);
      expect(c.tellers.map(t => t.id)).toContain('t3');
      expect(c.filtered.map(t => t.id)).toContain('t3');
      expect(c.showCreateModal).toBe(false);
      expect(c.createWorking).toBe(false);
    });

    it('submitCreate surfaces an error and keeps the modal open on failure', () => {
      svc.create.mockReturnValue(throwError(() => new Error('boom')));
      const c = make();
      c.openCreateModal();
      c.form = { name: 'New Desk', branchCode: '003', startDate: '2026-01-01' };
      c.submitCreate();
      expect(c.createError).toContain('Failed to create teller');
      expect(c.createWorking).toBe(false);
    });

    it('closeCreateModal does nothing while creating', () => {
      const c = make();
      c.showCreateModal = true;
      c.createWorking = true;
      c.closeCreateModal();
      expect(c.showCreateModal).toBe(true);
      c.createWorking = false;
      c.closeCreateModal();
      expect(c.showCreateModal).toBe(false);
    });
  });

  it('statusVariant maps statuses to badge variants', () => {
    const c = make();
    expect(c.statusVariant('ACTIVE')).toBe('success');
    expect(c.statusVariant('INACTIVE')).toBe('warning');
    expect(c.statusVariant('CLOSED')).toBe('neutral');
    expect(c.statusLabel('ACTIVE')).toBe('Active');
    expect(c.statusLabel('')).toBe('All statuses');
  });
});
