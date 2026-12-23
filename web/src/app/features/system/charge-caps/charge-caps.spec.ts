import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { ChargeCapsComponent, chargeCapError } from './charge-caps';
import { ChargeCap, SystemService } from '../system.service';
import { provideBankCurrency } from '../../../core/currency/bank-currency.testing';

type Svc = Record<
  'listChargeCaps' | 'createChargeCap' | 'updateChargeCap' | 'deleteChargeCap',
  ReturnType<typeof vi.fn>
>;

function cap(over: Partial<ChargeCap> = {}): ChargeCap {
  return {
    id: 'cc1',
    category: 'MANAGEMENT_FEE',
    currencyScope: 'ANY',
    maxPercent: 1,
    graceDays: null,
    effectiveFrom: '2020-01-01',
    effectiveTo: null,
    source: 'CBN Guide to Charges 2020, §2.2.1',
    inForce: true,
    editable: false,
    ...over,
  };
}

const PENAL = cap({
  id: 'cc2', category: 'PENAL_CHARGE', currencyScope: 'LOCAL', graceDays: 7,
  source: 'CBN Guide to Charges 2020, §2.1.9',
});
const LATER = cap({ id: 'cc3', maxPercent: 0.75, effectiveFrom: '2099-01-01', inForce: false, editable: true });
const ENDED = cap({ id: 'cc4', effectiveTo: '2021-12-31', inForce: false, editable: false });

