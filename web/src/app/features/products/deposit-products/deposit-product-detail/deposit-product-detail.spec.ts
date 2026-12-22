import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router, provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { DepositProductDetailComponent } from './deposit-product-detail';
import { ProductService, DepositProduct } from '../../product.service';
import { provideBankCurrency } from '../../../../core/currency/bank-currency.testing';

type Svc = Record<
  | 'getDepositProduct'
  | 'createDepositProduct'
  | 'updateDepositProduct'
  | 'deactivateDepositProduct'
  | 'listRateCharts',
  ReturnType<typeof vi.fn>
>;

function product(over: Partial<DepositProduct> = {}): DepositProduct {
  return {
    id: 'd1',
    name: 'Standard Savings',
    shortName: 'SAV',
    description: 'desc',
    accountType: 'SAVINGS',
    currencyCode: 'USD',
    minimumBalance: 0,
    interestRate: 2,
    interestCompounding: 'MONTHLY',
    interestPostingPeriodType: 'MONTHLY',
    daysInYearType: 'ACTUAL',
    daysInMonthType: 'ACTUAL',
    withdrawalFeeForTransfers: false,
    allowOverdraft: false,
    accountingType: 'NONE',
    savingsReferenceAccount: { id: 'gl1', glCode: '2000', name: 'Savings Ref' },
    charges: [{ id: 'c1', name: 'Fee', chargeTimeType: 'WITHDRAWAL_FEE' }],
    active: true,
    ...over,
  };
}

function configure(routeId: string, svc: Svc) {
  TestBed.configureTestingModule({
    imports: [DepositProductDetailComponent],
    providers: [
      provideBankCurrency(),
      provideRouter([]),
      { provide: ProductService, useValue: svc },
      { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => routeId } } } },
    ],
  });
}

