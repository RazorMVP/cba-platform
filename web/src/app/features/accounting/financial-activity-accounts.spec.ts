import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { ACTIVITY_LABELS, FinancialActivityAccountsComponent } from './financial-activity-accounts';
import { AccountingService, FinancialActivityAccount, GlAccount } from './accounting.service';

type Svc = Record<
  | 'listFinancialActivityAccounts'
  | 'createFinancialActivityAccount'
  | 'updateFinancialActivityAccount'
  | 'deleteFinancialActivityAccount'
  | 'listGlAccounts',
  ReturnType<typeof vi.fn>
>;

function faa(over: Partial<FinancialActivityAccount> = {}): FinancialActivityAccount {
  return {
    id: 'fa1',
    financialActivity: 'INCOME_INTEREST',
    glAccountId: 'gl1',
    glCode: '4001',
    glAccountName: 'Interest Income',
    glAccountType: 'INCOME',
    ...over,
  };
}

function acc(over: Partial<GlAccount> = {}): GlAccount {
  return {
    id: 'gl1',
    glCode: '4001',
    name: 'Interest Income',
    accountType: 'INCOME',
    usage: 'DETAIL',
    manualEntriesAllowed: true,
    disabled: false,
    ...over,
  };
}

const refusal = (message: string) =>
  throwError(
    () => new HttpErrorResponse({ status: 409, error: { errors: [{ code: 'X', message }] } }),
  );

