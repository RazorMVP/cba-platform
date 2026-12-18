import { Component, DestroyRef, inject, OnInit, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { catchError, EMPTY } from 'rxjs';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent, GridPage, PageSource } from '../../../shared/ui/data-grid';
import { MoneyPipe } from '../../../shared/ui/money';
import { SheetComponent } from '../../../shared/ui/overlay';
import { LoanService, Loan, RepaymentInstallment, isOverdue, stillOwed, installmentDisplayStatus } from './loan.service';

type Variant = 'success' | 'warning' | 'error' | 'info' | 'neutral' | 'primary';
/** A pipeline stage's colour, a design token (they were hex strings here before restyle 3a-3b). */
export type PipelineTone = 'info' | 'warning' | 'success' | 'primary' | 'error' | 'neutral';

/**
 * Loans list (restyle 3a-3b): the table and pager became `app-data-grid` over the same server page
 * (`GET /loans?page&size&status`), and the slide-in panel became `app-sheet`. A row opens the sheet
 * by click or Enter; approving, disbursing and repaying stay on the loan's own page.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-loans-list',
  standalone: true,
  imports: [CommonModule, RouterLink, StatusBadgeComponent, DataGridComponent, SheetComponent, MoneyPipe],
  templateUrl: './loans-list.html',
  styleUrl: './loans-list.scss',
})
export class LoansListComponent implements OnInit {
  private readonly svc = inject(LoanService);
  private readonly destroyRef = inject(DestroyRef);

  @ViewChild('rateCell', { static: true }) rateCell!: TemplateRef<CellContext<Loan>>;
  @ViewChild('statusCell', { static: true }) statusCell!: TemplateRef<CellContext<Loan>>;

  readonly rowId = (l: Loan): string => l.id;

  statusFilter: Loan['status'] | '' = '';
  columns: CbaColumn<Loan>[] = [];
  /** A new function per filter: the grid reloads from page 1 when it changes. */
  source: PageSource<Loan> = this.sourceFor('');
  pageInfo: GridPage | null = null;

  selectedLoan: Loan | null = null;
  schedule: RepaymentInstallment[] = [];
  scheduleLoading = false;

  readonly pipeline: Array<{ label: string; status: Loan['status']; tone: PipelineTone }> = [
    { label: 'Submitted',    status: 'SUBMITTED',              tone: 'info' },
    { label: 'Under Review', status: 'UNDER_REVIEW',           tone: 'warning' },
    { label: 'Approved',     status: 'APPROVED',               tone: 'success' },
    { label: 'Active',       status: 'ACTIVE',                 tone: 'primary' },
    { label: 'In Arrears',   status: 'IN_ARREARS',             tone: 'error' },
    { label: 'Closed',       status: 'CLOSED_OBLIGATIONS_MET', tone: 'neutral' },
  ];

  readonly statusFilters: Array<Loan['status'] | ''> =
    ['', 'SUBMITTED', 'UNDER_REVIEW', 'APPROVED', 'ACTIVE', 'IN_ARREARS', 'CLOSED_OBLIGATIONS_MET'];

  /** Loans per pipeline stage (one `size=1` request each, `GET /loans?status=`); absent = unknown. */
  counts: Partial<Record<Loan['status'], number>> = {};

  ngOnInit(): void {
    this.columns = [
      col.text<Loan>('loanAccountNumber', 'Loan #', { width: 150, cellClass: 'loans-mono' }),
      col.text<Loan>('customerName', 'Customer', { flex: 1.3, minWidth: 170 }),
      col.text<Loan>('productName', 'Product', { flex: 1, minWidth: 150, cellClass: 'loans-secondary' }),
      col.money<Loan>('principalAmount', 'Principal', { width: 160, currency: l => l.currencyCode }),
      col.money<Loan>('outstandingBalance', 'Outstanding', { width: 160, currency: l => l.currencyCode }),
      col.template<Loan>('interestRate', 'Rate', this.rateCell, { field: 'interestRate', width: 90 }),
      col.template<Loan>('status', 'Status', this.statusCell, { field: 'status', width: 140 }),
      col.date<Loan>('createdAt', 'Created', { format: 'mediumDate', width: 130, cellClass: 'loans-secondary' }),
    ];

    for (const stage of this.pipeline) {
      // A failed count leaves the stage at "—"; the list reports its own failure.
      this.svc.list(0, 1, stage.status)
        .pipe(catchError(() => EMPTY), takeUntilDestroyed(this.destroyRef))
        .subscribe(p => (this.counts = { ...this.counts, [stage.status]: p.totalElements }));
    }
  }

  onFilter(status: Loan['status'] | ''): void {
    this.statusFilter = status;
    this.source = this.sourceFor(status);
  }

  onPage(page: GridPage): void { this.pageInfo = page; }

  selectLoan(loan: Loan): void {
    this.selectedLoan = loan;
    this.schedule = [];
    this.scheduleLoading = true;
    this.svc.getSchedule(loan.id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        // A late answer for a loan no longer open is dropped.
        next: s => { if (this.selectedLoan?.id === loan.id) { this.schedule = s; this.scheduleLoading = false; } },
        error: () => { if (this.selectedLoan?.id === loan.id) this.scheduleLoading = false; },
      });
  }

  closeLoan(): void {
    this.selectedLoan = null;
    this.schedule = [];
    this.scheduleLoading = false;
  }

  repaidPct(loan: Loan): number {
    if (!loan.principalAmount) return 0;
    return Math.round((1 - loan.outstandingBalance / loan.principalAmount) * 100);
  }

  statusVariant(s: Loan['status']): Variant {
    const map: Partial<Record<Loan['status'], Variant>> = {
      ACTIVE: 'primary', SUBMITTED: 'info', UNDER_REVIEW: 'warning',
      APPROVED: 'success', DISBURSED: 'success',
      IN_ARREARS: 'error', WRITTEN_OFF: 'error', FORECLOSED: 'error', REJECTED: 'error',
      CLOSED_OBLIGATIONS_MET: 'neutral',
    };
    return map[s] ?? 'neutral';
  }

  statusLabel(s: Loan['status'] | ''): string {
    if (!s) return 'All';
    const map: Partial<Record<Loan['status'], string>> = {
      SUBMITTED: 'Submitted', UNDER_REVIEW: 'Under Review', APPROVED: 'Approved',
      DISBURSED: 'Disbursed', ACTIVE: 'Active', IN_ARREARS: 'In Arrears',
      CLOSED_OBLIGATIONS_MET: 'Closed', WRITTEN_OFF: 'Written Off',
      FORECLOSED: 'Foreclosed', REJECTED: 'Rejected',
    };
    return map[s] ?? s;
  }

  /** Fallen due and not settled (row highlight), and the badge status that follows from it. */
  readonly isOverdue = isOverdue;
  readonly displayStatus = installmentDisplayStatus;

  installmentVariant(i: RepaymentInstallment): Variant {
    return i.status === 'PAID' || i.status === 'WAIVED' ? 'success'
         : isOverdue(i) ? 'error'
         : i.status === 'PARTIALLY_PAID' ? 'warning'
         : 'neutral';
  }

  get overdueCount(): number {
    return this.schedule.filter(isOverdue).length;
  }

  get overdueTotal(): number {
    return this.schedule.filter(isOverdue).reduce((sum, i) => sum + stillOwed(i), 0);
  }

  private sourceFor(status: Loan['status'] | ''): PageSource<Loan> {
    return req => this.svc.list(req.page, req.size, status || undefined);
  }
}
