import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { OverlayContainer } from '@angular/cdk/overlay';
import { of, throwError } from 'rxjs';
import { AuditLogComponent, reasonIdOf } from './audit-log';
import { AdminService, AuditLog, DecisionReason } from './admin.service';

type Svc = Record<'listAuditLogs' | 'getDecisionReason' | 'redactDecisionReason', ReturnType<typeof vi.fn>>;

function log(over: Partial<AuditLog> = {}): AuditLog {
  return {
    id: 'a1', entityType: 'LOAN', entityId: 'l1', action: 'CREATE_LOAN',
    changedBy: 'admin', changedAt: '2026-01-01', ...over,
  };
}
function dr(over: Partial<DecisionReason> = {}): DecisionReason {
  return {
    id: 'r1', entityType: 'LOAN', entityId: 'l1', action: 'REJECTED', reason: 'Duplicate application',
    givenBy: 'teller1', givenAt: '2026-12-17T09:00:00Z', redacted: false, ...over,
  };
}
function page(content: AuditLog[], totalElements: number, totalPages = 1) {
  return of({ content, totalElements, totalPages, size: 20, number: 0 });
}

describe('AuditLogComponent', () => {
  let svc: Svc;

  beforeEach(() => {
    svc = {
      listAuditLogs: vi.fn().mockReturnValue(page([log()], 1, 1)),
      getDecisionReason: vi.fn().mockReturnValue(of(dr())),
      redactDecisionReason: vi.fn(),
    };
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
  describe('decision reason', () => {
    const withReason = () => log({ action: 'REJECTED', newValues: '{"status":"REJECTED","reasonId":"r1"}' });

    function openWith(row: AuditLog) {
      const r = render();
      r.c.openDetail(row);
      r.fixture.detectChanges();
      const overlay = TestBed.inject(OverlayContainer).getContainerElement();
      return { ...r, overlay };
    }

    it('reasonIdOf reads reasonId from the new values, and nothing else', () => {
      expect(reasonIdOf('{"reasonId":"r1"}')).toBe('r1');
      expect(reasonIdOf('{"reasonId":null}')).toBeNull();
      expect(reasonIdOf('{"status":"X"}')).toBeNull();
      expect(reasonIdOf('"text"')).toBeNull();
      expect(reasonIdOf('not json')).toBeNull();
      expect(reasonIdOf(undefined)).toBeNull();
    });

    it('an entry without reasonId shows no Reason block and asks for nothing', () => {
      const { overlay } = openWith(log({ newValues: '{"status":"APPROVED"}' }));
      expect(svc.getDecisionReason).not.toHaveBeenCalled();
      expect(overlay.querySelector('.reason-section')).toBeNull();
    });

    it('an entry with reasonId fetches the reason and shows its text and who gave it', () => {
      const { overlay } = openWith(withReason());
      expect(svc.getDecisionReason).toHaveBeenCalledWith('r1');
      const section = overlay.querySelector('.reason-section')!;
      expect(section.querySelector('.reason-text')?.textContent).toContain('Duplicate application');
      expect(section.textContent).toContain('teller1');
      expect(section.querySelector('button')?.textContent).toContain('Redact');
    });

    it('a redacted reason shows who redacted it and why, without text or a Redact button', () => {
      svc.getDecisionReason.mockReturnValue(of(dr({
        reason: null, redacted: true, redactedAt: '2026-12-17T10:00:00Z', redactedBy: 'dpo',
        redactionBasis: 'DATA_SUBJECT_REQUEST', redactionReference: 'DSR-14',
      })));
      const { overlay } = openWith(withReason());
      const section = overlay.querySelector('.reason-section')!;
      expect(section.querySelector('.reason-text')).toBeNull();
      expect(section.querySelector('.reason-redacted')?.textContent)
        .toMatch(/Redacted on .* by dpo\s+\(Data subject request, DSR-14\)/);
      expect(section.querySelector('button')).toBeNull();
    });

    it('a 403 says only administrators can read reasons', () => {
      svc.getDecisionReason.mockReturnValue(throwError(() => ({ status: 403 })));
      const { overlay } = openWith(withReason());
      expect(overlay.querySelector('.reason-error')?.textContent).toContain('Only administrators');
    });

    it('a late answer for an entry that is no longer open is ignored', () => {
      const { c, fixture } = openWith(withReason());
      svc.getDecisionReason.mockReturnValue(of(dr({ id: 'r9', reason: 'other' })));
      c.openDetail(log({ id: 'a2', newValues: '{"reasonId":"r2"}' }));
      fixture.detectChanges();
      expect(c.reason).toBeNull();
    });

    it('Redact sends the basis and reference, then shows the redacted record in place', () => {
      svc.redactDecisionReason.mockReturnValue(of(dr({
        reason: null, redacted: true, redactedAt: '2026-12-17T10:00:00Z', redactedBy: 'admin',
        redactionBasis: 'RECORDED_IN_ERROR',
      })));
      const { c, fixture, overlay } = openWith(withReason());
      c.openRedact();
      fixture.detectChanges();
      const dialog = overlay.querySelector('[role="alertdialog"]')!;
      expect(dialog.textContent).toContain('Redact reason');
      const submit = Array.from(dialog.querySelectorAll<HTMLButtonElement>('button'))
        .find(b => b.textContent?.includes('Redact') && b.classList.contains('btn-danger'))!;
      expect(submit.disabled).toBe(true);      // no basis yet

      c.redactBasis = 'RECORDED_IN_ERROR';
      c.redactReference = '  TCK-7  ';
      c.submitRedact();
      fixture.detectChanges();
      expect(svc.redactDecisionReason).toHaveBeenCalledWith('r1', 'RECORDED_IN_ERROR', 'TCK-7');
      expect(c.redactOpen).toBe(false);
      expect(overlay.querySelector('.reason-redacted')?.textContent).toContain('Recorded in error');
    });

    it('an empty reference is not sent', () => {
      svc.redactDecisionReason.mockReturnValue(of(dr({ reason: null, redacted: true })));
      const { c } = openWith(withReason());
      c.openRedact();
      c.redactBasis = 'DPO_INSTRUCTION';
      c.submitRedact();
      expect(svc.redactDecisionReason).toHaveBeenCalledWith('r1', 'DPO_INSTRUCTION', undefined);
    });

    it('a reference with spaces or other characters is refused before sending', () => {
      const { c } = openWith(withReason());
      c.openRedact();
      c.redactBasis = 'DPO_INSTRUCTION';
      c.redactReference = 'Mrs Okafor asked';
      expect(c.referenceInvalid).toBe(true);
      c.submitRedact();
      expect(svc.redactDecisionReason).not.toHaveBeenCalled();
    });

    it('a refusal keeps the dialog open with the server message', () => {
      svc.redactDecisionReason.mockReturnValue(throwError(() => ({
        status: 409, error: { errors: [{ code: 'ALREADY_REDACTED', message: 'This reason is already redacted' }] },
      })));
      const { c, fixture, overlay } = openWith(withReason());
      c.openRedact();
      c.redactBasis = 'DPO_INSTRUCTION';
      c.submitRedact();
      fixture.detectChanges();
      expect(c.redactOpen).toBe(true);
      expect(overlay.querySelector('[role="alertdialog"] .modal__error')?.textContent)
        .toContain('already redacted');
    });

    it('closing the sheet forgets the reason and closes the dialog', () => {
      const { c } = openWith(withReason());
      c.openRedact();
      c.closeDetail();
      expect(c.reason).toBeNull();
      expect(c.reasonState).toBe('none');
      expect(c.redactOpen).toBe(false);
    });
  });
});
