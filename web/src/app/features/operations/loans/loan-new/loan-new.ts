import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { Subject, catchError, debounceTime, distinctUntilChanged, map, of, switchMap } from 'rxjs';
import { ComboboxComponent, ComboOption } from '../../../../shared/ui/combobox';
import { provideFormFieldDefaults } from '../../../../shared/ui/form-field';
import { MoneyPipe } from '../../../../shared/ui/money';
import { CustomerService } from '../../customers/customer.service';
import { Account, AccountService } from '../../accounts/account.service';
import { LoanProduct, ProductService } from '../../../products/product.service';
import { Group, GroupsService } from '../../../groups/groups.service';
import { LoanService } from '../loan.service';

/** Accounts a loan can be paid into and repaid from: the borrower's own, running, not a term deposit. */
const LINKABLE: ReadonlyArray<Account['accountType']> = ['SAVINGS', 'CHECKING'];

/**
 * A loan application (G.1 G1a). It replaces the form inside loan detail, which asked for pasted ids and never sent
 * the linked account the backend requires, so no application from the screen had ever been accepted. The borrower
 * is found by name or number, the account and group are the borrower's own, and the backend's reason is shown.
 */
@Component({
  selector: 'app-loan-new',
  changeDetection: ChangeDetectionStrategy.Eager,
  imports: [CommonModule, FormsModule, RouterLink, MatFormFieldModule, MatInputModule, MatSelectModule,
            ComboboxComponent, MoneyPipe],
  providers: [provideFormFieldDefaults()],
  templateUrl: './loan-new.html',
  styleUrl: './loan-new.scss',
})
export class LoanNewComponent implements OnInit {
  private readonly loans = inject(LoanService);
  private readonly customers = inject(CustomerService);
  private readonly accounts = inject(AccountService);
  private readonly products = inject(ProductService);
  private readonly groups = inject(GroupsService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);
  private readonly customerQuery = new Subject<string>();

  customerOptions: ComboOption[] = [];
  productList: LoanProduct[] = [];
  customerAccounts: Account[] = [];
  customerGroups: Group[] = [];
  accountsLoaded = false;

  customerId: string | null = null;
  productId: string | null = null;
  linkedAccountId: string | null = null;
  /** '' = the customer's own loan, not through a group. */
  groupId = '';
  principalAmount: number | null = null;
  termMonths: number | null = null;
  notes = '';

  saving = false;
  saveError = '';

  ngOnInit(): void {
    this.products.listLoanProducts(true).subscribe({ next: p => this.productList = p.filter(x => x.active !== false) });
    // Names are searched on the server (blind index); the newest answer wins.
    this.customerQuery.pipe(
      map(q => q.trim()),
      debounceTime(250),
      distinctUntilChanged(),
      switchMap(q => q.length < 2 ? of([]) : this.customers.list(0, 20, q, 'ACTIVE').pipe(
        map(p => p.content.map(c => ({
          value: c.id, label: `${c.firstName} ${c.lastName}`, code: c.externalId,
        }) as ComboOption)),
        catchError(() => of([] as ComboOption[])),
      )),
      takeUntilDestroyed(this.destroyRef),
    ).subscribe(options => this.customerOptions = options);
  }

  searchCustomers(text: string): void {
    this.customerQuery.next(text);
  }

  get product(): LoanProduct | undefined {
    return this.productList.find(p => p.id === this.productId);
  }

  /** The customer's running deposit accounts in the product's currency (an account in another one is refused). */
  get linkableAccounts(): Account[] {
    const currency = this.product?.currencyCode;
    return this.customerAccounts.filter(a => a.customerId === this.customerId && a.status === 'ACTIVE'
      && LINKABLE.includes(a.accountType)
      && (!currency || a.currencyCode === currency));
  }

  get activeGroups(): Group[] {
    return this.customerGroups.filter(g => g.status === 'ACTIVE');
  }

  onCustomerChange(id: string | null): void {
    this.customerId = id;
    this.linkedAccountId = null;
    this.groupId = '';
    this.customerAccounts = [];
    this.customerGroups = [];
    this.accountsLoaded = false;
    if (!id) return;
    this.accounts.list(0, 100, id).subscribe({
      next: p => { this.customerAccounts = p.content; this.accountsLoaded = true; this.pickOnlyAccount(); },
      error: () => { this.accountsLoaded = true; },
    });
    this.groups.listGroups(id).subscribe({ next: g => this.customerGroups = g });
  }

  onProductChange(id: string | null): void {
    this.productId = id;
    if (this.linkedAccountId && !this.linkableAccounts.some(a => a.id === this.linkedAccountId)) {
      this.linkedAccountId = null;
    }
    this.pickOnlyAccount();
  }

  get canSubmit(): boolean {
    return !this.saving && !!this.customerId && !!this.productId && !!this.linkedAccountId
      && (this.principalAmount ?? 0) > 0 && (this.termMonths ?? 0) > 0;
  }

  submit(): void {
    if (!this.canSubmit) return;
    this.saving = true;
    this.saveError = '';
    this.loans.create({
      customerId: this.customerId!,
      productId: this.productId!,
      linkedAccountId: this.linkedAccountId!,
      principalAmount: this.principalAmount!,
      termMonths: this.termMonths!,
      ...(this.notes.trim() ? { notes: this.notes.trim() } : {}),
      ...(this.groupId ? { groupId: this.groupId } : {}),
    }).subscribe({
      next: l => this.router.navigate(['..', l.id], { relativeTo: this.route }),
      error: (e: HttpErrorResponse) => {
        this.saveError = e?.error?.errors?.[0]?.message ?? 'The application could not be submitted.';
        this.saving = false;
      },
    });
  }

  private pickOnlyAccount(): void {
    const linkable = this.linkableAccounts;
    if (!this.linkedAccountId && linkable.length === 1) this.linkedAccountId = linkable[0].id;
  }
}
