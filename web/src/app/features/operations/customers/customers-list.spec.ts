import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter, Router } from '@angular/router';
import { of, throwError } from 'rxjs';
import { CustomersListComponent } from './customers-list';
import { CustomerService } from './customer.service';

describe('CustomersListComponent', () => {
  let svc: { list: ReturnType<typeof vi.fn> };

  function page<T>(content: T[], totalElements: number) {
    return of({ content, totalElements, totalPages: 1, size: 20, number: 0 });
  }

  beforeEach(() => {
    svc = { list: vi.fn().mockReturnValue(page([{ id: 'c1', firstName: 'Jane', lastName: 'Doe', email: 'j@x', kycStatus: 'ACTIVE' }], 1)) };
    TestBed.configureTestingModule({
      imports: [CustomersListComponent],
      providers: [provideRouter([]), { provide: CustomerService, useValue: svc }],
    });
  });

  function render() {
    const fixture = TestBed.createComponent(CustomersListComponent);
    fixture.detectChanges();
    return { fixture, c: fixture.componentInstance, el: fixture.nativeElement as HTMLElement };
  }

  it('the grid asks for the first page with no search or filter on init', () => {
    render();
    expect(svc.list).toHaveBeenCalledWith(0, 20, undefined, undefined);
  });

  it('builds the columns; none sorts (the endpoint has no sort parameter)', () => {
    const { c } = render();
    expect(c.columns.map(x => x.colId)).toEqual(['customer', 'email', 'phone', 'kycStatus', 'createdAt', 'open']);
    expect(c.columns.filter(x => x.sortable)).toHaveLength(0);
  });

  it('onFilter gives the grid a new source with the status (so it restarts at page 1)', () => {
    const { c } = render();
    const before = c.source;
    c.onFilter('PENDING_KYC');
    expect(c.activeFilter).toBe('PENDING_KYC');
    expect(c.source).not.toBe(before);
    c.source({ page: 2, size: 20 }).subscribe();
    expect(svc.list).toHaveBeenLastCalledWith(2, 20, undefined, 'PENDING_KYC');
  });

  it('a search is debounced, then becomes the source together with the current filter', () => {
    vi.useFakeTimers();
    try {
      const { c } = render();
      c.onFilter('ACTIVE');
      const before = c.source;
      c.searchQuery = 'jane';
      c.onSearch('jane');
      expect(c.source).toBe(before);
      vi.advanceTimersByTime(300);
      expect(c.source).not.toBe(before);
      c.source({ page: 0, size: 20 }).subscribe();
      expect(svc.list).toHaveBeenLastCalledWith(0, 20, 'jane', 'ACTIVE');
    } finally {
      vi.useRealTimers();
    }
  });

  it('a filter change keeps the search text', () => {
    const { c } = render();
    c.searchQuery = 'doe';
    c.onFilter('CLOSED');
    c.source({ page: 0, size: 20 }).subscribe();
    expect(svc.list).toHaveBeenLastCalledWith(0, 20, 'doe', 'CLOSED');
  });

  it('the stat cards and tabs are toggle buttons that say which filter is on', () => {
    const { fixture, c, el } = render();
    c.onFilter('SUSPENDED');
    fixture.detectChanges();
    const pressed = Array.from(el.querySelectorAll('button[aria-pressed="true"]')).map(b => b.textContent?.trim());
    expect(pressed.length).toBe(2); // the "Suspended" stat card and the "Suspended" tab
    pressed.forEach(t => expect(t).toContain('Suspended'));
  });

  it('the search field is labelled', () => {
    const { el } = render();
    const input = el.querySelector('input[matInput]') as HTMLInputElement;
    expect(el.querySelector(`label[for="${input.id}"]`)?.textContent).toContain('Search by name or customer number');
  });

  it('each KYC stat card asks the server for its count (size 1) and shows the total', () => {
    svc.list.mockImplementation((_p: number, size: number, _q?: string, status?: string) =>
      size === 1 ? page([], { ACTIVE: 1200, PENDING_KYC: 7, SUSPENDED: 0, CLOSED: 3 }[status ?? ''] ?? 0)
                 : page([], 0));
    const { fixture, el } = render();
    for (const s of ['ACTIVE', 'PENDING_KYC', 'SUSPENDED', 'CLOSED']) {
      expect(svc.list).toHaveBeenCalledWith(0, 1, undefined, s);
    }
    fixture.detectChanges();
    const values = Array.from(el.querySelectorAll('.stat-value')).map(v => v.textContent?.trim());
    expect(values).toEqual(['1,200', '7', '0', '3']);
  });

  it('a count that fails to load stays "—"', () => {
    svc.list.mockImplementation((_p: number, size: number, _q?: string, status?: string) =>
      size === 1 && status === 'SUSPENDED' ? throwError(() => new Error('down')) : page([], 5));
    const { fixture, el } = render();
    fixture.detectChanges();
    const values = Array.from(el.querySelectorAll('.stat-value')).map(v => v.textContent?.trim());
    expect(values).toEqual(['5', '5', '—', '5']);
  });

  it('shows the total from the grid page report', () => {
    const { fixture, c, el } = render();
    c.onPage({ page: 0, size: 20, total: 1234, totalPages: 62, from: 1, to: 20 });
    fixture.detectChanges();
    expect(el.querySelector('.page-subtitle')?.textContent).toContain('1,234 total customers');
  });

  it('shows the grid error text when the load fails', () => {
    svc.list.mockReturnValue(throwError(() => new Error('x')));
    const { el } = render();
    expect(el.textContent).toContain('Failed to load customers.');
  });

  it('opening a row goes to that customer, relative to the list', () => {
    const { c } = render();
    const router = TestBed.inject(Router);
    const nav = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    c.open({ id: 'c9' } as never);
    expect(nav).toHaveBeenCalledWith(['c9'], { relativeTo: TestBed.inject(ActivatedRoute) });
  });

  describe('presentation helpers', () => {
    let c: CustomersListComponent;
    beforeEach(() => {
      c = TestBed.createComponent(CustomersListComponent).componentInstance;
    });

    it('initials uppercases the first letters', () => {
      expect(c.initials({ firstName: 'jane', lastName: 'doe' } as never)).toBe('JD');
    });

    it('kycVariant maps statuses to badge variants', () => {
      expect(c.kycVariant('ACTIVE')).toBe('success');
      expect(c.kycVariant('PENDING_KYC')).toBe('warning');
      expect(c.kycVariant('SUSPENDED')).toBe('error');
      expect(c.kycVariant('CLOSED')).toBe('neutral');
    });

    it('kycLabel humanises the status', () => {
      expect(c.kycLabel('PENDING_KYC')).toBe('Pending KYC');
      expect(c.kycLabel('ACTIVE')).toBe('Active');
    });
  });
});
