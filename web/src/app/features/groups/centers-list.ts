import { Component, inject, OnInit, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router } from '@angular/router';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { StatusBadgeComponent } from '../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent } from '../../shared/ui/data-grid';
import { DateInputComponent, provideFormFieldDefaults } from '../../shared/ui/form-field';
import { DialogComponent } from '../../shared/ui/overlay';
import { ComboboxComponent, ComboOption } from '../../shared/ui/combobox';
import { GroupsService, Center, GroupStatus, CreateCenterRequest, statusLabel, statusVariant } from './groups.service';
import { AdminService } from '../admin/admin.service';

/**
 * Centers (restyle 3a-4b): the same layout as the groups list — `app-data-grid` over `GET /centers`,
 * Material filters, and "New Center" as an `app-dialog` with the office as a combobox.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-centers-list',
  standalone: true,
  imports: [
    CommonModule, FormsModule, MatFormFieldModule, MatInputModule, MatSelectModule,
    StatusBadgeComponent, DataGridComponent, DateInputComponent, DialogComponent, ComboboxComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './centers-list.html',
  styleUrl: './centers-list.scss',
})
export class CentersListComponent implements OnInit {
  private readonly svc      = inject(GroupsService);
  private readonly adminSvc = inject(AdminService);
  private readonly router   = inject(Router);
  private readonly route    = inject(ActivatedRoute);

  @ViewChild('nameCell', { static: true }) nameCell!: TemplateRef<CellContext<Center>>;
  @ViewChild('statusCell', { static: true }) statusCell!: TemplateRef<CellContext<Center>>;
  @ViewChild('dayCell', { static: true }) dayCell!: TemplateRef<CellContext<Center>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<Center>>;

  readonly rowId = (c: Center): string => c.id;
  readonly statusLabel = statusLabel;
  readonly statusVariant = statusVariant;

  centers:  Center[] = [];
  filtered: Center[] = [];
  offices:  ComboOption[] = [];
  columns:  CbaColumn<Center>[] = [];
  loading    = true;
  loadFailed = false;

  searchQuery = '';
  statusFilter: GroupStatus | '' = '';
  readonly statuses: Array<GroupStatus | ''> = ['', 'PENDING', 'ACTIVE', 'CLOSED'];

  // New center dialog
  showCreate    = false;
  createWorking = false;
  createError   = '';
  form: CreateCenterRequest = this.blankForm();

  ngOnInit(): void {
    this.columns = [
      col.template<Center>('name', 'Center Name', this.nameCell, { field: 'name', flex: 1.6, minWidth: 220, sortable: true }),
      col.text<Center>('officeName', 'Office', { flex: 1, sortable: true, cellClass: 'groups-secondary' }),
      col.text<Center>('staffName', 'Loan Officer', { flex: 1, sortable: true, cellClass: 'groups-secondary' }),
      col.template<Center>('meetingDayOfWeek', 'Meets On', this.dayCell, { field: 'meetingDayOfWeek', width: 140, sortable: true }),
      col.count<Center>('groupCount', 'Groups', { width: 110, sortable: true }),
      col.template<Center>('status', 'Status', this.statusCell, { field: 'status', width: 130, sortable: true }),
      col.template<Center>('open', 'Open', this.openCell, { width: 56, hideHeader: true }),
    ];
    this.svc.listCenters().subscribe({
      next: list => { this.centers = list; this.applyFilter(); this.loading = false; },
      error: () => { this.loadFailed = true; this.loading = false; },
    });
    this.adminSvc.listOffices().subscribe({
      next: o => this.offices = o.map(x => ({ value: x.id, label: x.name, code: x.externalId })),
    });
  }

  applyFilter(): void {
    const q = this.searchQuery.trim().toLowerCase();
    this.filtered = this.centers.filter(c =>
      (!this.statusFilter || c.status === this.statusFilter) &&
      (!q || c.name.toLowerCase().includes(q) || (c.officeName ?? '').toLowerCase().includes(q)));
  }

  get emptyText(): string {
    return this.searchQuery || this.statusFilter ? 'No centers match your filter.' : 'No centers yet.';
  }

  open(c: Center): void {
    this.router.navigate([c.id], { relativeTo: this.route });
  }

  openCreate(): void {
    this.showCreate = true; this.form = this.blankForm();
    this.createWorking = false; this.createError = '';
  }

  closeCreate(): void { if (!this.createWorking) this.showCreate = false; }

  submitCreate(): void {
    if (!this.form.name || !this.form.officeId) return;
    this.createWorking = true;
    this.createError = '';
    this.svc.createCenter(this.form).subscribe({
      next: c => {
        this.centers = [...this.centers, c];
        this.applyFilter();
        this.createWorking = false;
        this.showCreate = false;
      },
      error: (e: HttpErrorResponse) => {
        this.createError = e.error?.errors?.[0]?.message ?? 'Failed to create the center.';
        this.createWorking = false;
      },
    });
  }

  private blankForm(): CreateCenterRequest {
    return { name: '', officeId: '' };
  }
}
