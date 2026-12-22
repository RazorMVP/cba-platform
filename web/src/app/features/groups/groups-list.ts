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
import { GroupsService, Group, GroupStatus, CreateGroupRequest, statusLabel, statusVariant } from './groups.service';
import { AdminService } from '../admin/admin.service';

/**
 * Groups (restyle 3a-4b): `app-data-grid` over the whole list (`GET /groups`, sorted and filtered
 * here); a row opens by click or Enter. Filters are labelled Material fields; "New Group" is an
 * `app-dialog` with the office as a combobox (a bank has many branches).
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-groups-list',
  standalone: true,
  imports: [
    CommonModule, FormsModule, MatFormFieldModule, MatInputModule, MatSelectModule,
    StatusBadgeComponent, DataGridComponent, DateInputComponent, DialogComponent, ComboboxComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './groups-list.html',
  styleUrl: './groups-list.scss',
})
export class GroupsListComponent implements OnInit {
  private readonly svc      = inject(GroupsService);
  private readonly adminSvc = inject(AdminService);
  private readonly router   = inject(Router);
  private readonly route    = inject(ActivatedRoute);

  @ViewChild('nameCell', { static: true }) nameCell!: TemplateRef<CellContext<Group>>;
  @ViewChild('statusCell', { static: true }) statusCell!: TemplateRef<CellContext<Group>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<Group>>;

  readonly rowId = (g: Group): string => g.id;
  readonly statusLabel = statusLabel;
  readonly statusVariant = statusVariant;

  groups:   Group[] = [];
  filtered: Group[] = [];
  offices:  ComboOption[] = [];
  columns:  CbaColumn<Group>[] = [];
  loading    = true;
  loadFailed = false;

  searchQuery = '';
  statusFilter: GroupStatus | '' = '';
  readonly statuses: Array<GroupStatus | ''> = ['', 'PENDING', 'ACTIVE', 'CLOSED'];

  // New group dialog
  showCreate    = false;
  createWorking = false;
  createError   = '';
  form: CreateGroupRequest = this.blankForm();

  ngOnInit(): void {
    this.columns = [
      col.template<Group>('name', 'Group Name', this.nameCell, { field: 'name', flex: 1.6, minWidth: 220, sortable: true }),
      col.text<Group>('officeName', 'Office', { flex: 1, sortable: true, cellClass: 'groups-secondary' }),
      col.text<Group>('centerName', 'Center', { flex: 1, sortable: true, cellClass: 'groups-secondary' }),
      col.text<Group>('staffName', 'Loan Officer', { flex: 1, sortable: true, cellClass: 'groups-secondary' }),
      col.count<Group>('memberCount', 'Members', { width: 120, sortable: true }),
      col.template<Group>('status', 'Status', this.statusCell, { field: 'status', width: 130, sortable: true }),
      col.template<Group>('open', 'Open', this.openCell, { width: 56, hideHeader: true }),
    ];
    this.svc.listGroups().subscribe({
      next: list => { this.groups = list; this.applyFilter(); this.loading = false; },
      error: () => { this.loadFailed = true; this.loading = false; },
    });
    this.adminSvc.listOffices().subscribe({
      next: o => this.offices = o.map(x => ({ value: x.id, label: x.name, code: x.externalId })),
    });
  }

  applyFilter(): void {
    const q = this.searchQuery.trim().toLowerCase();
    this.filtered = this.groups.filter(g =>
      (!this.statusFilter || g.status === this.statusFilter) &&
      (!q || g.name.toLowerCase().includes(q) || (g.officeName ?? '').toLowerCase().includes(q)));
  }

  get emptyText(): string {
    return this.searchQuery || this.statusFilter ? 'No groups match your filter.' : 'No groups yet.';
  }

  open(g: Group): void {
    this.router.navigate(['groups', g.id], { relativeTo: this.route });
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
    this.svc.createGroup(this.form).subscribe({
      next: g => {
        this.groups = [...this.groups, g];
        this.applyFilter();
        this.createWorking = false;
        this.showCreate = false;
      },
      error: (e: HttpErrorResponse) => {
        this.createError = e.error?.errors?.[0]?.message ?? 'Failed to create the group.';
        this.createWorking = false;
      },
    });
  }

  private blankForm(): CreateGroupRequest {
    return { name: '', officeId: '' };
  }
}
