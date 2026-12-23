import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { ApiService } from '../../core/api/api.service';

// ── Shared ─────────────────────────────────────────────────────────────────────
// Restyle 3a-4a: these types are the backend's (`group.dto`). The screens had been written against shapes the
// backend never sent — members had no list endpoint, sheets and GLIM came back as raw entities.

/** Groups and centers share the table's statuses (V7: PENDING, ACTIVE, CLOSED). */
export type GroupStatus = 'PENDING' | 'ACTIVE' | 'CLOSED';

/** "PENDING" → "Pending" (group, center and loan statuses). */
export function statusLabel(status: string | null | undefined): string {
  if (!status) return '—';
  const words = status.toLowerCase().split('_').join(' ');
  return words.charAt(0).toUpperCase() + words.slice(1);
}

/** Badge colour: active is good, pending needs action, anything else (closed, matured) is neutral. */
export function statusVariant(status: string | null | undefined): 'success' | 'warning' | 'neutral' {
  if (status === 'ACTIVE') return 'success';
  if (status === 'PENDING') return 'warning';
  return 'neutral';
}

export interface GroupMember {
  customerId: string;
  customerNumber: string | null;
  customerName: string | null;
  groupId: string;
  groupName: string;
  joinedDate: string;
}

export interface CollectionSheetItem {
  customerId: string;
  customerName: string | null;
  loanId: string;
  loanAccountNumber: string | null;
  currencyCode: string | null;
  /** Unpaid on instalments due on or before the meeting date. */
  dueAmount: number;
  collectedAmount: number;
  collected: boolean;
  /** Once the sheet is saved (G1b): CASH or ACCOUNT; null for a line saved with 0. */
  paymentMethod?: 'CASH' | 'ACCOUNT' | null;
  sourceAccountId?: string | null;
  journalTransactionId?: string | null;
}

/** One line per currency — never added across currencies. */
export interface CollectionSheetTotal {
  currencyCode: string | null;
  due: number;
  collected: number;
}

export interface CollectionSheet {
  id: string;
  groupId: string;
  meetingDate: string;
  status: 'PENDING' | 'PROCESSED';
  items: CollectionSheetItem[];
  totals: CollectionSheetTotal[];
  /** Set once saved (G1b): when, by whom, and the till its cash went into. */
  processedAt?: string | null;
  processedBy?: string | null;
  tellerSessionId?: string | null;
}

/** One line of a sheet being saved (G1b): what the member paid at the meeting — 0 when nothing — and how. */
export interface CollectionLine {
  loanId: string;
  amount: number;
  paymentMethod?: 'CASH' | 'ACCOUNT';
  sourceAccountId?: string;
}

/** `tellerSessionId` only when a line is CASH: the caller's own open till, in the loans' currency. */
export interface SaveCollectionSheetRequest {
  tellerSessionId?: string;
  lines: CollectionLine[];
}

/** A loan a member took through the group (GLIM, G.1): each member borrows in their own name. `id` is the loan's. */
export interface GlimShare {
  id: string;
  loanId: string;
  loanAccountNumber: string | null;
  loanStatus: string;
  customerId: string;
  customerName: string | null;
  individualAmount: number;
  currencyCode: string | null;
}

// ── Groups ────────────────────────────────────────────────────────────────────
export interface Group {
  id: string;
  name: string;
  externalId: string | null;
  centerId: string | null;
  centerName: string | null;
  officeId: string;
  officeName: string;
  staffId: string | null;
  staffName: string | null;
  status: GroupStatus;
  activationDate: string | null;
  memberCount: number;
}

export interface CreateGroupRequest {
  name: string;
  externalId?: string;
  centerId?: string;
  officeId: string;
  staffId?: string;
  activationDate?: string;
}

// ── Centers ───────────────────────────────────────────────────────────────────
export interface Center {
  id: string;
  name: string;
  externalId: string | null;
  officeId: string;
  officeName: string;
  staffId: string | null;
  staffName: string | null;
  status: GroupStatus;
  activationDate: string | null;
  meetingDayOfWeek: string | null;
  groupCount: number;
}

