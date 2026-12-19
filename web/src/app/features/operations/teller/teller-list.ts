import { Component, inject, OnInit, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, Router } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent } from '../../../shared/ui/data-grid';
import { DateInputComponent, provideFormFieldDefaults } from '../../../shared/ui/form-field';
import { DialogComponent } from '../../../shared/ui/overlay';
import { TellerService, Teller, TellerRequest, TellerStatus } from './teller.service';
import { toIsoDate } from '../../../shared/ui/form-field/dmy-date';

/**
 * Teller desks (restyle 3a-3b): the table became `app-data-grid` over the whole list
 * (`GET /tellers`, small — sorted and filtered here); a row opens by click or Enter. The filters
 * are labelled Material fields and "New Teller" is an `app-dialog`.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-teller-list',
  standalone: true,
  imports: [
    CommonModule, FormsModule, MatFormFieldModule, MatInputModule, MatSelectModule,
    StatusBadgeComponent, DataGridComponent, DateInputComponent, DialogComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './teller-list.html',
  styleUrl: './teller-list.scss',
})
export class TellerListComponent implements OnInit {
  private readonly svc = inject(TellerService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  @ViewChild('nameCell', { static: true }) nameCell!: TemplateRef<CellContext<Teller>>;
  @ViewChild('statusCell', { static: true }) statusCell!: TemplateRef<CellContext<Teller>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<Teller>>;

  readonly rowId = (t: Teller): string => t.id;

  tellers: Teller[]         = [];
  filtered: Teller[]        = [];
  loading                   = true;
  loadFailed                = false;
  searchQuery               = '';
  statusFilter: TellerStatus | '' = '';
  columns: CbaColumn<Teller>[] = [];

  // New teller dialog
  showCreateModal = false;
  createWorking   = false;
  createError     = '';
  form: TellerRequest = { name: '', branchCode: '', startDate: '' };

  readonly statuses: Array<TellerStatus | ''> = ['', 'INACTIVE', 'ACTIVE', 'CLOSED'];

  ngOnInit(): void {
    // The whole list is here, so every column sorts (in the browser).
    this.columns = [
      col.template<Teller>('name', 'Name', this.nameCell, { field: 'name', flex: 1.5, minWidth: 220, sortable: true }),
      col.text<Teller>('branchCode', 'Branch Code', { width: 140, sortable: true, cellClass: ['teller-mono', 'teller-secondary'] }),
      col.date<Teller>('startDate', 'Start Date', { format: 'mediumDate', width: 140, sortable: true, cellClass: 'teller-secondary' }),
      col.date<Teller>('endDate', 'End Date', { format: 'mediumDate', width: 140, sortable: true, cellClass: 'teller-secondary' }),
      col.template<Teller>('status', 'Status', this.statusCell, { field: 'status', width: 130, sortable: true }),
      col.template<Teller>('open', 'Open', this.openCell, { width: 56, hideHeader: true }),
    ];

    this.svc.list().subscribe({
      next:  t  => { this.tellers = t; this.applyFilter(); this.loading = false; },
      error: () => { this.loadFailed = true; this.loading = false; },
    });
  }

  applyFilter(): void {
    const q = this.searchQuery.toLowerCase();
    this.filtered = this.tellers.filter(t => {
      const matchSearch = !q ||
        t.name.toLowerCase().includes(q) ||
        t.branchCode.toLowerCase().includes(q);
      const matchStatus = !this.statusFilter || t.status === this.statusFilter;
      return matchSearch && matchStatus;
    });
  }

  get emptyText(): string {
    return this.searchQuery || this.statusFilter ? 'No tellers match your filter.' : 'No teller desks configured yet.';
  }

  open(t: Teller): void {
    this.router.navigate([t.id], { relativeTo: this.route });
  }

  openCreateModal(): void {
    this.showCreateModal = true;
    this.createError     = '';
    this.createWorking   = false;
    this.form = { name: '', branchCode: '', startDate: toIsoDate(new Date()) };
  }

  submitCreate(): void {
    if (!this.form.name || !this.form.branchCode || !this.form.startDate) return;
    this.createWorking = true;
    this.createError   = '';
    this.svc.create(this.form).subscribe({
      next: t => {
        this.tellers = [...this.tellers, t];
        this.applyFilter();
        this.createWorking   = false;
        this.showCreateModal = false;
      },
      error: () => { this.createError = 'Failed to create teller. Check the details and try again.'; this.createWorking = false; },
    });
  }

  closeCreateModal(): void { if (!this.createWorking) this.showCreateModal = false; }

  statusVariant(s: string): 'success' | 'warning' | 'error' | 'neutral' {
    return s === 'ACTIVE' ? 'success' : s === 'INACTIVE' ? 'warning' : 'neutral';
  }
  statusLabel(s: TellerStatus | ''): string {
    return s ? s.charAt(0) + s.slice(1).toLowerCase() : 'All statuses';
  }
}
