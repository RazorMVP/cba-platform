import { Component, inject, OnInit, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { StatusBadgeComponent } from '../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent } from '../../shared/ui/data-grid';
import { provideFormFieldDefaults } from '../../shared/ui/form-field';
import { DialogComponent } from '../../shared/ui/overlay';
import {
  AccountingService, GlAccount, GlAccountRequest,
  GlAccountType, GlAccountUsage,
} from './accounting.service';

type TypeFilter = '' | GlAccountType;
type ModalType  = 'create' | 'edit' | null;

const ACCOUNT_TYPES: GlAccountType[] = ['ASSET', 'LIABILITY', 'EQUITY', 'INCOME', 'EXPENSE'];

/** The backend's reason (envelope `errors[0].message`), or the fallback. */
function apiMessage(err: unknown, fallback: string): string {
  return (err as HttpErrorResponse)?.error?.errors?.[0]?.message ?? fallback;
}

/**
 * Chart of accounts (restyle 3c-1b): `app-data-grid` over every account (disabled ones too — this is where they are
 * enabled again), filtered here. A row opens its account in an `app-dialog`, where it is edited, disabled or enabled:
 * one tab stop per row, the grid's keyboard model. The backend refuses what would change the books already reported
 * — a new type for an account with postings, disabling one with a balance or one something points at (3c-1a) — and
 * its reason is shown as sent.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-gl-accounts',
  standalone: true,
  imports: [
    CommonModule, FormsModule, MatFormFieldModule, MatInputModule, MatSelectModule,
    StatusBadgeComponent, DataGridComponent, DialogComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './gl-accounts.html',
  styleUrl: './gl-accounts.scss',
})
export class GlAccountsComponent implements OnInit {
  private readonly svc = inject(AccountingService);

  @ViewChild('nameCell', { static: true }) nameCell!: TemplateRef<CellContext<GlAccount>>;
  @ViewChild('typeCell', { static: true }) typeCell!: TemplateRef<CellContext<GlAccount>>;
  @ViewChild('manualCell', { static: true }) manualCell!: TemplateRef<CellContext<GlAccount>>;
  @ViewChild('statusCell', { static: true }) statusCell!: TemplateRef<CellContext<GlAccount>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<GlAccount>>;

  readonly rowId = (a: GlAccount): string => a.id;
  columns: CbaColumn<GlAccount>[] = [];

  accounts: GlAccount[] = [];
  filtered: GlAccount[] = [];
  loading = true;
  error   = '';

  searchQuery  = '';
  typeFilter: TypeFilter = '';
  showDisabled = false;

  readonly accountTypes = ACCOUNT_TYPES;
  readonly usages: GlAccountUsage[] = ['HEADER', 'DETAIL'];

  // ── Dialog ─────────────────────────────────────────────────────────────────
  activeModal:   ModalType = null;
  editing: GlAccount | null = null;
  modalWorking   = false;
  modalError     = '';

  form: GlAccountRequest = this.blankForm();

  get editingId(): string { return this.editing?.id ?? ''; }

  /** Parents the backend accepts: an enabled HEADER account of the same type, never the account itself. */
  get headerAccounts(): GlAccount[] {
    return this.accounts.filter(a =>
      a.usage === 'HEADER' && !a.disabled && a.accountType === this.form.accountType && a.id !== this.editingId);
  }

  ngOnInit(): void {
    this.columns = [
      col.text<GlAccount>('glCode', 'GL Code', { width: 110, sortable: true, cellClass: 'gl-code-cell' }),
      col.template<GlAccount>('name', 'Name', this.nameCell, { field: 'name', flex: 1.8, minWidth: 260, sortable: true }),
      col.template<GlAccount>('accountType', 'Type', this.typeCell, { field: 'accountType', width: 130, sortable: true }),
      col.text<GlAccount>('usage', 'Usage', { width: 110, cellClass: 'gl-secondary' }),
      col.template<GlAccount>('manual', 'Manual Entries', this.manualCell, { width: 150 }),
      col.template<GlAccount>('status', 'Status', this.statusCell, { field: 'disabled', width: 120, sortable: true }),
      col.template<GlAccount>('open', 'Open', this.openCell, { width: 56, hideHeader: true }),
    ];
    this.loadAccounts();
  }

  /** Disabled accounts too: this is where they are enabled again (the list leaves them out by default). */
  loadAccounts(): void {
    this.loading = true;
    this.error = '';
    this.svc.listGlAccounts({ includeDisabled: 'true' }).subscribe({
      next: list => {
        this.accounts = list;
        this.applyFilter();
        this.loading = false;
      },
      error: () => { this.error = 'Failed to load GL accounts.'; this.loading = false; },
    });
  }

  applyFilter(): void {
    let result = this.accounts;
    if (!this.showDisabled) result = result.filter(a => !a.disabled);
    if (this.typeFilter)    result = result.filter(a => a.accountType === this.typeFilter);
    const q = this.searchQuery.trim().toLowerCase();
    if (q) result = result.filter(a => a.glCode.toLowerCase().includes(q) || a.name.toLowerCase().includes(q));
    this.filtered = result;
  }

  setType(t: TypeFilter): void {
    this.typeFilter = t;
    this.applyFilter();
  }

  countByType(t: GlAccountType): number {
    return this.accounts.filter(a => a.accountType === t && !a.disabled).length;
  }

  get emptyText(): string {
    return this.searchQuery || this.typeFilter ? 'No accounts match your filter.' : 'No GL accounts configured yet.';
  }

  // ── Disable / enable (from the account's dialog) ───────────────────────────

  toggleDisable(a: GlAccount): void {
    this.modalWorking = true;
    this.modalError = '';
    const call = a.disabled ? this.svc.enableGlAccount(a.id) : this.svc.disableGlAccount(a.id);
    call.subscribe({
      next: updated => {
        this.accounts = this.accounts.map(x => x.id === updated.id ? updated : x);
        this.applyFilter();
        this.modalWorking = false;
        this.activeModal = null;
      },
      error: err => {
        this.modalError = apiMessage(err, a.disabled ? 'Failed to enable the account.' : 'Failed to disable the account.');
        this.modalWorking = false;
      },
    });
  }

  // ── Dialog ─────────────────────────────────────────────────────────────────

  openCreateModal(): void {
    this.activeModal  = 'create';
    this.editing      = null;
    this.form         = this.blankForm();
    this.modalWorking = false;
    this.modalError   = '';
  }

  openEditModal(a: GlAccount): void {
    this.activeModal  = 'edit';
    this.editing      = a;
    this.form = {
      glCode:               a.glCode,
      name:                 a.name,
      accountType:          a.accountType,
      usage:                a.usage,
      manualEntriesAllowed: a.manualEntriesAllowed,
      description:          a.description ?? '',
      parentId:             a.parentId ?? '',
    };
    this.modalWorking = false;
    this.modalError   = '';
  }

  /** A new type drops a parent of the old type (the backend would refuse it). */
  onTypeChange(): void {
    if (this.form.parentId && !this.headerAccounts.some(h => h.id === this.form.parentId)) this.form.parentId = '';
  }

  submitModal(): void {
    if (!this.form.glCode || !this.form.name) return;
    this.modalWorking = true;
    this.modalError = '';
    const req: GlAccountRequest = {
      ...this.form,
      parentId:    this.form.parentId    || undefined,
      description: this.form.description || undefined,
    };
    const creating = this.activeModal === 'create';
    const call = creating ? this.svc.createGlAccount(req) : this.svc.updateGlAccount(this.editingId, req);

    call.subscribe({
      next: a => {
        this.accounts = creating ? [...this.accounts, a] : this.accounts.map(x => x.id === a.id ? a : x);
        this.applyFilter();
        this.modalWorking = false;
        this.activeModal  = null;
      },
      error: err => { this.modalError = apiMessage(err, 'Failed to save GL account.'); this.modalWorking = false; },
    });
  }

  closeModal(): void { if (!this.modalWorking) this.activeModal = null; }

  // ── Display helpers ────────────────────────────────────────────────────────

  typeVariant(t: GlAccountType): 'success' | 'warning' | 'neutral' | 'info' {
    const map: Record<GlAccountType, 'success' | 'warning' | 'neutral' | 'info'> = {
      ASSET:     'success',
      LIABILITY: 'warning',
      EQUITY:    'info',
      INCOME:    'success',
      EXPENSE:   'neutral',
    };
    return map[t];
  }

  typeIcon(t: GlAccountType): string {
    return { ASSET: 'account_balance', LIABILITY: 'trending_down', EQUITY: 'pie_chart', INCOME: 'trending_up', EXPENSE: 'receipt_long' }[t];
  }

  private blankForm(): GlAccountRequest {
    return {
      glCode: '', name: '', accountType: 'ASSET', usage: 'DETAIL',
      manualEntriesAllowed: true, description: '', parentId: '',
    };
  }
}
