import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import {
  GroupsService, Group, GroupMember, CollectionSheet, GlimShare,
} from '../groups.service';
import { MoneyPipe } from '../../../shared/ui/money';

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

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-group-detail',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink, StatusBadgeComponent, MoneyPipe],
  templateUrl: './group-detail.html',
  styleUrl: './group-detail.scss',
})
export class GroupDetailComponent implements OnInit {
  private readonly svc   = inject(GroupsService);
  private readonly route = inject(ActivatedRoute);

  group:   Group | null           = null;
  members: GroupMember[]          = [];
  sheet:   CollectionSheet | null = null;
  glim:    GlimLoan[]             = [];
  glimLoaded = false;

  loading      = true;
  error        = '';
  activeTab:   Tab = 'members';
  sheetDate    = '';
  sheetLoading = false;
  sheetError   = '';

  // ── Add member modal ───────────────────────────────────────────────────────
  addMemberModal = false;
  newCustomerId  = '';
  memberWorking  = false;
  memberError    = '';

  // ── Staff assignment modal ─────────────────────────────────────────────────
  staffModal     = false;
  newStaffId     = '';
  staffWorking   = false;
  staffError     = '';

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id')!;
    this.svc.getGroup(id).subscribe({
      next: g => { this.group = g; this.loading = false; this.loadMembers(id); },
      error: () => { this.error = 'Failed to load group.'; this.loading = false; },
    });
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
        // A sheet already exists for that meeting: show it rather than nothing (it failed silently before).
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
    this.svc.activateGroup(this.group.id).subscribe({
      next: g => { this.group = g; },
    });
  }

  openAddMember(): void {
    this.addMemberModal = true; this.newCustomerId = '';
    this.memberWorking = false; this.memberError = '';
  }

  submitAddMember(): void {
    if (!this.group || !this.newCustomerId) return;
    this.memberWorking = true;
    this.svc.addMember(this.group.id, this.newCustomerId).subscribe({
      next: () => {
        this.loadMembers(this.group!.id);
        this.addMemberModal = false; this.memberWorking = false;
      },
      error: () => { this.memberError = 'Failed to add member.'; this.memberWorking = false; },
    });
  }

  removeMember(customerId: string): void {
    if (!this.group) return;
    this.svc.removeMember(this.group.id, customerId).subscribe({
      next: () => { this.members = this.members.filter(m => m.customerId !== customerId); },
    });
  }

  // ── Staff assignment ───────────────────────────────────────────────────────
  openStaffModal(): void {
    this.staffModal   = true;
    this.newStaffId   = '';
    this.staffWorking = false;
    this.staffError   = '';
  }

  closeStaffModal(): void { if (!this.staffWorking) this.staffModal = false; }

  submitAssignStaff(): void {
    if (!this.group || !this.newStaffId) return;
    this.staffWorking = true;
    this.svc.assignStaff(this.group.id, this.newStaffId).subscribe({
      next: g => { this.group = g; this.staffModal = false; this.staffWorking = false; },
      error: () => { this.staffError = 'Failed to assign staff.'; this.staffWorking = false; },
    });
  }

  removeStaff(): void {
    if (!this.group?.staffId) return;
    this.svc.unassignStaff(this.group.id).subscribe({
      next: g => { this.group = g; },
    });
  }


  statusVariant(s: string): 'success' | 'warning' | 'neutral' {
    if (s === 'ACTIVE') return 'success';
    if (s === 'PENDING') return 'warning';
    return 'neutral';
  }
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
