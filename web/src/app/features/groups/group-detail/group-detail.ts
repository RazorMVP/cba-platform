import { Component, DestroyRef, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Subject, debounceTime, distinctUntilChanged, map, of, switchMap, catchError } from 'rxjs';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { ComboboxComponent, ComboOption } from '../../../shared/ui/combobox';
import { DateInputComponent, provideFormFieldDefaults, toIsoDate } from '../../../shared/ui/form-field';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { DialogComponent } from '../../../shared/ui/overlay';
import { MoneyPipe } from '../../../shared/ui/money';
import {
  GroupsService, Group, GroupMember, CollectionSheet, CollectionSheetItem, CollectionLine, GlimShare,
  SaveCollectionSheetRequest, statusLabel, statusVariant,
} from '../groups.service';
import { Account, AccountService } from '../../operations/accounts/account.service';
import { Teller, TellerService, TellerSession } from '../../operations/teller/teller.service';
import { AdminService } from '../../admin/admin.service';
import { CustomerService } from '../../operations/customers/customer.service';

type Tab = 'members' | 'collection-sheet' | 'glim' | 'staff';

/** One member's line in the Record collections dialog (G1b-2). */
interface RecordLine {
  item: CollectionSheetItem;
  /** What the member paid; prefilled with what is due, in whole minor units. */
  amount: number | null;
  method: 'CASH' | 'ACCOUNT';
  /** '' = the loan's linked account (nothing is sent; the backend uses it). */
  accountId: string;
  accounts: Account[] | null;
  error: string;
}

/** Collected on a saved sheet, or to be collected on the review step: one line per currency. */
interface CurrencyTotal { currencyCode: string; cash: number; account: number; total: number; }

