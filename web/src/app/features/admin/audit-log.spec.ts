import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { OverlayContainer } from '@angular/cdk/overlay';
import { of, throwError } from 'rxjs';
import { AuditLogComponent } from './audit-log';
import { AdminService, AuditLog } from './admin.service';

type Svc = Record<'listAuditLogs', ReturnType<typeof vi.fn>>;

function log(over: Partial<AuditLog> = {}): AuditLog {
  return {
    id: 'a1', entityType: 'LOAN', entityId: 'l1', action: 'CREATE_LOAN',
    changedBy: 'admin', changedAt: '2026-01-01', ...over,
  };
}
function page(content: AuditLog[], totalElements: number, totalPages = 1) {
  return of({ content, totalElements, totalPages, size: 20, number: 0 });
}

describe('AuditLogComponent', () => {
  let svc: Svc;

  beforeEach(() => {
    svc = { listAuditLogs: vi.fn().mockReturnValue(page([log()], 1, 1)) };
    TestBed.configureTestingModule({
      imports: [AuditLogComponent],
      providers: [provideRouter([]), { provide: AdminService, useValue: svc }],
    });
  });

  function render() {
    const fixture = TestBed.createComponent(AuditLogComponent);
    fixture.detectChanges();
    return { fixture, c: fixture.componentInstance, el: fixture.nativeElement as HTMLElement };
  }

  it('the grid asks for the first page, newest first, on init', () => {
    render();
    expect(svc.listAuditLogs).toHaveBeenCalledWith(0, {}, 'changedAt,desc', 20);
  });

  it('builds the six columns, with Timestamp sortable and sorted descending', () => {
    const { c } = render();
    expect(c.columns.map(x => x.colId)).toEqual(['changedAt', 'entityType', 'entityId', 'action', 'changedBy', 'open']);
    const ts = c.columns[0];
    expect(ts.sortable).toBe(true);
    expect(ts.initialSort).toBe('desc');
    expect(c.columns.filter(x => x.sortable)).toHaveLength(1);
  });

  it('the page source passes page, size, the user sort and the applied filter to the service', () => {
    const { c } = render();
    c.pendingFilter = { entityType: 'LOAN', from: '2026-12-01' };
    c.applyFilter();
    c.source({ page: 2, size: 20, sort: 'changedAt,asc' }).subscribe();
    expect(svc.listAuditLogs).toHaveBeenLastCalledWith(2, { entityType: 'LOAN', from: '2026-12-01' }, 'changedAt,asc', 20);
  });

  it('applyFilter gives the grid a new source (so it restarts at page 1); the pending filter is copied', () => {
    const { c } = render();
    const before = c.source;
    c.pendingFilter = { entityType: 'LOAN' };
    c.applyFilter();
    expect(c.source).not.toBe(before);
    expect(c.filter).toEqual({ entityType: 'LOAN' });
    c.pendingFilter.entityType = 'USER';
    expect(c.filter.entityType).toBe('LOAN');
  });

  it('clearFilter empties both filters and resets the source', () => {
    const { c } = render();
    c.pendingFilter = { entityType: 'LOAN' };
    c.applyFilter();
    const filtered = c.source;
    c.clearFilter();
    expect(c.pendingFilter).toEqual({});
    expect(c.filter).toEqual({});
    expect(c.source).not.toBe(filtered);
  });

  it('shows the grid error text when the load fails', () => {
    svc.listAuditLogs.mockReturnValue(throwError(() => new Error('x')));
    const { el } = render();
    expect(el.textContent).toContain('Failed to load audit logs.');
  });

  it('shows the "of N" chip from the grid page report', () => {
    const { fixture, c, el } = render();
    c.onPage({ page: 1, size: 20, total: 45, totalPages: 3, from: 21, to: 40 });
    fixture.detectChanges();
    expect(el.querySelector('.count-chip')?.textContent).toContain('21–40 of 45');
  });

  it('a selected row opens in a side sheet; its close button closes it', () => {
    const { fixture, c } = render();
    const overlay = TestBed.inject(OverlayContainer).getContainerElement();
    c.openDetail(log({ newValues: '{"status":"APPROVED"}' }));
    fixture.detectChanges();
    const sheet = overlay.querySelector('[aria-label="Audit record"]');
    expect(sheet?.textContent).toContain('CREATE_LOAN');
    expect(sheet?.querySelector('.json-block')?.textContent).toContain('"status": "APPROVED"');

    overlay.querySelector<HTMLButtonElement>('.app-sheet__close')!.click();
    fixture.detectChanges();
    expect(c.selected).toBeNull();
    expect(overlay.querySelector('[aria-label="Audit record"]')).toBeNull();
  });

  it('prettyJson formats valid JSON and echoes invalid strings', () => {
    const { c } = render();
    expect(c.prettyJson('{"a":1}')).toBe('{\n  "a": 1\n}');
    expect(c.prettyJson('not-json')).toBe('not-json');
    expect(c.prettyJson()).toBe('');
  });

  it('actionVariant maps action prefixes', () => {
    const { c } = render();
    expect(c.actionVariant('CREATE_LOAN')).toBe('info');
    expect(c.actionVariant('APPROVE_X')).toBe('success');
    expect(c.actionVariant('DELETE_X')).toBe('error');
    expect(c.actionVariant('UPDATE_X')).toBe('warning');
    expect(c.actionVariant('SOMETHING')).toBe('neutral');
  });

  it('entityVariant maps entity types', () => {
    const { c } = render();
    expect(c.entityVariant('CUSTOMER')).toBe('primary');
    expect(c.entityVariant('LOAN')).toBe('warning');
    expect(c.entityVariant('GL_ACCOUNT')).toBe('info');
    expect(c.entityVariant('PAYMENT')).toBe('success');
    expect(c.entityVariant('USER')).toBe('neutral');
    expect(c.entityVariant('UNKNOWN')).toBe('neutral');
  });
});
