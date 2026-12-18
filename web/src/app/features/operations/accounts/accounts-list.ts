import { Component, inject, OnInit, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent, GridPage, PageSource } from '../../../shared/ui/data-grid';
import { AccountService, Account } from './account.service';

type AccountType = Account['accountType'];

/**
 * Accounts list (restyle 3a-3b): the hand-written table and pager became `app-data-grid` over the
 * same server page (`GET /accounts?page&size&accountType`); a row opens by click or Enter.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-accounts-list',
  standalone: true,
  imports: [CommonModule, RouterLink, StatusBadgeComponent, DataGridComponent],
  templateUrl: './accounts-list.html',
  styleUrl: './accounts-list.scss',
})
export class AccountsListComponent implements OnInit {
  private readonly svc = inject(AccountService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  @ViewChild('typeCell', { static: true }) typeCell!: TemplateRef<CellContext<Account>>;
  @ViewChild('statusCell', { static: true }) statusCell!: TemplateRef<CellContext<Account>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<Account>>;

  readonly rowId = (a: Account): string => a.id;

  typeFilter: AccountType | '' = '';
  columns: CbaColumn<Account>[] = [];
  /** A new function per filter: the grid reloads from page 1 when it changes. */
  source: PageSource<Account> = this.sourceFor('');
  pageInfo: GridPage | null = null;

  readonly typeFilters: Array<{ label: string; value: AccountType | '' }> = [
    { label: 'All',           value: '' },
    { label: 'Savings',       value: 'SAVINGS' },
    { label: 'Checking',      value: 'CHECKING' },
    { label: 'Fixed Deposit', value: 'FIXED_DEPOSIT' },
  ];

  ngOnInit(): void {
    this.columns = [
      col.text<Account>('accountNumber', 'Account Number', { width: 170, cellClass: 'accounts-mono' }),
      col.text<Account>('customerName', 'Customer', { flex: 1.3, minWidth: 180 }),
      col.template<Account>('accountType', 'Type', this.typeCell, { field: 'accountType', width: 170 }),
      col.text<Account>('productName', 'Product', { flex: 1, minWidth: 150, cellClass: 'accounts-secondary' }),
      {
        // The amount in the account's own currency (the code replaces the old Currency column);
        // below zero (overdrawn) it stays red, as before.
        ...col.money<Account>('balance', 'Balance', { width: 170, currency: a => a.currencyCode }),
        cellClassRules: { 'accounts-negative': p => Number(p.value) < 0 },
      },
      col.template<Account>('status', 'Status', this.statusCell, { field: 'status', width: 130 }),
      col.date<Account>('openedDate', 'Opened', { format: 'mediumDate', width: 130, cellClass: 'accounts-secondary' }),
      col.template<Account>('open', 'Open', this.openCell, { width: 56, hideHeader: true }),
    ];
  }

  onFilter(f: AccountType | ''): void {
    this.typeFilter = f;
    this.source = this.sourceFor(f);
  }

  onPage(page: GridPage): void { this.pageInfo = page; }

  open(a: Account): void {
    this.router.navigate([a.id], { relativeTo: this.route });
  }

  statusVariant(s: Account['status']): 'success' | 'warning' | 'error' | 'neutral' {
    return s === 'ACTIVE' ? 'success' : s === 'DORMANT' ? 'warning' : s === 'FROZEN' ? 'error' : 'neutral';
  }
  statusLabel(s: Account['status']): string {
    return s.charAt(0) + s.slice(1).toLowerCase();
  }
  typeIcon(t: AccountType): string {
    return t === 'SAVINGS' ? 'savings' : t === 'CHECKING' ? 'account_balance_wallet' : 'lock_clock';
  }
  typeLabel(t: AccountType): string {
    return t === 'FIXED_DEPOSIT' ? 'Fixed Deposit' : t.charAt(0) + t.slice(1).toLowerCase();
  }

  private sourceFor(type: AccountType | ''): PageSource<Account> {
    return req => this.svc.list(req.page, req.size, undefined, type || undefined);
  }
}
