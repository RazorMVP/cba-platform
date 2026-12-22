import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { RateChartsComponent, rateChartError } from './rate-charts';
import { DepositProduct, ProductService, RateChart } from '../../product.service';

type Svc = Record<
  'listRateCharts' | 'createRateChart' | 'updateRateChart' | 'deleteRateChart',
  ReturnType<typeof vi.fn>
>;

const PRODUCT = {
  id: 'p1',
  name: 'Fixed 12',
  shortName: 'FX12',
  accountType: 'FIXED_DEPOSIT',
  currencyCode: 'NGN',
  minimumBalance: 0,
  interestRate: 12,
  interestCompounding: 'MONTHLY',
  interestPostingPeriodType: 'MONTHLY',
  daysInYearType: 'ACTUAL',
  daysInMonthType: 'ACTUAL',
  withdrawalFeeForTransfers: false,
  allowOverdraft: false,
  accountingType: 'NONE',
  charges: [],
  active: true,
} as unknown as DepositProduct;

function chart(over: Partial<RateChart> = {}): RateChart {
  return {
    id: 'c1',
    productId: 'p1',
    name: '2026 rate sheet',
    termType: 'MONTHS',
    effectiveFrom: '2020-01-01',
    effectiveTo: null,
    inUse: false,
    slabs: [
      { termOver: 0, termUpTo: 6, amountOver: null, amountUpTo: 1000000, annualRate: 11 },
      { termOver: 0, termUpTo: 6, amountOver: 1000000, amountUpTo: null, annualRate: 11.5 },
      { termOver: 6, termUpTo: null, amountOver: null, amountUpTo: null, annualRate: 13 },
    ],
    ...over,
  };
}

