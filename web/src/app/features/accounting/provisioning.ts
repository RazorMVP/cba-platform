import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { StatusBadgeComponent } from '../../shared/components/status-badge/status-badge';
import { provideFormFieldDefaults } from '../../shared/ui/form-field';
import { DialogComponent } from '../../shared/ui/overlay';
import {
  AccountingService,
  ProvisioningCriteria,
  ProvisioningCriteriaRequest,
  ProvisioningDefinition,
  GlAccount,
  EclPdRate,
} from './accounting.service';

/** The API's own error text (envelope errors[0].message), or the fallback. */
function apiMessage(err: unknown, fallback: string): string {
  const e = err as { error?: { errors?: { message?: string }[] } };
  return e?.error?.errors?.[0]?.message ?? fallback;
}

/** The open-ended band's upper bound (the seed's and the defaults' "no limit"). */
const NO_LIMIT = 99999;

/**
 * CBN Prudential Guidelines bands by days past due: a general provision on performing
 * loans, then sub-standard, doubtful and lost. The impairment job also provides 100% of
 * principal more than 90 days overdue on non-performing loans.
 */
const DEFAULT_DEFINITIONS: ProvisioningDefinition[] = [
  {
    categoryName: 'PERFORMING',
    minAge: 0,
    maxAge: 90,
    provisionPercentage: 2,
    liabilityAccountId: '',
    expenseAccountId: '',
  },
  {
    categoryName: 'SUB_STANDARD',
    minAge: 91,
    maxAge: 180,
    provisionPercentage: 10,
    liabilityAccountId: '',
    expenseAccountId: '',
  },
  {
    categoryName: 'DOUBTFUL',
    minAge: 181,
    maxAge: 360,
    provisionPercentage: 50,
    liabilityAccountId: '',
    expenseAccountId: '',
  },
  {
    categoryName: 'LOST',
    minAge: 361,
    maxAge: NO_LIMIT,
    provisionPercentage: 100,
    liabilityAccountId: '',
    expenseAccountId: '',
  },
];

const CATEGORY: Record<string, { label: string; variant: 'success' | 'warning' | 'error' }> = {
  PERFORMING: { label: 'Performing', variant: 'success' },
  SUB_STANDARD: { label: 'Sub-standard', variant: 'warning' },
  DOUBTFUL: { label: 'Doubtful', variant: 'error' },
  LOST: { label: 'Lost', variant: 'error' },
};

type ModalType = 'create' | 'edit' | 'delete' | 'activate' | null;

