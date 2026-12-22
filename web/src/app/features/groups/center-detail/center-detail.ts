import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { StatusBadgeComponent } from '../../../shared/components/status-badge/status-badge';
import { GroupsService, Center, Group, GroupMember, statusLabel, statusVariant } from '../groups.service';

type Tab = 'groups' | 'members';

/**
 * One center (restyle 3a-4b): the group detail's layout and stylesheet. Tabs are `aria-pressed`
 * buttons; a group opens from a link in its row (the clickable row had no keyboard access).
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-center-detail',
  standalone: true,
  imports: [CommonModule, RouterLink, StatusBadgeComponent],
  templateUrl: './center-detail.html',
  styleUrl: '../group-detail/group-detail.scss',
})
export class CenterDetailComponent implements OnInit {
  private readonly svc   = inject(GroupsService);
  private readonly route = inject(ActivatedRoute);

  readonly statusLabel = statusLabel;
  readonly statusVariant = statusVariant;
  readonly tabs: Array<{ id: Tab; label: string }> = [
    { id: 'groups', label: 'Groups' },
    { id: 'members', label: 'All Members' },
  ];

  center:  Center | null = null;
  groups:  Group[]       = [];
  members: GroupMember[] = [];
  membersLoaded = false;

  loading     = true;
  error       = '';
  actionError = '';
  activeTab: Tab = 'groups';

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id')!;
    this.svc.getCenter(id).subscribe({
      next: c => {
        this.center = c; this.loading = false;
        this.svc.getCenterGroups(id).subscribe({ next: g => this.groups = g });
      },
      error: () => { this.error = 'Failed to load center.'; this.loading = false; },
    });
  }

  switchTab(tab: Tab): void {
    this.activeTab = tab;
    if (!this.center) return;
    if (tab === 'members' && !this.membersLoaded) {
      this.svc.getCenterMembers(this.center.id).subscribe({
        next: m => { this.members = m; this.membersLoaded = true; },
      });
    }
  }

  activateCenter(): void {
    if (!this.center) return;
    this.actionError = '';
    this.svc.activateCenter(this.center.id).subscribe({
      next: c => this.center = c,
      error: (e: HttpErrorResponse) => {
        this.actionError = e?.error?.errors?.[0]?.message ?? 'Failed to activate the center.';
      },
    });
  }
}
