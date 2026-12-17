import { Component, inject, OnInit, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { CommonModule, DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AdminService, AuditLog, AuditFilter, DecisionReason, RedactionBasis } from './admin.service';
import { CbaColumn, CellContext, col, DataGridComponent, GridPage, PageSource } from '../../shared/ui/data-grid';
import { DialogComponent, SheetComponent } from '../../shared/ui/overlay';
import { DateInputComponent, provideFormFieldDefaults } from '../../shared/ui/form-field';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';

const ENTITY_TYPES = [
  'CUSTOMER', 'ACCOUNT', 'LOAN', 'PAYMENT', 'USER', 'ROLE',
  'LOAN_PRODUCT', 'DEPOSIT_PRODUCT', 'TELLER', 'CASHIER', 'SESSION',
  'GL_ACCOUNT', 'JOURNAL_ENTRY', 'GL_CLOSURE', 'CARD', 'DISPUTE',
];

export const REDACTION_BASES: { value: RedactionBasis; label: string }[] = [
  { value: 'DATA_SUBJECT_REQUEST', label: 'Data subject request' },
  { value: 'DPO_INSTRUCTION',      label: 'Data protection officer instruction' },
  { value: 'RECORDED_IN_ERROR',    label: 'Recorded in error' },
];

/** Same rule as the server: a ticket number, not free text (it must not become a second copy of personal data). */
const REFERENCE_PATTERN = /^[A-Za-z0-9._/#-]{1,64}$/;

/** Newest first until the user sorts the Timestamp column themselves. */
const DEFAULT_SORT = 'changedAt,desc';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-audit-log',
  standalone: true,
  imports: [
    CommonModule, FormsModule, DatePipe, DataGridComponent, SheetComponent, DialogComponent, DateInputComponent,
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

  // ── Decision reason (kept outside the audit log; the entry holds `reasonId`) ──
  readonly redactionBases = REDACTION_BASES;
  reason: DecisionReason | null = null;
  reasonState: 'none' | 'loading' | 'loaded' | 'error' = 'none';
  reasonError = '';
  redactOpen = false;
  redactBasis: RedactionBasis | null = null;
  redactReference = '';
  redactWorking = false;
  redactError = '';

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
    this.loadReason(reasonIdOf(row.newValues));
  }

  closeDetail(): void {
    this.selected = null;
    this.reason = null;
    this.reasonState = 'none';
    this.redactOpen = false;
  }

  basisLabel(basis?: RedactionBasis | null): string {
    return REDACTION_BASES.find(b => b.value === basis)?.label ?? basis ?? '';
  }

  // ── Redaction ────────────────────────────────────────────────────────────
  openRedact(): void {
    this.redactBasis = null;
    this.redactReference = '';
    this.redactError = '';
    this.redactOpen = true;
  }

  closeRedact(): void {
    if (this.redactWorking) return;
    this.redactOpen = false;
  }

  get referenceInvalid(): boolean {
    const ref = this.redactReference.trim();
    return ref.length > 0 && !REFERENCE_PATTERN.test(ref);
  }

  submitRedact(): void {
    if (!this.reason || !this.redactBasis || this.referenceInvalid || this.redactWorking) return;
    this.redactWorking = true;
    this.redactError = '';
    const ref = this.redactReference.trim() || undefined;
    this.svc.redactDecisionReason(this.reason.id, this.redactBasis, ref).subscribe({
      next: r => {
        this.reason = r;
        this.redactWorking = false;
        this.redactOpen = false;
      },
      error: err => {
        this.redactError = messageOf(err, 'The reason could not be redacted.');
        this.redactWorking = false;
      },
    });
  }

  private loadReason(id: string | null): void {
    this.reason = null;
    this.reasonError = '';
    if (!id) { this.reasonState = 'none'; return; }
    this.reasonState = 'loading';
    this.svc.getDecisionReason(id).subscribe({
      next: r => {
        if (this.selected && reasonIdOf(this.selected.newValues) === r.id) {
          this.reason = r;
          this.reasonState = 'loaded';
        }
      },
      error: err => {
        this.reasonState = 'error';
        this.reasonError = err?.status === 403
          ? 'Only administrators can read decision reasons.'
          : messageOf(err, 'The reason could not be loaded.');
      },
    });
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

/** The `reasonId` an audit entry records instead of the reason text, if any. */
export function reasonIdOf(newValues?: string): string | null {
  if (!newValues) return null;
  try {
    const v = JSON.parse(newValues) as unknown;
    if (v && typeof v === 'object' && !Array.isArray(v)) {
      const id = (v as Record<string, unknown>)['reasonId'];
      return typeof id === 'string' && id ? id : null;
    }
  } catch { /* not JSON: no reason */ }
  return null;
}

function messageOf(err: unknown, fallback: string): string {
  const body = (err as { error?: { errors?: { message?: string }[] } } | null)?.error;
  return body?.errors?.[0]?.message || fallback;
}
