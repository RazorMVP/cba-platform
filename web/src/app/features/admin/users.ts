import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { StatusBadgeComponent } from '../../shared/components/status-badge/status-badge';
import { DialogComponent } from '../../shared/ui/overlay';
import {
  AdminService, PlatformUser, CreateUserRequest, Role, Office, Staff,
} from './admin.service';

type ModalType = 'create' | 'delete' | 'staff' | null;

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-users',
  standalone: true,
  imports: [CommonModule, FormsModule, StatusBadgeComponent, DialogComponent],
  templateUrl: './users.html',
  styleUrl: './users.scss',
})
export class UsersComponent implements OnInit {
  private readonly svc = inject(AdminService);

  users:   PlatformUser[] = [];
  roles:   Role[]         = [];
  offices: Office[]       = [];
  staff:   Staff[]        = [];
  loading = true;
  error   = '';

  searchQuery = '';
  get filtered(): PlatformUser[] {
    const q = this.searchQuery.toLowerCase();
    return q
      ? this.users.filter(u =>
          u.username.toLowerCase().includes(q) ||
          u.email.toLowerCase().includes(q) ||
          `${u.firstName} ${u.lastName}`.toLowerCase().includes(q) ||
          (u.staffName ?? '').toLowerCase().includes(q))
      : this.users;
  }

  // ── Modal ──────────────────────────────────────────────────────────────────
  activeModal:  ModalType = null;
  deletingId    = '';
  deletingName  = '';
  modalWorking  = false;
  modalError    = '';

  form: CreateUserRequest = this.blankForm();
  selectedRoles: string[] = [];

  /** "Link staff" dialog (T.2): the user being linked and the staff record picked ('' = none). */
  linkingUser: PlatformUser | null = null;
  linkStaffId = '';

  ngOnInit(): void {
    this.loadAll();
  }

  loadAll(): void {
    this.svc.listUsers().subscribe({
      next: list => { this.users = list; this.loading = false; },
      error: () => { this.error = 'Failed to load users.'; this.loading = false; },
    });
    this.svc.listRoles().subscribe({ next: r => this.roles = r });
    this.svc.listOffices().subscribe({ next: o => this.offices = o });
    this.svc.listStaff().subscribe({ next: s => this.staff = s });
  }

  /** Active staff not linked to another user — a staff record has one user (T.2). */
  staffChoices(forUser: PlatformUser | null): Staff[] {
    const taken = new Set(this.users.filter(u => u.id !== forUser?.id && u.staffId).map(u => u.staffId));
    return this.staff.filter(s => s.active && !taken.has(s.id));
  }

  openStaffModal(u: PlatformUser): void {
    this.activeModal  = 'staff';
    this.linkingUser  = u;
    this.linkStaffId  = u.staffId ?? '';
    this.modalWorking = false;
    this.modalError   = '';
  }

  submitStaffLink(): void {
    const user = this.linkingUser;
    if (!user) return;
    this.modalWorking = true;
    this.svc.linkUserStaff(user.id, this.linkStaffId || null).subscribe({
      next: updated => {
        this.users = this.users.map(x => x.id === updated.id ? updated : x);
        this.modalWorking = false;
        this.activeModal  = null;
      },
      error: err => {
        const code = err?.error?.errors?.[0]?.code;
        this.modalError = code === 'STAFF_ALREADY_LINKED'
          ? 'That staff member is already linked to another user. Unlink them there first.'
          : (err?.error?.errors?.[0]?.message ?? 'Could not link the staff record.');
        this.modalWorking = false;
      },
    });
  }

  openCreateModal(): void {
    this.activeModal     = 'create';
    this.form            = this.blankForm();
    this.selectedRoles   = [];
    this.modalWorking    = false;
    this.modalError      = '';
  }

  openDeleteModal(u: PlatformUser): void {
    this.activeModal  = 'delete';
    this.deletingId   = u.id;
    this.deletingName = u.username;
    this.modalWorking = false;
    this.modalError   = '';
  }

  /** Roles are sent by name: the backend assigns Keycloak realm roles. */
  toggleRole(name: string): void {
    this.selectedRoles = this.selectedRoles.includes(name)
      ? this.selectedRoles.filter(r => r !== name)
      : [...this.selectedRoles, name];
  }

  submitCreate(): void {
    if (!this.form.username || !this.form.email || !this.form.password || !this.form.firstName
        || !this.form.lastName || this.selectedRoles.length === 0) {
      this.modalError = 'Fill in the name, username, email, password and at least one role.';
      return;
    }
    this.modalWorking = true;
    const req: CreateUserRequest = {
      ...this.form,
      roles: this.selectedRoles,
      officeId: this.form.officeId || null,
      staffId: this.form.staffId || null,
    };
    this.svc.createUser(req).subscribe({
      next: u => {
        this.users = [...this.users, u];
        this.modalWorking = false;
        this.activeModal  = null;
      },
      error: err => {
        const code = err?.error?.errors?.[0]?.code;
        this.modalError = code === 'STAFF_ALREADY_LINKED'
          ? 'That staff member is already linked to another user.'
          : (err?.error?.errors?.[0]?.message ?? 'Failed to create user.');
        this.modalWorking = false;
      },
    });
  }

  submitDelete(): void {
    this.modalWorking = true;
    this.svc.deleteUser(this.deletingId).subscribe({
      next: () => {
        this.users = this.users.filter(u => u.id !== this.deletingId);
        this.modalWorking = false;
        this.activeModal  = null;
      },
      error: () => { this.modalError = 'Cannot delete user.'; this.modalWorking = false; },
    });
  }

  toggleEnabled(u: PlatformUser): void {
    const enabled = !u.enabled;
    const call = u.enabled ? this.svc.disableUser(u.id) : this.svc.enableUser(u.id);
    call.subscribe({
      next: () => {
        this.users = this.users.map(x => x.id === u.id ? { ...x, enabled } : x);
      },
    });
  }

  closeModal(): void { if (!this.modalWorking) this.activeModal = null; }

  roleNames(u: PlatformUser): string {
    return (u.roles ?? []).join(', ') || '—';
  }

  private blankForm(): CreateUserRequest {
    return { username: '', firstName: '', lastName: '', email: '', password: '', roles: [], officeId: '', staffId: '' };
  }
}