/**
 * One group (restyle 3a-4b). Tabs are `aria-pressed` buttons; the tables stay the shared
 * `.data-table` (detail tabs). Add Member and Assign Staff are `app-dialog`s with comboboxes — the
 * customer is found by name or number on the server (they took a pasted UUID) — and the meeting
 * date is `app-date-input`. Activate, remove and staff changes now say when they fail.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-group-detail',
  standalone: true,
  imports: [
    CommonModule, FormsModule, RouterLink, StatusBadgeComponent, MoneyPipe,
    ComboboxComponent, DateInputComponent, DialogComponent,
    MatFormFieldModule, MatInputModule, MatSelectModule,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './group-detail.html',
  styleUrl: './group-detail.scss',
})
export class GroupDetailComponent implements OnInit {
  private readonly svc         = inject(GroupsService);
  private readonly adminSvc    = inject(AdminService);
  private readonly customerSvc = inject(CustomerService);
  private readonly accountSvc  = inject(AccountService);
  private readonly tellerSvc   = inject(TellerService);
  private readonly route       = inject(ActivatedRoute);
  private readonly destroyRef  = inject(DestroyRef);

  readonly statusLabel = statusLabel;
  readonly statusVariant = statusVariant;
  readonly tabs: Array<{ id: Tab; label: string }> = [
    { id: 'members', label: 'Members' },
    { id: 'collection-sheet', label: 'Collection Sheet' },
    { id: 'glim', label: 'Group Loans' },
    { id: 'staff', label: 'Staff' },
  ];

  group:   Group | null           = null;
  members: GroupMember[]          = [];
  sheet:   CollectionSheet | null = null;
  glim:    GlimShare[]            = [];
  glimLoaded = false;

  loading      = true;
  error        = '';
  actionError  = '';
  activeTab:   Tab = 'members';
  sheetDate: string | null = null;
  sheetLoading = false;
  sheetError   = '';
  sheetsLoaded = false;

  // ── Record collections (G1b-2) ─────────────────────────────────────────────
  recordOpen    = false;
  recordStep: 'edit' | 'review' = 'edit';
  lines: RecordLine[] = [];
  tellers: Teller[] = [];
  tellerId      = '';
  tillSessions: TellerSession[] = [];
  sessionId     = '';
  recordWorking = false;
  recordErrors: string[] = [];

  // ── Delete an unsaved sheet ────────────────────────────────────────────────
  deleteOpen    = false;
  deleteWorking = false;
  deleteError   = '';

  // ── Add member dialog ──────────────────────────────────────────────────────
  addMemberOpen   = false;
  newCustomerId: string | null = null;
  customerOptions: ComboOption[] = [];
  memberWorking   = false;
  memberError     = '';
  private readonly customerQuery = new Subject<string>();

  // ── Assign staff dialog ────────────────────────────────────────────────────
  staffOpen      = false;
  newStaffId: string | null = null;
  staffOptions: ComboOption[] = [];
  staffWorking   = false;
  staffError     = '';

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id')!;
    this.svc.getGroup(id).subscribe({
      next: g => { this.group = g; this.loading = false; this.loadMembers(id); },
      error: () => { this.error = 'Failed to load group.'; this.loading = false; },
    });
    // Names are searched on the server (blind index); the newest answer wins.
    this.customerQuery.pipe(
      map(q => q.trim()),
      debounceTime(250),
      distinctUntilChanged(),
      switchMap(q => q.length < 2 ? of([]) : this.customerSvc.list(0, 20, q).pipe(
        map(p => p.content.map(c => ({
          value: c.id, label: `${c.firstName} ${c.lastName}`, code: c.externalId,
        }) as ComboOption)),
        catchError(() => of([] as ComboOption[])),
      )),
      takeUntilDestroyed(this.destroyRef),
    ).subscribe(options => this.customerOptions = options);
  }

  loadMembers(id: string): void {
    this.svc.getGroupMembers(id).subscribe({ next: m => this.members = m });
  }

  switchTab(tab: Tab): void {
    this.activeTab = tab;
    if (!this.group) return;
    if (tab === 'collection-sheet' && !this.sheetsLoaded) {
      // The sheet waiting to be saved, else the latest meeting's — it was only shown after Generate.
      this.svc.listCollectionSheets(this.group.id).subscribe({
        next: sheets => {
          this.sheetsLoaded = true;
          if (!this.sheet) this.sheet = sheets.find(s => s.status === 'PENDING') ?? sheets[0] ?? null;
        },
        error: () => { this.sheetsLoaded = true; },
      });
    }
    if (tab === 'glim' && !this.glimLoaded) {
      this.svc.getGlimShares(this.group.id).subscribe({
        next: rows => { this.glim = rows; this.glimLoaded = true; },
      });
    }
  }

  generateSheet(): void {
    if (!this.group || !this.sheetDate) return;
    const groupId = this.group.id;
    const date = this.sheetDate;
    this.sheetLoading = true;
    this.sheetError = '';
    this.svc.generateCollectionSheet(groupId, date).subscribe({
      next: s => { this.sheet = s; this.sheetLoading = false; },
      error: e => {
        // A sheet already exists for that meeting: show it rather than nothing.
        if (e?.error?.errors?.[0]?.code === 'SHEET_EXISTS') {
          this.svc.listCollectionSheets(groupId).subscribe({
            next: sheets => { this.sheet = sheets.find(s => s.meetingDate === date) ?? null; this.sheetLoading = false; },
            error: () => { this.sheetError = 'Failed to load the collection sheet.'; this.sheetLoading = false; },
          });
          return;
        }
        this.sheetError = e?.error?.errors?.[0]?.message || 'Failed to generate the collection sheet.';
        this.sheetLoading = false;
      },
    });
  }

  /** The bank's today, the day a sheet can be saved on (it is saved on its meeting day). */
  get today(): string { return toIsoDate(new Date()); }

  get canRecord(): boolean {
    return !!this.sheet && this.sheet.status === 'PENDING' && this.sheet.items.length > 0
      && this.sheet.meetingDate === this.today;
  }

  // ── Record collections ─────────────────────────────────────────────────────
  openRecord(): void {
    if (!this.sheet) return;
    this.lines = this.sheet.items.map(item => ({
      item, amount: wholeUnits(item.dueAmount, item.currencyCode), method: 'CASH', accountId: '',
      accounts: null, error: '',
    }));
    this.recordStep = 'edit';
    this.recordErrors = [];
    this.recordWorking = false;
    this.tellerId = ''; this.tillSessions = []; this.sessionId = '';
    this.recordOpen = true;
    if (!this.tellers.length) {
      this.tellerSvc.list().subscribe({ next: t => this.tellers = t.filter(x => x.status === 'ACTIVE') });
    }
  }

  closeRecord(): void { if (!this.recordWorking) this.recordOpen = false; }

  onMethodChange(line: RecordLine): void {
    line.error = '';
    this.onCashChange();
    if (line.method !== 'ACCOUNT' || line.accounts) return;
    line.accounts = [];
    // The borrower's own active savings or current accounts in the loan's currency.
    this.accountSvc.list(0, 100, line.item.customerId).subscribe({
      next: p => line.accounts = p.content.filter(a => a.customerId === line.item.customerId
        && a.status === 'ACTIVE' && (a.accountType === 'SAVINGS' || a.accountType === 'CHECKING')
        && a.currencyCode === line.item.currencyCode),
    });
  }

  /** Lines that move cash: CASH with something paid. */
  get cashLines(): RecordLine[] {
    return this.lines.filter(l => l.method === 'CASH' && (l.amount ?? 0) > 0);
  }

  /** The currency the till must be in: the cash lines' one currency, or null (none, or more than one). */
  get cashCurrency(): string | null {
    const codes = [...new Set(this.cashLines.map(l => l.item.currencyCode ?? ''))];
    return codes.length === 1 ? codes[0] : null;
  }

  get mixedCashCurrencies(): boolean {
    return new Set(this.cashLines.map(l => l.item.currencyCode ?? '')).size > 1;
  }

  onCashChange(): void {
    if (this.tillSessions.length && this.sessionId
        && !this.tillSessions.some(s => s.id === this.sessionId && s.currencyCode === this.cashCurrency)) {
      this.sessionId = '';
    }
  }

  onTellerChange(): void {
    this.sessionId = '';
    this.tillSessions = [];
    if (!this.tellerId) return;
    this.tellerSvc.getSessions(this.tellerId).subscribe({ next: s => this.tillSessions = s.filter(x => x.status === 'OPEN') });
  }

  /** Open sessions of the chosen desk in the cash lines' currency. */
  get sessionsForCash(): TellerSession[] {
    return this.tillSessions.filter(s => s.currencyCode === this.cashCurrency);
  }

  lineProblem(line: RecordLine): string {
    const a = line.amount;
    if (a === null || a === undefined || Number.isNaN(a)) return 'Enter what was paid (0 when nothing).';
    if (a < 0) return 'The amount can\'t be negative.';
    if (!fitsMinorUnit(a, line.item.currencyCode)) return `More decimal places than ${line.item.currencyCode} has.`;
    return '';
  }

  get canReview(): boolean {
    if (!this.lines.length || this.lines.some(l => this.lineProblem(l))) return false;
    if (this.cashLines.length === 0) return true;
    return !this.mixedCashCurrencies && !!this.sessionId;
  }

  review(): void {
    if (!this.canReview) return;
    this.recordErrors = [];
    this.recordStep = 'review';
  }

  backToEdit(): void { if (!this.recordWorking) this.recordStep = 'edit'; }

  /** What the meeting collected, per currency: cash, from accounts, total. */
  get recordTotals(): CurrencyTotal[] {
    const sums = new Map<string, CurrencyTotal>();
    for (const l of this.lines) {
      const code = l.item.currencyCode ?? '';
      const t = sums.get(code) ?? { currencyCode: code, cash: 0, account: 0, total: 0 };
      const a = l.amount ?? 0;
      if (l.method === 'CASH') t.cash = add(t.cash, a, code); else t.account = add(t.account, a, code);
      t.total = add(t.total, a, code);
      sums.set(code, t);
    }
    return [...sums.values()].sort((x, y) => x.currencyCode.localeCompare(y.currencyCode));
  }

  get paidCount(): number { return this.lines.filter(l => (l.amount ?? 0) > 0).length; }

  get selectedSession(): TellerSession | undefined { return this.tillSessions.find(s => s.id === this.sessionId); }

  saveRecord(): void {
    if (!this.sheet) return;
    const lines = this.lines.map(l => {
      const line: CollectionLine = { loanId: l.item.loanId, amount: l.amount ?? 0 };
      if ((l.amount ?? 0) > 0) {
        line.paymentMethod = l.method;
        if (l.method === 'ACCOUNT' && l.accountId) line.sourceAccountId = l.accountId;
      }
      return line;
    });
    // The till only when cash moves (the backend refuses a cash line without one, and needs none otherwise).
    const body: SaveCollectionSheetRequest = this.cashLines.length ? { tellerSessionId: this.sessionId, lines } : { lines };
    this.recordWorking = true;
    this.recordErrors = [];
    this.lines.forEach(l => l.error = '');
    this.svc.saveCollectionSheet(this.sheet.id, body).subscribe({
      next: saved => { this.sheet = saved; this.recordWorking = false; this.recordOpen = false; },
      error: (e: HttpErrorResponse) => {
        this.recordWorking = false;
        const errors: Array<{ code: string; message: string; field: string | null }> = e?.error?.errors ?? [];
        if (errors[0]?.code === 'SHEET_LINES_INVALID') {
          // Each refusal names its line (lines[i]); the rest (no till, a missing line) are listed above.
          const general: string[] = [];
          for (const err of errors.slice(1)) {
            const m = /^lines\[(\d+)\]$/.exec(err.field ?? '');
            const line = m ? this.lines[Number(m[1])] : undefined;
            if (line) line.error = err.message; else general.push(err.message);
          }
          this.recordErrors = [errors[0].message, ...general];
          this.recordStep = 'edit';
          return;
        }
        this.recordErrors = [message(e, 'Failed to save the collection sheet.')];
      },
    });
  }

  // ── Delete an unsaved sheet ────────────────────────────────────────────────
  openDelete(): void { this.deleteOpen = true; this.deleteWorking = false; this.deleteError = ''; }

  closeDelete(): void { if (!this.deleteWorking) this.deleteOpen = false; }

  confirmDelete(): void {
    if (!this.sheet) return;
    this.deleteWorking = true;
    this.deleteError = '';
    this.svc.deleteCollectionSheet(this.sheet.id).subscribe({
      next: () => { this.sheet = null; this.deleteWorking = false; this.deleteOpen = false; },
      error: (e: HttpErrorResponse) => { this.deleteError = message(e, 'Failed to delete the sheet.'); this.deleteWorking = false; },
    });
  }

  /** How a saved line was paid, in words. */
  paidBy(item: CollectionSheetItem): string {
    return item.paymentMethod === 'CASH' ? 'Cash' : item.paymentMethod === 'ACCOUNT' ? 'Account' : '—';
  }

  activateGroup(): void {
    if (!this.group) return;
    this.actionError = '';
    this.svc.activateGroup(this.group.id).subscribe({
      next: g => { this.group = g; },
      error: (e: HttpErrorResponse) => { this.actionError = message(e, 'Failed to activate the group.'); },
    });
  }

  openAddMember(): void {
    this.addMemberOpen = true; this.newCustomerId = null; this.customerOptions = [];
    this.memberWorking = false; this.memberError = '';
  }

  closeAddMember(): void { if (!this.memberWorking) this.addMemberOpen = false; }

  searchCustomers(text: string): void { this.customerQuery.next(text); }

  submitAddMember(): void {
    if (!this.group || !this.newCustomerId) return;
    const group = this.group;
    this.memberWorking = true;
    this.memberError = '';
    this.svc.addMember(group.id, this.newCustomerId).subscribe({
      next: () => {
        this.loadMembers(group.id);
        this.group = { ...group, memberCount: group.memberCount + 1 };
        this.addMemberOpen = false; this.memberWorking = false;
      },
      error: (e: HttpErrorResponse) => { this.memberError = message(e, 'Failed to add the member.'); this.memberWorking = false; },
    });
  }

  removeMember(member: GroupMember): void {
    if (!this.group) return;
    const group = this.group;
    this.actionError = '';
    this.svc.removeMember(group.id, member.customerId).subscribe({
      next: () => {
        this.members = this.members.filter(m => m.customerId !== member.customerId);
        this.group = { ...group, memberCount: Math.max(0, group.memberCount - 1) };
      },
      error: (e: HttpErrorResponse) => { this.actionError = message(e, `Failed to remove ${member.customerName}.`); },
    });
  }

  // ── Staff assignment ───────────────────────────────────────────────────────
  openStaff(): void {
    if (!this.group) return;
    this.staffOpen = true; this.newStaffId = null;
    this.staffWorking = false; this.staffError = '';
    this.adminSvc.listStaff(this.group.officeId).subscribe({
      next: list => this.staffOptions = list
        .filter(s => s.active)
        .map(s => ({ value: s.id, label: s.displayName })),
      error: () => { this.staffError = 'Failed to load the office\'s staff.'; },
    });
  }

  closeStaff(): void { if (!this.staffWorking) this.staffOpen = false; }

  submitAssignStaff(): void {
    if (!this.group || !this.newStaffId) return;
    this.staffWorking = true;
    this.staffError = '';
    this.svc.assignStaff(this.group.id, this.newStaffId).subscribe({
      next: g => { this.group = g; this.staffOpen = false; this.staffWorking = false; },
      error: (e: HttpErrorResponse) => { this.staffError = message(e, 'Failed to assign the staff member.'); this.staffWorking = false; },
    });
  }

  removeStaff(): void {
    if (!this.group?.staffId) return;
    this.actionError = '';
    this.svc.unassignStaff(this.group.id).subscribe({
      next: g => { this.group = g; },
      error: (e: HttpErrorResponse) => { this.actionError = message(e, 'Failed to remove the loan officer.'); },
    });
  }
}

function message(e: HttpErrorResponse, fallback: string): string {
  return e?.error?.errors?.[0]?.message ?? fallback;
}

/** The currency's minor-unit digits (NGN 2, JPY 0); 2 when unknown. */
function digits(currency: string | null | undefined): number {
  try {
    return new Intl.NumberFormat('en', { style: 'currency', currency: currency ?? '' })
      .resolvedOptions().maximumFractionDigits ?? 2;
  } catch {
    return 2;
  }
}

/** An amount due as a figure the member can pay: rounded up to the currency's minor unit. */
function wholeUnits(amount: number, currency: string | null | undefined): number {
  const f = 10 ** digits(currency);
  return Math.ceil(Math.round(amount * f * 1e4) / 1e4) / f;
}

function fitsMinorUnit(amount: number, currency: string | null | undefined): boolean {
  const f = 10 ** digits(currency);
  return Math.abs(Math.round(amount * f) - amount * f) < 1e-6;
}

/** Adds in minor units, so 0.1 + 0.2 stays 0.3. */
function add(a: number, b: number, currency: string): number {
  const f = 10 ** digits(currency);
  return (Math.round(a * f) + Math.round(b * f)) / f;
}
