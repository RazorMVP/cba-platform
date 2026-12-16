import { Component, DestroyRef, inject, OnInit, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { catchError, debounceTime, distinctUntilChanged, EMPTY, Subject } from 'rxjs';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { AvatarComponent } from '../../../shared/ui/avatar';
import { CbaColumn, CellContext, col, DataGridComponent, GridPage, PageSource } from '../../../shared/ui/data-grid';
import { provideFormFieldDefaults } from '../../../shared/ui/form-field';
import { CustomerService, Customer, KycStatus } from './customer.service';

/**
 * Customers list (restyle 3a-1): the hand-written table and pager became `app-data-grid` over the
 * same server page (`GET /customers?page&size&search&kycStatus`); a row opens by click or Enter.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-customers-list',
  standalone: true,
  imports: [
    CommonModule, RouterLink, FormsModule, MatFormFieldModule, MatInputModule,
    StatusBadgeComponent, AvatarComponent, DataGridComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './customers-list.html',
  styleUrl: './customers-list.scss',
})
export class CustomersListComponent implements OnInit {
  private readonly svc = inject(CustomerService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);
  private readonly search$ = new Subject<string>();

  @ViewChild('customerCell', { static: true }) customerCell!: TemplateRef<CellContext<Customer>>;
  @ViewChild('kycCell', { static: true }) kycCell!: TemplateRef<CellContext<Customer>>;
  @ViewChild('phoneCell', { static: true }) phoneCell!: TemplateRef<CellContext<Customer>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<Customer>>;

  readonly rowId = (c: Customer): string => c.id;

  searchQuery = '';
  activeFilter: KycStatus | '' = '';

  columns: CbaColumn<Customer>[] = [];
  /** A new function per search or filter: the grid reloads from page 1 when it changes. */
  source: PageSource<Customer> = this.sourceFor('', '');
  pageInfo: GridPage | null = null;

  /** Customers per KYC status, for the stat cards (one `size=1` request each); absent = unknown. */
  counts: Partial<Record<KycStatus, number>> = {};

  readonly kycFilters: Array<{ label: string; value: KycStatus | '' }> = [
    { label: 'All',         value: '' },
    { label: 'Active',      value: 'ACTIVE' },
    { label: 'Pending KYC', value: 'PENDING_KYC' },
    { label: 'Suspended',   value: 'SUSPENDED' },
    { label: 'Closed',      value: 'CLOSED' },
  ];

  ngOnInit(): void {
    this.columns = [
      col.template<Customer>('customer', 'Customer', this.customerCell, { flex: 1.2, minWidth: 220 }),
      col.text<Customer>('email', 'Email', { flex: 1.5, minWidth: 200, cellClass: 'customers-secondary' }),
      col.template<Customer>('phone', 'Phone', this.phoneCell, { width: 170 }),
      col.template<Customer>('kycStatus', 'KYC Status', this.kycCell, { field: 'kycStatus', width: 150 }),
      col.date<Customer>('createdAt', 'Joined', { format: 'mediumDate', width: 130, cellClass: 'customers-secondary' }),
      col.template<Customer>('open', 'Open', this.openCell, { width: 56, hideHeader: true }),
    ];

    for (const f of this.kycFilters) {
      const status = f.value;
      if (!status) continue;
      // A failed count leaves the card at "—"; the list reports its own failure.
      this.svc.list(0, 1, undefined, status)
        .pipe(catchError(() => EMPTY), takeUntilDestroyed(this.destroyRef))
        .subscribe(p => (this.counts = { ...this.counts, [status]: p.totalElements }));
    }

    this.search$
      .pipe(debounceTime(300), distinctUntilChanged(), takeUntilDestroyed(this.destroyRef))
      .subscribe(q => (this.source = this.sourceFor(q, this.activeFilter)));
  }

  onSearch(q: string): void { this.search$.next(q); }

  onFilter(f: KycStatus | ''): void {
    this.activeFilter = f;
    this.source = this.sourceFor(this.searchQuery, f);
  }

  onPage(page: GridPage): void { this.pageInfo = page; }

  countFor(status: KycStatus | ''): number | undefined {
    return status ? this.counts[status] : undefined;
  }

  open(c: Customer): void {
    this.router.navigate([c.id], { relativeTo: this.route });
  }

  initials(c: Customer): string {
    return `${c.firstName?.[0] ?? ''}${c.lastName?.[0] ?? ''}`.toUpperCase();
  }
  kycVariant(status: KycStatus): 'success' | 'warning' | 'error' | 'neutral' {
    return status === 'ACTIVE'      ? 'success'
         : status === 'PENDING_KYC' ? 'warning'
         : status === 'SUSPENDED'   ? 'error'
         : 'neutral';
  }
  kycLabel(status: KycStatus): string {
    return status === 'PENDING_KYC' ? 'Pending KYC' : status.charAt(0) + status.slice(1).toLowerCase();
  }

  private sourceFor(search: string, status: KycStatus | ''): PageSource<Customer> {
    return req => this.svc.list(req.page, req.size, search || undefined, status || undefined);
  }
}