describe('FinancialActivityAccountsComponent', () => {
  let svc: Svc;

  beforeEach(() => {
    svc = {
      listFinancialActivityAccounts: vi.fn().mockReturnValue(of([faa()])),
      createFinancialActivityAccount: vi.fn().mockReturnValue(of(faa({ id: 'fa2' }))),
      updateFinancialActivityAccount: vi.fn().mockReturnValue(of(faa({ id: 'fa1' }))),
      deleteFinancialActivityAccount: vi.fn().mockReturnValue(of(void 0)),
      listGlAccounts: vi.fn().mockReturnValue(of([acc()])),
    };
    TestBed.configureTestingModule({
      imports: [FinancialActivityAccountsComponent],
      providers: [provideRouter([]), { provide: AccountingService, useValue: svc }],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(FinancialActivityAccountsComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('loads mappings and DETAIL GL accounts on init, as picker options', () => {
    const c = make();
    expect(svc.listFinancialActivityAccounts).toHaveBeenCalled();
    expect(svc.listGlAccounts).toHaveBeenCalledWith({ usage: 'DETAIL' });
    expect(c.items).toHaveLength(1);
    expect(c.glOptions).toEqual([{ value: 'gl1', label: 'Interest Income', code: '4001' }]);
    expect(c.loading).toBe(false);
  });

  it('sets an error when loading fails', () => {
    svc.listFinancialActivityAccounts.mockReturnValue(throwError(() => new Error('x')));
    const c = make();
    expect(c.error).toBe('Failed to load financial activity accounts.');
    expect(c.loading).toBe(false);
  });

  describe('activities', () => {
    it('has a label for every backend activity, the twelve newer ones included', () => {
      expect(Object.keys(ACTIVITY_LABELS)).toHaveLength(38);
      const c = make();
      expect(c.activityLabel('LIABILITY_TIME_DEPOSITS')).toBe('Liability — Time Deposits');
      expect(c.activityLabel('LIABILITY_WITHHOLDING_TAX')).toBe(
        'Liability — Withholding Tax Payable',
      );
      expect(c.activityLabel('UNKNOWN_ACTIVITY')).toBe('UNKNOWN_ACTIVITY');
    });

    it('a new mapping offers only activities not mapped yet, grouped by type in chart order', () => {
      const c = make();
      const groups = c.activityGroups();
      expect(groups.map((g) => g.label)).toEqual([
        'Assets',
        'Liabilities',
        'Equity',
        'Income',
        'Expenses',
      ]);
      expect(groups.flatMap((g) => g.activities)).not.toContain('INCOME_INTEREST');
      expect(c.unmappedCount).toBe(37);
    });

    it("editing offers the mapping's own activity only", () => {
      const c = make();
      c.openEdit(faa());
      expect(c.activityGroups()).toEqual([{ label: 'Income', activities: ['INCOME_INTEREST'] }]);
    });
  });

  describe('open dialogs', () => {
    it('openCreate starts on the first activity not mapped yet', () => {
      const c = make();
      c.openCreate();
      expect(c.editingId).toBeNull();
      expect(c.form).toEqual({ financialActivity: 'ASSET_FUND_SOURCE', glAccountId: '' });
      expect(c.dialog).toBe('mapping');
    });

    it('openEdit copies the item into the form', () => {
      const c = make();
      c.openEdit(faa({ id: 'fa1', financialActivity: 'INCOME_FEES', glAccountId: 'glx' }));
      expect(c.editingId).toBe('fa1');
      expect(c.form).toEqual({ financialActivity: 'INCOME_FEES', glAccountId: 'glx' });
      expect(c.dialog).toBe('mapping');
    });

    it("the dialog's options are one array for as long as it is open (a new one each time hung the page)", () => {
      const fixture = TestBed.createComponent(FinancialActivityAccountsComponent);
      fixture.detectChanges();
      const c = fixture.componentInstance;
      c.openEdit(faa({ glAccountId: 'gl-2002', glCode: '2002', glAccountName: 'Time Deposits' }));
      const options = c.dialogOptions;
      fixture.detectChanges();
      fixture.detectChanges();
      expect(c.dialogOptions).toBe(options);
      expect(options[0].value).toBe('gl-2002');
    });

    it("the picker keeps the mapping's own account even when the DETAIL list leaves it out", () => {
      const c = make();
      c.openEdit(faa({ glAccountId: 'gl-2002', glCode: '2002', glAccountName: 'Time Deposits' }));
      expect(c.pickerOptions()[0]).toEqual({
        value: 'gl-2002',
        label: 'Time Deposits',
        code: '2002',
      });
      c.openEdit(faa());
      expect(c.pickerOptions()).toEqual(c.glOptions);
    });
  });

  describe('save', () => {
    it('creates a new mapping and reloads', () => {
      const c = make();
      c.openCreate();
      c.form = { financialActivity: 'INCOME_FEES', glAccountId: 'gl1' };
      c.save();
      expect(svc.createFinancialActivityAccount).toHaveBeenCalledWith({
        financialActivity: 'INCOME_FEES',
        glAccountId: 'gl1',
      });
      expect(c.dialog).toBeNull();
      expect(svc.listFinancialActivityAccounts).toHaveBeenCalledTimes(2);
    });

    it('updates an existing mapping when editing', () => {
      const c = make();
      c.openEdit(faa({ id: 'fa1' }));
      c.save();
      expect(svc.updateFinancialActivityAccount).toHaveBeenCalledWith('fa1', c.form);
      expect(c.dialog).toBeNull();
    });

    it("shows the backend's reason on failure", () => {
      svc.createFinancialActivityAccount.mockReturnValue(
        refusal('Activity INCOME_FEES is already mapped'),
      );
      const c = make();
      c.openCreate();
      c.save();
      expect(c.modalError).toBe('Activity INCOME_FEES is already mapped');
      expect(c.working).toBe(false);
      expect(c.dialog).toBe('mapping');
    });
  });

  describe('remove', () => {
    it('asks first, then deletes and reloads', () => {
      const c = make();
      c.openEdit(faa({ id: 'fa1' }));
      c.askRemove();
      expect(c.dialog).toBe('remove');
      c.remove();
      expect(svc.deleteFinancialActivityAccount).toHaveBeenCalledWith('fa1');
      expect(c.dialog).toBeNull();
      expect(svc.listFinancialActivityAccounts).toHaveBeenCalledTimes(2);
    });

    it('keeps the dialog open with the reason when refused', () => {
      svc.deleteFinancialActivityAccount.mockReturnValue(refusal('Not allowed'));
      const c = make();
      c.openEdit(faa());
      c.askRemove();
      c.remove();
      expect(c.modalError).toBe('Not allowed');
      expect(c.dialog).toBe('remove');
    });
  });

  it('closeModal respects the working flag', () => {
    const c = make();
    c.dialog = 'mapping';
    c.working = true;
    c.closeModal();
    expect(c.dialog).toBe('mapping');
    c.working = false;
    c.closeModal();
    expect(c.dialog).toBeNull();
  });
});