describe('RateChartsComponent', () => {
  let svc: Svc;

  function make(charts: RateChart[]) {
    svc.listRateCharts.mockReturnValue(of(charts));
    TestBed.configureTestingModule({
      imports: [RateChartsComponent],
      providers: [{ provide: ProductService, useValue: svc }],
    });
    const fixture = TestBed.createComponent(RateChartsComponent);
    fixture.componentRef.setInput('product', PRODUCT);
    fixture.detectChanges();
    return fixture;
  }

  beforeEach(() => {
    svc = {
      listRateCharts: vi.fn(),
      createRateChart: vi.fn().mockReturnValue(of(chart({ id: 'c9' }))),
      updateRateChart: vi.fn().mockReturnValue(of(chart())),
      deleteRateChart: vi.fn().mockReturnValue(of(void 0)),
    };
  });

  it('lists the charts, opens the one in force today and puts its bands in words', () => {
    const old = chart({
      id: 'c0',
      name: '2019',
      effectiveFrom: '2019-01-01',
      effectiveTo: '2019-12-31',
    });
    const fixture = make([chart(), old]);
    const c = fixture.componentInstance;
    expect(svc.listRateCharts).toHaveBeenCalledWith('p1');
    expect(c.selected?.id).toBe('c1');
    expect(c.rows.map((r) => [r.term, r.amount, r.rate])).toEqual([
      ['Up to 6 months', 'Up to NGN 1,000,000.00', 11],
      ['Up to 6 months', 'Over NGN 1,000,000.00', 11.5],
      ['Over 6 months', 'Any amount', 13],
    ]);
    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('From 1 Jan 2020, no end');
    expect(text).toContain('1 Jan 2019 – 31 Dec 2019');
    expect(text).toContain('In force today');

    c.select(old);
    expect(c.rows).toHaveLength(3);
    expect(c.selected?.id).toBe('c0');
  });

  it('says every deposit books the product rate when there is no chart', () => {
    const fixture = make([]);
    expect(fixture.nativeElement.textContent).toContain(
      "No rate chart: every deposit books the product's rate of 12.00% a year",
    );
  });

  it('band labels: both ends, a lower end only, nothing', () => {
    const c = make([]).componentInstance;
    expect(
      c.termLabel(
        { termOver: 3, termUpTo: 6, amountOver: null, amountUpTo: null, annualRate: 1 },
        'WEEKS',
      ),
    ).toBe('Over 3, up to 6 weeks');
    expect(
      c.termLabel(
        { termOver: 0, termUpTo: null, amountOver: null, amountUpTo: null, annualRate: 1 },
        'DAYS',
      ),
    ).toBe('Any term');
    expect(
      c.amountLabel({
        termOver: 0,
        termUpTo: null,
        amountOver: 500000,
        amountUpTo: 1000000,
        annualRate: 1,
      }),
    ).toBe('Over NGN 500,000.00, up to NGN 1,000,000.00');
  });

  it('a new chart sends its bands with blanks as null, then shows the saved chart', () => {
    const c = make([]).componentInstance;
    c.openNew();
    expect(c.form.slabs[0].annualRate).toBe(12);
    c.form.name = '  2027 rate sheet ';
    c.form.effectiveFrom = '2027-01-01';
    c.form.slabs[0].termUpTo = 6;
    c.addSlab();
    expect(c.form.slabs[1].termOver).toBe(6);
    c.form.slabs[1].annualRate = 13;
    expect(c.formReady).toBe(true);

    svc.listRateCharts.mockReturnValue(of([chart({ id: 'c9' })]));
    c.save();
    expect(svc.createRateChart).toHaveBeenCalledWith('p1', {
      name: '2027 rate sheet',
      termType: 'MONTHS',
      effectiveFrom: '2027-01-01',
      effectiveTo: null,
      slabs: [
        { termOver: 0, termUpTo: 6, amountOver: null, amountUpTo: null, annualRate: 12 },
        { termOver: 6, termUpTo: null, amountOver: null, amountUpTo: null, annualRate: 13 },
      ],
    });
    expect(c.dialog).toBeNull();
    expect(c.selected?.id).toBe('c9');
  });

  it('a band without a rate keeps Save disabled', () => {
    const c = make([]).componentInstance;
    c.openNew();
    c.form.name = 'x';
    c.form.slabs[0].annualRate = null;
    expect(c.formReady).toBe(false);
    c.save();
    expect(svc.createRateChart).not.toHaveBeenCalled();
  });

  it('a chart in use: no Delete, its bands locked, an edit sends the same bands with the new name and end', () => {
    const inUse = chart({ inUse: true });
    const fixture = make([inUse]);
    const c = fixture.componentInstance;
    const buttons = [...fixture.nativeElement.querySelectorAll('button')].map(
      (b: HTMLButtonElement) => b.textContent?.trim(),
    );
    expect(buttons.some((t) => t?.endsWith('Delete'))).toBe(false);
    expect(fixture.nativeElement.textContent).toContain('Used by deposits');

    c.openEdit(inUse);
    expect(c.locked).toBe(true);
    c.form.name = '2026 (closed)';
    c.form.effectiveTo = '2026-12-31';
    c.save();
    expect(svc.updateRateChart).toHaveBeenCalledWith('p1', 'c1', {
      name: '2026 (closed)',
      termType: 'MONTHS',
      effectiveFrom: '2020-01-01',
      effectiveTo: '2026-12-31',
      slabs: inUse.slabs,
    });
    expect(inUse.slabs[0].annualRate).toBe(11);
  });

  it('shows the backend refusal, and keeps the dialog open', () => {
    svc.createRateChart.mockReturnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: {
              errors: [
                {
                  code: 'OVERLAPPING_SLABS',
                  message: 'Slabs 1 and 2 cover some of the same terms',
                },
              ],
            },
          }),
      ),
    );
    const c = make([]).componentInstance;
    c.openNew();
    c.form.name = 'x';
    c.save();
    expect(c.dialog).toBe('edit');
    expect(c.formError).toBe('Slabs 1 and 2 cover some of the same terms');
    expect(c.saving).toBe(false);
  });

  it('deletes an unused chart and lists again', () => {
    const c = make([chart()]).componentInstance;
    c.askDelete(c.charts[0]);
    expect(c.dialog).toBe('delete');
    svc.listRateCharts.mockReturnValue(of([]));
    c.delete();
    expect(svc.deleteRateChart).toHaveBeenCalledWith('p1', 'c1');
    expect(c.dialog).toBeNull();
    expect(c.charts).toEqual([]);
  });

  it('Esc does not close the dialog while saving', () => {
    const c = make([]).componentInstance;
    c.openNew();
    c.saving = true;
    c.dismiss();
    expect(c.dialog).toBe('edit');
  });

  it('a 403 reads as administrators only', () => {
    expect(rateChartError(new HttpErrorResponse({ status: 403 }), 'x')).toBe(
      'Only administrators can change rate charts.',
    );
    expect(rateChartError(new HttpErrorResponse({ status: 500 }), 'fallback')).toBe('fallback');
  });
});