describe('ChargeCapsComponent', () => {
  let svc: Svc;

  beforeEach(() => {
    svc = {
      listChargeCaps: vi.fn().mockReturnValue(of([cap(), PENAL, LATER, ENDED])),
      createChargeCap: vi.fn().mockReturnValue(of(LATER)),
      updateChargeCap: vi.fn().mockReturnValue(of(cap())),
      deleteChargeCap: vi.fn().mockReturnValue(of(void 0)),
    };
    TestBed.configureTestingModule({
      imports: [ChargeCapsComponent],
      providers: [provideBankCurrency('NGN'), { provide: SystemService, useValue: svc }],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(ChargeCapsComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('shows the rules in force first, every rule on request, each column in words', () => {
    const c = make();
    expect(c.rows.map((r) => r.id)).toEqual(['cc1', 'cc2']);
    expect(c.inForceCount).toBe(2);
    const penal = c.rows[1];
    expect(penal.feeType).toBe('Penal charge');
    expect(penal.currency).toBe('Bank currency (NGN)');
    expect(penal.maximum).toBe("1% a month of the unpaid amount, after 7 days' grace");
    expect(c.rows[0].maximum).toBe('1% of the principal disbursed');
    expect(c.rows[0].dates).toBe('From 1\u00a0Jan\u00a02020');

    c.setView('all');
    expect(c.rows.map((r) => r.id)).toEqual(['cc1', 'cc2', 'cc3', 'cc4']);
    expect(c.rows[3].dates).toBe('1\u00a0Jan\u00a02020 – 31\u00a0Dec\u00a02021');
  });

  it('says why the list is empty when it can\'t be read', () => {
    svc.listChargeCaps.mockReturnValue(throwError(() => new Error('x')));
    const c = make();
    expect(c.loading).toBe(false);
    expect(c.loadError).toContain('could not be loaded');
  });

  it('status and actions follow the rule: in force → End; later → Edit/Delete; ended → nothing', () => {
    const c = make();
    expect(c.statusOf(cap())).toEqual({ label: 'In force', variant: 'success' });
    expect(c.statusOf(LATER)).toEqual({ label: 'Starts later', variant: 'info' });
    expect(c.statusOf(ENDED)).toEqual({ label: 'Ended', variant: 'neutral' });
    expect(c.canEnd(cap())).toBe(true);
    expect(c.canEnd(LATER)).toBe(false);
    expect(c.canEnd(ENDED)).toBe(false);
    expect([cap(), LATER, ENDED].map((x) => c.actionWord(x))).toEqual(['End', 'Edit', '']);
  });

  it('a row opens by click or Enter: later → edit, in force → end, ended → nothing', () => {
    const c = make();
    c.openRow(LATER);
    expect(c.dialog).toBe('rule');
    expect(c.target).toBe(LATER);
    c.dialog = null;
    c.openRow(cap());
    expect(c.dialog).toBe('end');
    c.dialog = null;
    c.openRow(ENDED);
    expect(c.dialog).toBeNull();
  });

  it('a new rule starts today on the bank currency; a penal rule gets 7 grace days, a fee rule none', () => {
    const c = make();
    c.openNew();
    expect(c.form.currencyScope).toBe('LOCAL');
    expect(c.form.effectiveFrom).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    c.form.category = 'PENAL_CHARGE';
    c.onCategoryChange();
    expect(c.form.graceDays).toBe(7);
    c.form.category = 'COMMITMENT_FEE';
    c.onCategoryChange();
    expect(c.form.graceDays).toBeNull();
  });

  it('adds a rule with exactly what was typed, then shows every rule when it starts later', () => {
    const c = make();
    c.openNew();
    expect(c.formReady).toBe(false);
    c.form = {
      category: 'MANAGEMENT_FEE', currencyScope: 'ANY', maxPercent: 0.75, graceDays: 5,
      effectiveFrom: '2099-01-01', effectiveTo: '', source: '  Board policy  ',
    } as typeof c.form;
    expect(c.formReady).toBe(true);
    c.saveRule();
    expect(svc.createChargeCap).toHaveBeenCalledWith({
      category: 'MANAGEMENT_FEE', currencyScope: 'ANY', maxPercent: 0.75, graceDays: null,
      effectiveFrom: '2099-01-01', effectiveTo: null, source: 'Board policy',
    });
    expect(c.dialog).toBeNull();
    expect(c.view).toBe('all');
  });

  it('edits a rule not yet in force in full', () => {
    const c = make();
    c.openEdit(LATER);
    c.form.maxPercent = 0.8;
    c.saveRule();
    expect(svc.updateChargeCap).toHaveBeenCalledWith('cc3', expect.objectContaining({ maxPercent: 0.8 }));
  });

  it('ends a rule by sending it unchanged but for its end date', () => {
    const c = make();
    c.openEnd(PENAL);
    expect(c.endDate).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    c.endDate = '2099-06-30';
    c.saveEnd();
    expect(svc.updateChargeCap).toHaveBeenCalledWith('cc2', {
      category: 'PENAL_CHARGE', currencyScope: 'LOCAL', maxPercent: 1, graceDays: 7,
      effectiveFrom: '2020-01-01', effectiveTo: '2099-06-30', source: 'CBN Guide to Charges 2020, §2.1.9',
    });
  });

  it('deletes a rule not yet in force; a refusal keeps the dialog open with the reason', () => {
    const c = make();
    c.askDelete(LATER);
    c.delete();
    expect(svc.deleteChargeCap).toHaveBeenCalledWith('cc3');
    expect(c.dialog).toBeNull();

    svc.updateChargeCap.mockReturnValue(throwError(() => new HttpErrorResponse({
      status: 409, error: { errors: [{ code: 'CHARGE_CAP_IN_FORCE', message: 'Only its end date can change.' }] },
    })));
    c.openEnd(cap());
    c.saveEnd();
    expect(c.dialog).toBe('end');
    expect(c.formError).toBe('Only its end date can change.');
    expect(c.saving).toBe(false);
  });

  it('Esc and the backdrop do nothing while a save is in flight', () => {
    const c = make();
    c.openNew();
    c.saving = true;
    c.dismiss();
    expect(c.dialog).toBe('rule');
  });

  it('chargeCapError: a 403 is about the role; otherwise the backend\'s message, else the fallback', () => {
    expect(chargeCapError(new HttpErrorResponse({ status: 403 }), 'x')).toContain('Only administrators');
    expect(chargeCapError(new HttpErrorResponse({ status: 500 }), 'fallback')).toBe('fallback');
  });

  it('without the bank currency, LOCAL still reads in words', () => {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      imports: [ChargeCapsComponent],
      providers: [provideBankCurrency(null), { provide: SystemService, useValue: svc }],
    });
    const c = make();
    expect(c.scopeLabel('LOCAL')).toBe('Bank currency');
    expect(c.scopeLabel('FOREIGN')).toBe('Foreign currency');
    expect(c.scopeLabel('ANY')).toBe('Any currency');
  });
});
