import { Component, inject, OnInit, ChangeDetectionStrategy, TemplateRef, ViewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatSelectModule } from '@angular/material/select';
import { StatusBadgeComponent } from '../../shared/components/status-badge/status-badge';
import { CbaColumn, CellContext, col, DataGridComponent, GridPage, PageSource } from '../../shared/ui/data-grid';
import { provideFormFieldDefaults } from '../../shared/ui/form-field';
import {
  OpenBankingService, Consent, ConsentType, ConsentStatus, ConsentFilters,
  consentTypeVariant, consentStatusVariant, consentStatusLabel,
} from './open-banking.service';

/**
 * Open Banking consents (restyle 3a-4b): `app-data-grid` paged on the server
 * (`GET /open-banking/consents`). A filter change hands the grid a new page source, which starts
 * again at page 1. Type filters are `aria-pressed` buttons, the status a Material select; the TPP
 * and customer scopes from the URL show as removable chips.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-open-banking-list',
  standalone: true,
  imports: [CommonModule, FormsModule, MatFormFieldModule, MatSelectModule, StatusBadgeComponent, DataGridComponent],
  providers: [provideFormFieldDefaults()],
  templateUrl: './open-banking-list.html',
  styleUrl: './open-banking-list.scss',
})
export class OpenBankingListComponent implements OnInit {
  private readonly svc    = inject(OpenBankingService);
  private readonly route  = inject(ActivatedRoute);
  private readonly router = inject(Router);

  @ViewChild('customerCell', { static: true }) customerCell!: TemplateRef<CellContext<Consent>>;
  @ViewChild('tppCell', { static: true }) tppCell!: TemplateRef<CellContext<Consent>>;
  @ViewChild('typeCell', { static: true }) typeCell!: TemplateRef<CellContext<Consent>>;
  @ViewChild('statusCell', { static: true }) statusCell!: TemplateRef<CellContext<Consent>>;
  @ViewChild('openCell', { static: true }) openCell!: TemplateRef<CellContext<Consent>>;

  readonly rowId = (c: Consent): string => c.consentId;
  readonly typeVariant = consentTypeVariant;
  readonly statusVariant = consentStatusVariant;
  readonly statusLabel = consentStatusLabel;

  columns: CbaColumn<Consent>[] = [];
  source!: PageSource<Consent>;
  pageInfo: GridPage | null = null;

  typeFilter: ConsentType | ''     = '';
  statusFilter: ConsentStatus | '' = '';
  /** Set from the URL (`?tppClientId=` from the TPP registry, `?customerId=`); shown as a removable chip. */
  tppClientId = '';
  customerId  = '';

  readonly types:    Array<ConsentType | ''>   = ['', 'AISP', 'PISP', 'CBPII'];
  readonly statuses: Array<ConsentStatus | ''> =
    ['', 'AWAITING_AUTHORISATION', 'AUTHORISED', 'CONSUMED', 'REVOKED', 'EXPIRED'];

  ngOnInit(): void {
    // Fits 1440 px with the sidebar open in both looks. No Scopes column: the type says what kind of
    // access it is, and the full scope list is on the consent page (eight columns didn't fit).
    this.columns = [
      col.text<Consent>('consentId', 'Consent ID', { width: 160, cellClass: ['consent-mono', 'consent-secondary'] }),
      col.template<Consent>('customer', 'Customer', this.customerCell, { flex: 1.2, minWidth: 170 }),
      col.template<Consent>('tpp', 'TPP', this.tppCell, { flex: 1.2, minWidth: 170 }),
      col.template<Consent>('consentType', 'Type', this.typeCell, { width: 96 }),
      col.date<Consent>('expiryDate', 'Expires', { width: 130, cellClass: 'consent-secondary' }),
      col.template<Consent>('status', 'Status', this.statusCell, { width: 230 }),
      col.template<Consent>('open', 'Open', this.openCell, { width: 56, hideHeader: true }),
    ];
    const q = this.route.snapshot.queryParamMap;
    this.tppClientId = q.get('tppClientId') ?? '';
    this.customerId  = q.get('customerId') ?? '';
    this.reload();
  }

  setType(t: ConsentType | ''): void { this.typeFilter = t; this.reload(); }
  clearTpp(): void { this.tppClientId = ''; this.reload(); }
  clearCustomer(): void { this.customerId = ''; this.reload(); }

  /** A new function = new filters: the grid asks again from page 1. */
  reload(): void {
    const filters: ConsentFilters = {
      type: this.typeFilter || undefined,
      status: this.statusFilter || undefined,
      tppClientId: this.tppClientId || undefined,
      customerId: this.customerId || undefined,
    };
    this.source = req => this.svc.listConsents(filters, req.page, req.size);
  }

  open(c: Consent): void {
    this.router.navigate([c.consentId], { relativeTo: this.route });
  }
}
