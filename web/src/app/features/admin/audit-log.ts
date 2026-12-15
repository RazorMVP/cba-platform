import { Component, inject, OnInit, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { CommonModule, DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AdminService, AuditLog, AuditFilter } from './admin.service';
import { CbaColumn, CellContext, col, DataGridComponent, GridPage, PageSource } from '../../shared/ui/data-grid';
import { SheetComponent } from '../../shared/ui/overlay';
import { DateInputComponent, provideFormFieldDefaults } from '../../shared/ui/form-field';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';

const ENTITY_TYPES = [
  'CUSTOMER', 'ACCOUNT', 'LOAN', 'PAYMENT', 'USER', 'ROLE',
  'LOAN_PRODUCT', 'DEPOSIT_PRODUCT', 'TELLER', 'CASHIER', 'SESSION',
  'GL_ACCOUNT', 'JOURNAL_ENTRY', 'GL_CLOSURE', 'CARD', 'DISPUTE',
];

/** Newest first until the user sorts the Timestamp column themselves. */
const DEFAULT_SORT = 'changedAt,desc';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-audit-log',
  standalone: true,
  imports: [
    CommonModule, FormsModule, DatePipe, DataGridComponent, SheetComponent, DateInputComponent,
    MatFormFieldModule, MatInputModule, MatSelectModule,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './audit-log.html',
  styleUrl: './audit-log.scss',
})
export class AuditLogComponent implements OnInit {
  private readonly svc = inject(AdminService);

  @ViewChild('entityTypeCell', { static: true }) entityTypeCell!: TemplateRef<CellContext<AuditLog>>;
  @ViewChild('actionCell', { static: true }) actionCell!: TemplateRef<CellContext<AuditLog>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<AuditLog>>;

  readonly entityTypes = ENTITY_TYPES;
  readonly defaultSort = DEFAULT_SORT;
  readonly rowId = (row: AuditLog): string => row.id;

  // ── Filter state ─────────────────────────────────────────────────────────
  filter: AuditFilter = {};
  pendingFilter: AuditFilter = {};

  // ── Grid ─────────────────────────────────────────────────────────────────
  columns: CbaColumn<AuditLog>[] = [];
  /** A new function per filter change: the grid reloads from page 1 when it changes. */
  source: PageSource<AuditLog> = this.sourceFor({});
  pageInfo: GridPage | null = null;

  // ── Detail sheet ─────────────────────────────────────────────────────────
  selected: AuditLog | null = null;

  ngOnInit(): void {
    this.columns = [
      col.date<AuditLog>('changedAt', 'Timestamp', {
        format: 'dd MMM yyyy, HH:mm:ss', flex: 1.4, minWidth: 190, sortable: true,
        initialSort: 'desc', cellClass: 'audit-mono',
      }),
      col.template<AuditLog>('entityType', 'Entity Type', this.entityTypeCell, { field: 'entityType', minWidth: 150 }),
      col.text<AuditLog>('entityId', 'Entity ID', { flex: 1.6, minWidth: 180, cellClass: 'audit-mono' }),
      col.template<AuditLog>('action', 'Action', this.actionCell, { field: 'action', flex: 1.2, minWidth: 150 }),
      col.text<AuditLog>('changedBy', 'Changed By', { minWidth: 120 }),
      col.template<AuditLog>('open', 'Details', this.openCell, { width: 64, hideHeader: true }),
    ];
  }

  applyFilter(): void {
    this.filter = { ...this.pendingFilter };
    this.source = this.sourceFor(this.filter);
  }

  clearFilter(): void {
    this.pendingFilter = {};
    this.filter        = {};
    this.source = this.sourceFor(this.filter);
  }

  onPage(page: GridPage): void {
    this.pageInfo = page;
  }

  openDetail(row: AuditLog): void {
    this.selected = row;
  }

  closeDetail(): void {
    this.selected = null;
  }

  // ── Helpers ──────────────────────────────────────────────────────────────
  prettyJson(raw?: string): string {
    if (!raw) return '';
    try { return JSON.stringify(JSON.parse(raw), null, 2); }
    catch { return raw; }
  }

  actionVariant(action: string): string {
    const a = action.toUpperCase();
    if (/^(CREATE|ISSUE|DISBURSE|OPEN)/.test(a)) return 'info';
    if (/^(APPROVE|ACTIVATE|ENABLE|REACTIVATE|AUTHORISE)/.test(a)) return 'success';
    if (/^(REJECT|DELETE|CLOSE|CANCEL|BLOCK|DISABLE|WRITE_OFF|REVOKE)/.test(a)) return 'error';
    if (/^(UPDATE|MODIFY|CHANGE|RESCHEDULE|REAGE)/.test(a)) return 'warning';
    return 'neutral';
  }

  entityVariant(type: string): string {
    const t = type.toUpperCase();
    if (t === 'CUSTOMER') return 'primary';
    if (t === 'LOAN')     return 'warning';
    if (/ACCOUNT/.test(t)) return 'info';
    if (t === 'PAYMENT')  return 'success';
    if (/USER|ROLE/.test(t)) return 'neutral';
    return 'neutral';
  }

  private sourceFor(filter: AuditFilter): PageSource<AuditLog> {
    return req => this.svc.listAuditLogs(req.page, filter, req.sort ?? DEFAULT_SORT, req.size);
  }
}