/**
 * Provisioning criteria and the IFRS 9 PD table (restyle 3c-1b). Exactly one criteria is in force — the nightly
 * impairment run measures each loan's CBN prudential provision with it, and fails every loan with none or two
 * (3c-1a) — so the one in force is marked, can't be deleted, and another is put in force with its own action (the
 * backend switches the old one off in the same transaction). Saving a criteria never switches it on or off.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-provisioning',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
    StatusBadgeComponent,
    DialogComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './provisioning.html',
  styleUrl: './provisioning.scss',
})
export class ProvisioningComponent implements OnInit {
  private readonly svc = inject(AccountingService);

  criteria: ProvisioningCriteria[] = [];
  loading = true;
  error = '';

  readonly noLimit = NO_LIMIT;

  // GL accounts for dropdowns
  glAccounts: GlAccount[] = [];
  get liabilityAccounts(): GlAccount[] {
    return this.glAccounts.filter(
      (a) => a.accountType === 'LIABILITY' && !a.disabled && a.usage === 'DETAIL',
    );
  }
  get expenseAccounts(): GlAccount[] {
    return this.glAccounts.filter(
      (a) => a.accountType === 'EXPENSE' && !a.disabled && a.usage === 'DETAIL',
    );
  }

  /** A band's GL account left out is null when loaded and '' when new: both mean "none", and neither is rewritten. */
  readonly sameAccount = (a: string | null, b: string | null): boolean => (a ?? '') === (b ?? '');

  // ── Dialogs ────────────────────────────────────────────────────────────────
  activeModal: ModalType = null;
  target: ProvisioningCriteria | null = null;
  modalWorking = false;
  modalError = '';

  formName = '';
  formDefinitions: ProvisioningDefinition[] = [];

  get editingId(): string {
    return this.target?.id ?? '';
  }
  get deletingName(): string {
    return this.target?.criteriaName ?? '';
  }
  get inForce(): ProvisioningCriteria | undefined {
    return this.criteria.find((c) => c.active);
  }

  // ── ECL probability-of-default table ───────────────────────────────────────
  pdRates: EclPdRate[] = [];
  pdForm: EclPdRate[] = [];
  pdEditing = false;
  pdSaving = false;
  pdError = '';

  ngOnInit(): void {
    this.loadCriteria();
    this.loadPdRates();
    this.svc.listGlAccounts().subscribe({
      next: (list) => {
        this.glAccounts = list;
      },
    });
  }

  loadCriteria(): void {
    this.loading = true;
    this.error = '';
    this.svc.listProvisioningCriteria().subscribe({
      next: (list) => {
        this.criteria = list;
        this.loading = false;
      },
      error: () => {
        this.error = 'Failed to load provisioning criteria.';
        this.loading = false;
      },
    });
  }

  loadPdRates(): void {
    this.svc.listPdRates().subscribe({
      next: (rates) => {
        this.pdRates = rates;
      },
      error: () => {
        this.pdError = 'Failed to load the PD table.';
      },
    });
  }

  editPdRates(): void {
    this.pdForm = this.pdRates.map((r) => ({ ...r }));
    this.pdEditing = true;
    this.pdError = '';
  }

  cancelPdRates(): void {
    this.pdEditing = false;
    this.pdError = '';
  }

  addPdBand(): void {
    this.pdForm = [...this.pdForm, { stage: 1, minDpd: 0, maxDpd: 0, pdPercentage: 0 }];
  }

  removePdBand(i: number): void {
    this.pdForm = this.pdForm.filter((_, idx) => idx !== i);
  }

  savePdRates(): void {
    this.pdSaving = true;
    this.pdError = '';
    const rates = this.pdForm.map((r) => ({ ...r, stage: Number(r.stage) as EclPdRate['stage'] }));
    this.svc.updatePdRates(rates).subscribe({
      next: (saved) => {
        this.pdRates = saved;
        this.pdEditing = false;
        this.pdSaving = false;
      },
      error: (err) => {
        this.pdError = apiMessage(err, 'Failed to save the PD table.');
        this.pdSaving = false;
      },
    });
  }

  // ── Open dialogs ───────────────────────────────────────────────────────────

  openCreateModal(): void {
    this.activeModal = 'create';
    this.target = null;
    this.formName = '';
    this.formDefinitions = DEFAULT_DEFINITIONS.map((d) => ({ ...d }));
    this.modalWorking = false;
    this.modalError = '';
  }

  openEditModal(c: ProvisioningCriteria): void {
    this.activeModal = 'edit';
    this.target = c;
    this.formName = c.criteriaName;
    this.formDefinitions = c.definitions.map((d) => ({ ...d }));
    this.modalWorking = false;
    this.modalError = '';
  }

  openDeleteModal(c: ProvisioningCriteria): void {
    this.activeModal = 'delete';
    this.target = c;
    this.modalWorking = false;
    this.modalError = '';
  }

  openActivateModal(c: ProvisioningCriteria): void {
    this.activeModal = 'activate';
    this.target = c;
    this.modalWorking = false;
    this.modalError = '';
  }

  // ── Submit actions ─────────────────────────────────────────────────────────

  addDefinition(): void {
    this.formDefinitions = [
      ...this.formDefinitions,
      {
        categoryName: '',
        minAge: 0,
        maxAge: 0,
        provisionPercentage: 0,
        liabilityAccountId: '',
        expenseAccountId: '',
      },
    ];
  }

  removeDefinition(i: number): void {
    this.formDefinitions = this.formDefinitions.filter((_, idx) => idx !== i);
  }

  submitModal(): void {
    if (!this.formName || this.formDefinitions.length === 0) return;
    this.modalWorking = true;
    this.modalError = '';
    const req: ProvisioningCriteriaRequest = {
      criteriaName: this.formName,
      definitions: this.formDefinitions,
    };
    const creating = this.activeModal === 'create';
    const call = creating
      ? this.svc.createProvisioningCriteria(req)
      : this.svc.updateProvisioningCriteria(this.editingId, req);

    call.subscribe({
      next: (c) => {
        this.criteria = creating
          ? [...this.criteria, c]
          : this.criteria.map((x) => (x.id === c.id ? c : x));
        this.modalWorking = false;
        this.activeModal = null;
      },
      error: (err) => {
        this.modalError = apiMessage(err, 'Failed to save criteria.');
        this.modalWorking = false;
      },
    });
  }

  /** Puts the target in force as it stands; the backend switches the one in force off in the same transaction. */
  submitActivate(): void {
    const c = this.target;
    if (!c) return;
    this.modalWorking = true;
    this.modalError = '';
    this.svc
      .updateProvisioningCriteria(c.id, {
        criteriaName: c.criteriaName,
        active: true,
        definitions: c.definitions,
      })
      .subscribe({
        next: () => {
          this.modalWorking = false;
          this.activeModal = null;
          this.loadCriteria();
        },
        error: (err) => {
          this.modalError = apiMessage(err, 'Failed to put the criteria in force.');
          this.modalWorking = false;
        },
      });
  }

  submitDelete(): void {
    this.modalWorking = true;
    this.modalError = '';
    this.svc.deleteProvisioningCriteria(this.editingId).subscribe({
      next: () => {
        this.criteria = this.criteria.filter((c) => c.id !== this.editingId);
        this.modalWorking = false;
        this.activeModal = null;
      },
      error: (err) => {
        this.modalError = apiMessage(err, 'Failed to delete the criteria.');
        this.modalWorking = false;
      },
    });
  }

  closeModal(): void {
    if (!this.modalWorking) this.activeModal = null;
  }

  // ── Helpers ────────────────────────────────────────────────────────────────

  definitionCount(c: ProvisioningCriteria): number {
    return c.definitions?.length ?? 0;
  }

  categoryLabel(name: string): string {
    return CATEGORY[name]?.label ?? name;
  }
  categoryVariant(name: string): 'success' | 'warning' | 'error' | 'neutral' {
    return CATEGORY[name]?.variant ?? 'neutral';
  }

  /** "0 – 90", or "361 or more" for the open-ended band. */
  ageRange(min: number, max: number): string {
    return max >= NO_LIMIT ? `${min} or more` : `${min} – ${max}`;
  }

  glAccountLabel(id: string | null | undefined): string {
    if (!id) return '—';
    const a = this.glAccounts.find((x) => x.id === id);
    return a ? `${a.glCode} ${a.name}` : id;
  }
}