describe('DepositProductDetailComponent', () => {
  let svc: Svc;

  beforeEach(() => {
    svc = {
      getDepositProduct: vi.fn().mockReturnValue(of(product())),
      createDepositProduct: vi.fn().mockReturnValue(of(product({ id: 'new1' }))),
      updateDepositProduct: vi.fn().mockReturnValue(of(product({ name: 'Updated' }))),
      deactivateDepositProduct: vi.fn().mockReturnValue(of(void 0)),
      // The rate charts card on a term product (deposit open items R) lists the product's charts.
      listRateCharts: vi.fn().mockReturnValue(of([])),
    };
  });

  function make(routeId: string) {
    configure(routeId, svc);
    const fixture = TestBed.createComponent(DepositProductDetailComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('loads an existing product from the route', () => {
    const c = make('d1');
    expect(svc.getDepositProduct).toHaveBeenCalledWith('d1');
    expect(c.product?.id).toBe('d1');
    expect(c.isNew).toBe(false);
    expect(c.loading).toBe(false);
  });

  it('sets an error when the product is missing', () => {
    svc.getDepositProduct.mockReturnValue(throwError(() => new Error('x')));
    const c = make('d1');
    expect(c.error).toBe('Product not found.');
  });

  it('enters create mode for the "new" id without calling get', () => {
    const c = make('new');
    expect(c.isNew).toBe(true);
    expect(c.editMode).toBe(true);
    expect(c.form.name).toBe('');
    expect(c.form.accountType).toBe('SAVINGS');
    expect(svc.getDepositProduct).not.toHaveBeenCalled();
  });

  it('enterEditMode deep-copies the product into the form', () => {
    const c = make('d1');
    c.enterEditMode();
    expect(c.form.name).toBe('Standard Savings');
    expect(c.form.savingsReferenceAccountId).toBe('gl1');
    expect(c.form.chargeIds).toEqual(['c1']);
    c.form.chargeIds!.push('c2');
    expect(c.product!.charges).toHaveLength(1);
  });

  it('cancelEdit exits without navigating for an existing product', () => {
    const c = make('d1');
    const nav = vi.spyOn(TestBed.inject(Router), 'navigate');
    c.enterEditMode();
    c.cancelEdit();
    expect(c.editMode).toBe(false);
    expect(nav).not.toHaveBeenCalled();
  });

  it('save updates an existing product and writes it back', () => {
    const c = make('d1');
    c.enterEditMode();
    c.save();
    expect(svc.updateDepositProduct).toHaveBeenCalledWith('d1', c.requestBody());
    expect(c.product?.name).toBe('Updated');
    expect(c.editMode).toBe(false);
  });

  it('save creates a new product then navigates to its detail', () => {
    const c = make('new');
    const nav = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    c.form.name = 'Fresh';
    c.save();
    expect(svc.createDepositProduct).toHaveBeenCalledWith(c.requestBody());
    expect(c.product?.id).toBe('new1');
    expect(c.isNew).toBe(false);
    expect(nav).toHaveBeenCalled();
  });

  it('save surfaces an error and keeps edit mode on', () => {
    svc.updateDepositProduct.mockReturnValue(throwError(() => new Error('x')));
    const c = make('d1');
    c.enterEditMode();
    c.save();
    expect(c.saveError).toBe('Save failed. Check all required fields.');
    expect(c.editMode).toBe(true);
  });

  it('deactivate calls the service and navigates back', () => {
    const c = make('d1');
    const nav = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    c.confirmDeactivate();
    expect(c.showDeactivateConfirm).toBe(true);
    c.deactivate();
    expect(svc.deactivateDepositProduct).toHaveBeenCalledWith('d1');
    expect(nav).toHaveBeenCalled();
  });

  describe('display helpers', () => {
    it('setSection switches the active section', () => {
      const c = make('d1');
      c.setSection('overdraft');
      expect(c.activeSection).toBe('overdraft');
    });

    it('label maps with a fallback', () => {
      const c = make('d1');
      expect(c.label(c.accountTypeLabels, 'CHECKING')).toBe('Checking');
      expect(c.label(c.compoundingLabels, 'NOPE')).toBe('NOPE');
    });

    it('exposes the GL account field descriptors', () => {
      const c = make('d1');
      expect(c.glAccountFields.length).toBe(8);
      expect(c.glAccountFields[0]).toEqual({
        key: 'savingsReferenceAccount',
        label: 'Savings Reference',
      });
    });
  });
  describe('term rules (FIXED_DEPOSIT, GL PR 3d)', () => {
    const fd = () =>
      product({
        accountType: 'FIXED_DEPOSIT',
        minDepositTerm: 3,
        minDepositTermType: 'MONTHS',
        maxDepositTerm: 24,
        maxDepositTermType: 'MONTHS',
        minDepositAmount: 1000,
        maxDepositAmount: null,
        preClosureRateReduction: 2,
      });

    it('an edit keeps the term rules (the backend replaces them on every save; leaving them out cleared them)', () => {
      svc.getDepositProduct.mockReturnValue(of(fd()));
      const c = make('d1');
      c.enterEditMode();
      expect(c.isTermProduct).toBe(true);
      expect(c.isRecurring).toBe(false);
      c.save();
      const body = svc.updateDepositProduct.mock.calls[0][1];
      expect(body).toMatchObject({
        minDepositTerm: 3,
        minDepositTermType: 'MONTHS',
        maxDepositTerm: 24,
        maxDepositTermType: 'MONTHS',
        minDepositAmount: 1000,
        maxDepositAmount: null,
        preClosureRateReduction: 2,
      });
    });

    it('another product type sends no term fields (the backend refuses them)', () => {
      const c = make('d1');
      c.enterEditMode();
      c.form.minDepositTerm = 6;
      c.save();
      const body = svc.updateDepositProduct.mock.calls[0][1];
      for (const field of [
        'minDepositTerm',
        'minDepositTermType',
        'maxDepositTerm',
        'maxDepositTermType',
        'minDepositAmount',
        'maxDepositAmount',
        'preClosureRateReduction',
        'recurringFrequency',
        'recurringFrequencyType',
        'allowedInterestPayouts',
      ]) {
        expect(field in body, field).toBe(false);
      }
      expect(c.form.minDepositTerm).toBe(6);
    });

    it('a fixed-deposit product sends no instalment frequency (the backend refuses it)', () => {
      svc.getDepositProduct.mockReturnValue(of(fd()));
      const c = make('d1');
      c.enterEditMode();
      c.save();
      const body = svc.updateDepositProduct.mock.calls[0][1];
      expect('recurringFrequency' in body).toBe(false);
      expect('recurringFrequencyType' in body).toBe(false);
    });

    it('the Term section shows for a fixed-deposit product only', () => {
      svc.getDepositProduct.mockReturnValue(of(fd()));
      configure('d1', svc);
      const fixture = TestBed.createComponent(DepositProductDetailComponent);
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      expect(el.querySelector('.term-card')?.textContent).toContain(
        '2 percentage points off the booked rate',
      );
    });

    it('interest payouts (deposit open items P-2): shown, kept on an edit, toggled; at maturity always', () => {
      svc.getDepositProduct.mockReturnValue(
        of({ ...fd(), allowedInterestPayouts: ['AT_MATURITY', 'MONTHLY'] }),
      );
      configure('d1', svc);
      const fixture = TestBed.createComponent(DepositProductDetailComponent);
      fixture.detectChanges();
      expect(
        (fixture.nativeElement as HTMLElement).querySelector('.term-card')?.textContent,
      ).toContain('At maturity or monthly');
      const c = fixture.componentInstance;
      c.enterEditMode();
      expect(c.offersPayout('MONTHLY')).toBe(true);
      expect(c.offersPayout('QUARTERLY')).toBe(false);
      c.togglePayout('QUARTERLY', true);
      c.togglePayout('MONTHLY', false);
      c.togglePayout('AT_MATURITY', false);
      c.save();
      expect(svc.updateDepositProduct.mock.calls[0][1].allowedInterestPayouts).toEqual([
        'AT_MATURITY',
        'QUARTERLY',
      ]);
    });

    it('payout words', () => {
      const c = make('d1');
      expect(c.payoutsLabel(null)).toBe('at maturity');
      expect(c.payoutsLabel(['AT_MATURITY', 'MONTHLY', 'QUARTERLY'])).toBe(
        'at maturity, monthly or every 3 months',
      );
    });
  });

  describe('instalments (RECURRING_DEPOSIT, GL PR 3e-2)', () => {
    const rd = () =>
      product({
        accountType: 'RECURRING_DEPOSIT',
        minDepositTerm: 6,
        minDepositTermType: 'MONTHS',
        maxDepositTerm: 24,
        maxDepositTermType: 'MONTHS',
        minDepositAmount: 50,
        maxDepositAmount: 10000,
        preClosureRateReduction: 2,
        recurringFrequency: 1,
        recurringFrequencyType: 'MONTHS',
      });

    it('an edit sends the term rules and the frequency', () => {
      svc.getDepositProduct.mockReturnValue(of(rd()));
      const c = make('d1');
      c.enterEditMode();
      expect(c.isTermProduct).toBe(true);
      expect(c.isRecurring).toBe(true);
      c.save();
      expect(svc.updateDepositProduct.mock.calls[0][1]).toMatchObject({
        minDepositTerm: 6,
        minDepositAmount: 50,
        maxDepositAmount: 10000,
        recurringFrequency: 1,
        recurringFrequencyType: 'MONTHS',
      });
    });

    it('a new product defaults the frequency unit to months', () => {
      const c = make('new');
      expect(c.form.recurringFrequencyType).toBe('MONTHS');
    });

    it('the view card shows the instalment frequency and range', () => {
      svc.getDepositProduct.mockReturnValue(of(rd()));
      configure('d1', svc);
      const fixture = TestBed.createComponent(DepositProductDetailComponent);
      fixture.detectChanges();
      const text =
        (fixture.nativeElement as HTMLElement).querySelector('.term-card')?.textContent ?? '';
      expect(text).toContain('Every Month');
      expect(text).toContain('Instalment Amount');
    });

    it('reminders (deposit open items N): kept on an edit, blank sent as 0 (off), shown in words', () => {
      svc.getDepositProduct.mockReturnValue(of({ ...rd(), instalmentReminderDays: 3 }));
      const c = make('d1');
      expect(c.remindersSentence(3)).toBe('3 days before each instalment, and the day after one is missed');
      expect(c.remindersSentence(1)).toBe('1 day before each instalment, and the day after one is missed');
      expect(c.remindersSentence(null)).toBe('Off');
      c.enterEditMode();
      expect(c.requestBody().instalmentReminderDays).toBe(3);
      c.form.instalmentReminderDays = null;
      expect(c.requestBody().instalmentReminderDays).toBe(0);
      c.form.accountType = 'FIXED_DEPOSIT';
      expect('instalmentReminderDays' in c.requestBody()).toBe(false);
    });

    it('everyLabel reads as words', () => {
      const c = make('d1');
      expect(c.everyLabel(1, 'MONTHS')).toBe('every month');
      expect(c.everyLabel(2, 'WEEKS')).toBe('every 2 weeks');
    });
  });
});
