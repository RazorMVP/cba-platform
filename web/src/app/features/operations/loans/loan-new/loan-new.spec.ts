import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router, provideRouter } from '@angular/router';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { of, throwError } from 'rxjs';
import { LoanNewComponent } from './loan-new';
import { LoanService } from '../loan.service';
import { CustomerService } from '../../customers/customer.service';
import { AccountService } from '../../accounts/account.service';
import { ProductService } from '../../../products/product.service';
import { GroupsService } from '../../../groups/groups.service';

const NGN_PRODUCT = { id: 'p-ngn', name: 'Micro Loan', currencyCode: 'NGN', minPrincipal: 10000, maxPrincipal: 500000 };
const USD_PRODUCT = { id: 'p-usd', name: 'Dollar Loan', currencyCode: 'USD', minPrincipal: 100, maxPrincipal: 5000 };

function account(over: Record<string, unknown>) {
  return { id: 'a1', accountNumber: '001-SAV-1', accountType: 'SAVINGS', status: 'ACTIVE', currencyCode: 'NGN',
           balance: 100, customerId: 'c1', productId: 'dp', ...over };
}

describe('LoanNewComponent', () => {
  let loans: { create: ReturnType<typeof vi.fn> };
  let accounts: { list: ReturnType<typeof vi.fn> };
  let groups: { listGroups: ReturnType<typeof vi.fn> };
  let customers: { list: ReturnType<typeof vi.fn> };

  beforeEach(() => {
    loans = { create: vi.fn().mockReturnValue(of({ id: 'l-new' })) };
    customers = { list: vi.fn().mockReturnValue(of({ content: [] })) };
    accounts = { list: vi.fn().mockReturnValue(of({ content: [
      account({ id: 'a-ngn' }),
      account({ id: 'a-usd', accountNumber: '001-SAV-2', currencyCode: 'USD' }),
      account({ id: 'a-fd', accountNumber: '001-FXD-3', accountType: 'FIXED_DEPOSIT' }),
      account({ id: 'a-frozen', accountNumber: '001-SAV-4', status: 'FROZEN' }),
    ] })) };
    groups = { listGroups: vi.fn().mockReturnValue(of([
      { id: 'g1', name: 'Ajegunle Women Traders', status: 'ACTIVE' },
      { id: 'g2', name: 'Pending Group', status: 'PENDING' },
    ])) };
    TestBed.configureTestingModule({
      imports: [LoanNewComponent],
      providers: [
        provideRouter([]),
        provideNoopAnimations(),
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => 'new' } } } },
        { provide: LoanService, useValue: loans },
        { provide: CustomerService, useValue: customers },
        { provide: AccountService, useValue: accounts },
        { provide: ProductService, useValue: { listLoanProducts: vi.fn().mockReturnValue(of([NGN_PRODUCT, USD_PRODUCT])) } },
        { provide: GroupsService, useValue: groups },
      ],
    });
  });

  function make() {
    const fixture = TestBed.createComponent(LoanNewComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it("offers the customer's running savings and current accounts in the product's currency only", () => {
    const c = make();
    c.onCustomerChange('c1');
    expect(accounts.list).toHaveBeenCalledWith(0, 100, 'c1');
    c.onProductChange('p-ngn');
    expect(c.linkableAccounts.map(a => a.id)).toEqual(['a-ngn']);
    expect(c.linkedAccountId).toBe('a-ngn'); // the only one is picked
    c.onProductChange('p-usd');
    expect(c.linkableAccounts.map(a => a.id)).toEqual(['a-usd']);
    expect(c.linkedAccountId).toBe('a-usd'); // the NGN account no longer fits
  });

  it("offers the customer's active groups and sends none by default", () => {
    const c = make();
    c.onCustomerChange('c1');
    expect(groups.listGroups).toHaveBeenCalledWith('c1');
    expect(c.activeGroups.map(g => g.id)).toEqual(['g1']);
    expect(c.groupId).toBe('');
  });

  it('sends the linked account and the group, and opens the new loan', () => {
    const c = make();
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    c.onCustomerChange('c1');
    c.onProductChange('p-ngn');
    c.groupId = 'g1';
    c.principalAmount = 50000;
    c.termMonths = 6;
    c.notes = '  harvest  ';
    expect(c.canSubmit).toBe(true);
    c.submit();
    expect(loans.create).toHaveBeenCalledWith({
      customerId: 'c1', productId: 'p-ngn', linkedAccountId: 'a-ngn', principalAmount: 50000, termMonths: 6,
      notes: 'harvest', groupId: 'g1',
    });
    expect(navigate).toHaveBeenCalled();
  });

  it("leaves the group and notes out of the customer's own loan", () => {
    const c = make();
    c.onCustomerChange('c1');
    c.onProductChange('p-ngn');
    c.principalAmount = 50000;
    c.termMonths = 6;
    c.submit();
    expect(loans.create).toHaveBeenCalledWith({
      customerId: 'c1', productId: 'p-ngn', linkedAccountId: 'a-ngn', principalAmount: 50000, termMonths: 6,
    });
  });

  it("can't submit without an account, and shows the backend's reason when refused", () => {
    loans.create.mockReturnValue(throwError(() => new HttpErrorResponse({
      status: 400, error: { errors: [{ code: 'NOT_A_GROUP_MEMBER', message: 'The borrower is not an active member of the group' }] },
    })));
    const c = make();
    c.onCustomerChange('c1');
    c.principalAmount = 50000;
    c.termMonths = 6;
    expect(c.canSubmit).toBe(false); // no product, so no account yet
    c.onProductChange('p-ngn');
    c.submit();
    expect(c.saveError).toBe('The borrower is not an active member of the group');
    expect(c.saving).toBe(false);
  });

  it('a new customer clears the account and the group', () => {
    const c = make();
    c.onCustomerChange('c1');
    c.onProductChange('p-ngn');
    c.groupId = 'g1';
    c.onCustomerChange(null);
    expect(c.linkedAccountId).toBeNull();
    expect(c.groupId).toBe('');
    expect(c.linkableAccounts).toEqual([]);
  });
});