export interface CreateCenterRequest {
  name: string;
  externalId?: string;
  officeId: string;
  staffId?: string;
  activationDate?: string;
}

@Injectable({ providedIn: 'root' })
export class GroupsService {
  private readonly api = inject(ApiService);

  // ── Groups ─────────────────────────────────────────────────────────────────
  /**
   * Every group (the list filters by status in the browser), or the groups a customer is an active member of
   * (G.1 — New Loan's group picker).
   */
  listGroups(customerId?: string): Observable<Group[]> {
    return customerId ? this.api.get<Group[]>('/groups', { customerId }) : this.api.get<Group[]>('/groups');
  }

  getGroup(id: string): Observable<Group> {
    return this.api.get<Group>(`/groups/${id}`);
  }

  createGroup(req: CreateGroupRequest): Observable<Group> {
    return this.api.post<Group>('/groups', req);
  }

  updateGroup(id: string, req: CreateGroupRequest): Observable<Group> {
    return this.api.put<Group>(`/groups/${id}`, req);
  }

  /** POST /groups/{id}/activate — it sent ?command=activate to a path that doesn't exist (restyle 3a-4a). */
  activateGroup(id: string): Observable<Group> {
    return this.api.post<Group>(`/groups/${id}/activate`, {});
  }

  getGroupMembers(id: string): Observable<GroupMember[]> {
    return this.api.get<GroupMember[]>(`/groups/${id}/members`);
  }

  addMember(groupId: string, customerId: string): Observable<void> {
    return this.api.post<void>(`/groups/${groupId}/members/${customerId}`, {});
  }

  removeMember(groupId: string, customerId: string): Observable<void> {
    return this.api.delete<void>(`/groups/${groupId}/members/${customerId}`);
  }

  generateCollectionSheet(groupId: string, meetingDate: string): Observable<CollectionSheet> {
    return this.api.post<CollectionSheet>('/collectionsheets', { groupId, meetingDate });
  }

  listCollectionSheets(groupId: string): Observable<CollectionSheet[]> {
    return this.api.get<CollectionSheet[]>(`/groups/${groupId}/collectionsheets`);
  }

  /** Saves a sheet (G1b): each line a repayment on the meeting date, all lines or none. */
  saveCollectionSheet(sheetId: string, body: SaveCollectionSheetRequest): Observable<CollectionSheet> {
    return this.api.post<CollectionSheet>(`/collectionsheets/${sheetId}/save`, body);
  }

  /** Deletes a sheet that hasn't been saved, so it can be generated again. */
  deleteCollectionSheet(sheetId: string): Observable<void> {
    return this.api.delete<void>(`/collectionsheets/${sheetId}`);
  }

  getGlimShares(groupId: string): Observable<GlimShare[]> {
    return this.api.get<GlimShare[]>(`/groups/${groupId}/glimaccounts`);
  }

  assignStaff(groupId: string, staffId: string): Observable<Group> {
    return this.api.post<Group>(`/groups/${groupId}/assignstaff?staffId=${staffId}`, {});
  }

  unassignStaff(groupId: string): Observable<Group> {
    return this.api.delete<Group>(`/groups/${groupId}/assignstaff`);
  }

  // ── Centers ────────────────────────────────────────────────────────────────
  listCenters(): Observable<Center[]> {
    return this.api.get<Center[]>('/centers');
  }

  getCenter(id: string): Observable<Center> {
    return this.api.get<Center>(`/centers/${id}`);
  }

  createCenter(req: CreateCenterRequest): Observable<Center> {
    return this.api.post<Center>('/centers', req);
  }

  updateCenter(id: string, req: CreateCenterRequest): Observable<Center> {
    return this.api.put<Center>(`/centers/${id}`, req);
  }

  activateCenter(id: string): Observable<Center> {
    return this.api.command<Center>(`/centers/${id}`, 'activate');
  }

  getCenterGroups(centerId: string): Observable<Group[]> {
    return this.api.get<Group[]>(`/centers/${centerId}/groups`);
  }

  getCenterMembers(centerId: string): Observable<GroupMember[]> {
    return this.api.get<GroupMember[]>(`/centers/${centerId}/members`);
  }
}
