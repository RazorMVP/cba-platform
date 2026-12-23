import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { ChargesComponent, chargeError } from './charges';
import { ProductService, ChargeDefinition } from '../product.service';
import { provideBankCurrency } from '../../../core/currency/bank-currency.testing';

type Svc = Record<'listCharges' | 'createCharge' | 'updateCharge' | 'deleteCharge', ReturnType<typeof vi.fn>>;

function charge(over: Partial<ChargeDefinition> = {}): ChargeDefinition {
  return {
    id: 'ch1', name: 'Processing Fee', currencyCode: 'USD',
    chargeAppliesTo: 'LOAN', chargeTimeType: 'DISBURSEMENT', chargeCalculation: 'FLAT',
    amount: 25, active: true, penalty: false, createdAt: '2026-01-01', ...over,
  };
}

function pageOf(content: ChargeDefinition[], totalElements = content.length, totalPages = 1) {
  return of({ content, totalElements, totalPages, size: 20, number: 0 });
}

const stop = { stopPropagation: vi.fn() } as unknown as Event;

describe('ChargesComponent', () => {
  let svc: Svc;

  beforeEach(() => {
    svc = {
      listCharges: vi.fn().mockReturnValue(pageOf([charge()])),
      createCharge: vi.fn().mockReturnValue(of(charge({ id: 'ch2' }))),
      updateCharge: vi.fn().mockReturnValue(of(charge({ id: 'ch1', name: 'Edited' }))),
      deleteCharge: vi.fn().mockReturnValue(of(void 0)),
    };
    TestBed.configureTestingModule({
      imports: [ChargesComponent],
      providers: [provideBankCurrency(), provideRouter([]), { provide: ProductService, useValue: svc }],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(ChargesComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('loads the first page on init (no appliesTo filter)', () => {
    const c = make();
    expect(svc.listCharges).toHaveBeenCalledWith(0, 20, undefined);
    expect(c.charges).toHaveLength(1);
    expect(c.total).toBe(1);
    expect(c.loading).toBe(false);
  });

  it('clears loading on error', () => {
    svc.listCharges.mockReturnValue(throwError(() => new Error('x')));
    const c = make();
    expect(c.loading).toBe(false);
  });

  it('onFilterChange resets to page 0 and passes the appliesTo filter', () => {
    const c = make();
    c.page = 2;
    c.filterApplies = 'SAVINGS';
    c.onFilterChange();
    expect(c.page).toBe(0);
    expect(svc.listCharges).toHaveBeenLastCalledWith(0, 20, 'SAVINGS');
  });

  describe('pagination', () => {
    let c: ChargesComponent;
    beforeEach(() => {
      // echo a stable total across reloads (next/prevPage re-call load)
      svc.listCharges.mockReturnValue(pageOf([charge()], 50, 3));
      c = make(); // load() sets total=50, totalPages=3
    });

    it('startRow / endRow compute the window', () => {
      c.page = 0;
      expect(c.startRow).toBe(1);
      expect(c.endRow).toBe(20);
      c.page = 2;
      expect(c.startRow).toBe(41);
      expect(c.endRow).toBe(50);
    });

    it('startRow is 0 with no rows', () => {
      c.total = 0;
      expect(c.startRow).toBe(0);
    });

    it('nextPage advances and reloads, never past the last page', () => {
      c.page = 0;
      c.nextPage(); expect(c.page).toBe(1);
      c.nextPage(); expect(c.page).toBe(2);
      c.nextPage(); expect(c.page).toBe(2);
      expect(svc.listCharges).toHaveBeenLastCalledWith(2, 20, undefined);
    });

    it('prevPage decrements and reloads, never below 0', () => {
      c.page = 1;
      c.prevPage(); expect(c.page).toBe(0);
      c.prevPage(); expect(c.page).toBe(0);
    });
  });

  describe('timeTypeOptions', () => {
    it('is empty until applies-to is chosen, then scopes by applies-to', () => {
      const c = make();
      expect(c.timeTypeOptions).toEqual([]);
      c.form.chargeAppliesTo = 'LOAN';
      expect(c.timeTypeOptions).toContain('DISBURSEMENT');
      c.form.chargeAppliesTo = 'SAVINGS';
      expect(c.timeTypeOptions).toContain('WITHDRAWAL_FEE');
    });
  });

  describe('create / edit modal', () => {
    it('openCreate resets the form to blank defaults', () => {
      const c = make();
      c.openCreate();
      expect(c.showModal).toBe(true);
      expect(c.editTarget).toBeNull();
      expect(c.form.name).toBe('');
      expect(c.form.chargeCalculation).toBe('FLAT');
      expect(c.form.active).toBe(true);
    });

    it('openEdit copies the charge into the form without mutating the source', () => {
      const c = make();
      const src = charge({ id: 'ch1', name: 'Orig', amount: 99 });
      c.openEdit(src, stop);
      expect(c.showModal).toBe(true);
      expect(c.editTarget).toBe(src);
      expect(c.form.name).toBe('Orig');
      c.form.name = 'Mutated';
      expect(src.name).toBe('Orig');
    });

    it('onAppliesToChange clears the time type', () => {
      const c = make();
      c.form.chargeTimeType = 'DISBURSEMENT';
      c.onAppliesToChange();
      expect(c.form.chargeTimeType).toBe('');
    });
  });

  describe('save', () => {
    it('blocks when required fields are missing', () => {
      const c = make();
      c.openCreate(); // chargeAppliesTo='' → invalid
      c.save();
      expect(c.saveError).toBe('All fields are required.');
      expect(svc.createCharge).not.toHaveBeenCalled();
    });

    it('creates a charge from a valid form and reloads', () => {
      const c = make();
      c.openCreate();
      c.form = {
        name: ' New Fee ', currencyCode: 'USD', chargeAppliesTo: 'LOAN',
        chargeTimeType: 'DISBURSEMENT', chargeCalculation: 'FLAT',
        amount: 30, penalty: false, active: true, regulatoryCategory: '',
      };
      c.save();
      expect(svc.createCharge).toHaveBeenCalledWith(expect.objectContaining({ name: 'New Fee', amount: 30 }));
      expect(c.showModal).toBe(false);
      expect(c.saving).toBe(false);
    });

    it('updates the edit target when present', () => {
      const c = make();
      c.openEdit(charge({ id: 'ch1' }), stop);
      c.form.amount = 50;
      c.save();
      expect(svc.updateCharge).toHaveBeenCalledWith('ch1', expect.objectContaining({ amount: 50 }));
      expect(c.showModal).toBe(false);
    });

    it('surfaces an error on failure and keeps the modal open', () => {
      svc.createCharge.mockReturnValue(throwError(() => new Error('x')));
      const c = make();
      c.openCreate();
      c.form = {
        name: 'Fee', currencyCode: 'USD', chargeAppliesTo: 'LOAN',
        chargeTimeType: 'DISBURSEMENT', chargeCalculation: 'FLAT',
        amount: 1, penalty: false, active: true, regulatoryCategory: '',
      };
      c.save();
      expect(c.saveError).toBe('Save failed. Please try again.');
      expect(c.saving).toBe(false);
    });
  });

  describe('delete', () => {
    it('openDelete stages the target then confirmDelete removes it', () => {
      const c = make();
      const target = charge({ id: 'ch9' });
      c.openDelete(target, stop);
      expect(c.deleteTarget).toBe(target);
      expect(c.showDeleteModal).toBe(true);
      c.confirmDelete();
      expect(svc.deleteCharge).toHaveBeenCalledWith('ch9');
      expect(c.showDeleteModal).toBe(false);
      expect(c.deleteTarget).toBeNull();
    });

    it('confirmDelete is a no-op without a target', () => {
      const c = make();
      c.deleteTarget = null;
      c.confirmDelete();
      expect(svc.deleteCharge).not.toHaveBeenCalled();
    });
  });

  describe('label + amount helpers', () => {
    let c: ChargesComponent;
    beforeEach(() => { c = make(); });

    it('appliesToLabel / timeTypeLabel / calculationLabel map and fall back', () => {
      expect(c.appliesToLabel('SAVINGS')).toBe('Savings');
      expect(c.appliesToLabel('XYZ')).toBe('XYZ');
      expect(c.timeTypeLabel('OVERDUE_INSTALLMENT')).toBe('Overdue Installment');
      expect(c.timeTypeLabel('ZZZ')).toBe('ZZZ');
      expect(c.calculationLabel('PERCENT_OF_AMOUNT')).toBe('% of Amount');
      expect(c.calculationLabel('ZZZ')).toBe('ZZZ');
    });

    it('amountDisplay formats flat amounts with currency and percentages otherwise', () => {
      expect(c.amountDisplay(charge({ chargeCalculation: 'FLAT', amount: 1500, currencyCode: 'USD' })))
        .toBe('1,500.00 USD');
      expect(c.amountDisplay(charge({ chargeCalculation: 'PERCENT_OF_AMOUNT', amount: 2.5 })))
        .toBe('2.50%');
    });
  });


  describe('bank currency (C.1)', () => {
    it('a new charge starts in the bank currency', () => {
      const c = make();
      c.openCreate();
      expect(c.form.currencyCode).toBe('NGN');
    });

    it('an empty currency is left out, so the backend applies the bank currency — never USD', () => {
      const c = make();
      c.openCreate();
      c.form = { ...c.form, name: 'Fee', currencyCode: '', chargeAppliesTo: 'LOAN', chargeTimeType: 'DISBURSEMENT', amount: 10 };
      c.save();
      expect(svc.createCharge.mock.calls[0][0].currencyCode).toBeUndefined();
    });
  });

  describe('Regulated as (L.4b)', () => {
    function loanFee(c: ChargesComponent) {
      c.openCreate();
      c.form = {
        name: 'Fee', currencyCode: 'NGN', chargeAppliesTo: 'LOAN',
        chargeTimeType: 'SPECIFIED_DUE_DATE', chargeCalculation: 'PERCENT_OF_AMOUNT',
        amount: 1, penalty: false, active: true, regulatoryCategory: '',
      };
    }

    it('offers the four fees for a loan fee, only a penal charge for a penalty, nothing for other charges', () => {
      const c = make();
      loanFee(c);
      expect(c.categoryOptions).toEqual([
        'MANAGEMENT_FEE', 'COMMITMENT_FEE', 'RESTRUCTURING_FEE', 'FACILITY_ENHANCEMENT_FEE',
      ]);
      c.form.penalty = true;
      expect(c.categoryOptions).toEqual(['PENAL_CHARGE']);
      c.form.chargeAppliesTo = 'SAVINGS';
      expect(c.categoryOptions).toEqual([]);
    });

    it('drops a tag the penalty switch made impossible, and one left on a charge no longer for loans', () => {
      const c = make();
      loanFee(c);
      c.form.regulatoryCategory = 'COMMITMENT_FEE';
      c.form.penalty = true;
      c.onPenaltyChange();
      expect(c.form.regulatoryCategory).toBe('');
      c.form.regulatoryCategory = 'PENAL_CHARGE';
      c.form.chargeAppliesTo = 'CLIENT';
      c.onAppliesToChange();
      expect(c.form.regulatoryCategory).toBe('');
    });

    it('names the default the backend applies', () => {
      const c = make();
      loanFee(c);
      expect(c.defaultCategoryHint).toContain('all lending fees together');
      c.form.chargeTimeType = 'DISBURSEMENT';
      expect(c.defaultCategoryHint).toContain('management fee');
      c.form.penalty = true;
      expect(c.defaultCategoryHint).toContain('penal charge');
    });

    it('leaves the field out on its default, sends a tag, and sends null to clear one', () => {
      const c = make();
      loanFee(c);
      c.save();
      expect('regulatoryCategory' in svc.createCharge.mock.calls[0][0]).toBe(false);

      loanFee(c);
      c.form.regulatoryCategory = 'COMMITMENT_FEE';
      c.save();
      expect(svc.createCharge.mock.calls[1][0].regulatoryCategory).toBe('COMMITMENT_FEE');

      c.openEdit(charge({ id: 'ch1', regulatoryCategory: 'MANAGEMENT_FEE' }), stop);
      expect(c.form.regulatoryCategory).toBe('MANAGEMENT_FEE');
      c.form.regulatoryCategory = '';
      c.save();
      expect(svc.updateCharge.mock.calls[0][1].regulatoryCategory).toBeNull();
    });

    it('says in the list which cap a loan charge counts against', () => {
      const c = make();
      expect(c.regulatedAs(charge({ regulatoryCategory: 'RESTRUCTURING_FEE' }))).toBe('Regulated as restructuring fee');
      expect(c.regulatedAs(charge({ penalty: true, chargeTimeType: 'OVERDUE_INSTALLMENT' })))
        .toBe('Regulated as penal charge (default)');
      expect(c.regulatedAs(charge())).toBe('Regulated as management fee (default)');
      expect(c.regulatedAs(charge({ chargeTimeType: 'INSTALLMENT_FEE' }))).toBe('Counts toward all lending fees together');
      expect(c.regulatedAs(charge({ chargeAppliesTo: 'SAVINGS', chargeTimeType: 'MONTHLY_FEE' }))).toBe('');
    });

    it("shows the backend's refusal as it says it", () => {
      const refusal = new HttpErrorResponse({
        status: 400,
        error: { errors: [{ code: 'CHARGE_EXCEEDS_CAP', message: 'Above the management fee cap.' }] },
      });
      expect(chargeError(refusal)).toBe('Above the management fee cap.');
      expect(chargeError(new HttpErrorResponse({ status: 403 }))).toContain('Only administrators');
      expect(chargeError(new HttpErrorResponse({ status: 500 }))).toBe('Save failed. Please try again.');
    });
  });
});
