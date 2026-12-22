import { Component, DestroyRef, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Subject, debounceTime, distinctUntilChanged, map, of, switchMap, catchError } from 'rxjs';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { ComboboxComponent, ComboOption } from '../../../shared/ui/combobox';
import { DateInputComponent, provideFormFieldDefaults } from '../../../shared/ui/form-field';
import { DialogComponent } from '../../../shared/ui/overlay';
import { MoneyPipe } from '../../../shared/ui/money';
import {
  GroupsService, Group, GroupMember, CollectionSheet, GlimShare, statusLabel, statusVariant,
} from '../groups.service';
import { AdminService } from '../../admin/admin.service';
import { CustomerService } from '../../operations/customers/customer.service';

/** A group loan with its members' shares (GLIM), built from the backend's one-row-per-share list. */
export interface GlimLoan {
  loanId: string;
  loanAccountNumber: string | null;
  loanStatus: string;
  currencyCode: string | null;
  total: number;
  shares: GlimShare[];
}

type Tab = 'members' | 'collection-sheet' | 'glim' | 'staff';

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
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './group-detail.html',
  styleUrl: './group-detail.scss',
})
export class GroupDetailComponent implements OnInit {
  private readonly svc         = inject(GroupsService);
  private readonly adminSvc    = inject(AdminService);
  private readonly customerSvc = inject(CustomerService);
  private readonly route       = inject(ActivatedRoute);
  private readonly destroyRef  = inject(DestroyRef);

  readonly statusLabel = statusLabel;
  readonly statusVariant = statusVariant;
  readonly tabs: Array<{ id: Tab; label: string }> = [
    { id: 'members', label: 'Members' },
    { id: 'collection-sheet', label: 'Collection Sheet' },
    { id: 'glim', label: 'GLIM Accounts' },
    { id: 'staff', label: 'Staff' },
  ];

  group:   Group | null           = null;
  members: GroupMember[]          = [];
  sheet:   CollectionSheet | null = null;
  glim:    GlimLoan[]             = [];
  glimLoaded = false;

  loading      = true;
  error        = '';
  actionError  = '';
  activeTab:   Tab = 'members';
  sheetDate: string | null = null;
  sheetLoading = false;
  sheetError   = '';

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
    if (tab === 'glim' && !this.glimLoaded) {
      this.svc.getGlimShares(this.group.id).subscribe({
        next: rows => { this.glim = groupByLoan(rows); this.glimLoaded = true; },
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

/** One card per group loan, its shares by member name; totals in the loan's own currency. */
export function groupByLoan(rows: GlimShare[]): GlimLoan[] {
  const loans = new Map<string, GlimLoan>();
  for (const r of rows) {
    let loan = loans.get(r.loanId);
    if (!loan) {
      loan = { loanId: r.loanId, loanAccountNumber: r.loanAccountNumber, loanStatus: r.loanStatus,
               currencyCode: r.currencyCode, total: 0, shares: [] };
      loans.set(r.loanId, loan);
    }
    loan.shares.push(r);
    loan.total += Number(r.individualAmount);
  }
  return [...loans.values()];
}
