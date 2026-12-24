import { Component, inject, OnInit, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule, DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { AccountingService, GlClosure } from './accounting.service';
import { AdminService } from '../admin/admin.service';
import { toIsoDate } from '../../shared/ui/form-field/dmy-date';
import { DateInputComponent, provideFormFieldDefaults } from '../../shared/ui/form-field';
import { DialogComponent } from '../../shared/ui/overlay';
import { ComboboxComponent, ComboOption } from '../../shared/ui/combobox';

/**
 * GL closures (restyle 3c-1b). A closure locks **the whole ledger** on and before its date — every posting, manual or
 * automatic, of every office (`GlAccountingService.write` refuses `GL_PERIOD_CLOSED`; journals carry no office) — and
 * nothing reopens it. So the date starts empty (it was today, which would have stopped tonight's close of business
 * from posting) and a date of today or later is called out before it is sent.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-gl-closures',
  standalone: true,
  imports: [
    CommonModule, FormsModule, DatePipe, MatFormFieldModule, MatInputModule,
    DateInputComponent, DialogComponent, ComboboxComponent,
  ],
  providers: [provideFormFieldDefaults()],
  templateUrl: './gl-closures.html',
  styleUrl: './gl-closures.scss',
})
export class GlClosuresComponent implements OnInit {
  private readonly svc      = inject(AccountingService);
  private readonly adminSvc = inject(AdminService);

  offices: ComboOption[] = [];
  selectedOfficeId: string | null = null;

  closures: GlClosure[] = [];
  loading = false;
  error = '';

  showCreateModal = false;
  form: { officeId: string | null; closingDate: string | null; comments: string } =
    { officeId: null, closingDate: null, comments: '' };
  saving = false;
  saveError = '';

  readonly today = toIsoDate(new Date());

  ngOnInit(): void {
    this.adminSvc.listOffices().subscribe({
      next: offices => {
        this.offices = offices.map(o => ({ value: o.id, label: o.name, code: o.externalId }));
        if (offices.length) {
          this.selectedOfficeId = offices[0].id;
          this.load();
        }
      },
    });
  }

  load(): void {
    if (!this.selectedOfficeId) return;
    this.loading = true;
    this.error = '';
    this.svc.listClosures(this.selectedOfficeId).subscribe({
      next:  c  => { this.closures = c; this.loading = false; },
      error: () => { this.error = 'Failed to load GL closures.'; this.loading = false; },
    });
  }

  onOfficeChange(): void {
    this.closures = [];
    this.load();
  }

  /** A date of today or later locks today's postings too, the nightly close of business included. */
  get closesToday(): boolean {
    return !!this.form.closingDate && this.form.closingDate >= this.today;
  }

  openCreate(): void {
    this.form = { officeId: this.selectedOfficeId, closingDate: null, comments: '' };
    this.saveError = '';
    this.showCreateModal = true;
  }

  closeCreate(): void { if (!this.saving) this.showCreateModal = false; }

  submitCreate(): void {
    if (!this.form.officeId || !this.form.closingDate) {
      this.saveError = 'Office and closing date are required.';
      return;
    }
    this.saving = true;
    this.saveError = '';
    this.svc.createClosure({ officeId: this.form.officeId, closingDate: this.form.closingDate, comments: this.form.comments })
      .subscribe({
        next: closure => {
          if (closure.officeId === this.selectedOfficeId) this.closures = [closure, ...this.closures];
          this.showCreateModal = false;
          this.saving = false;
        },
        error: (e: HttpErrorResponse) => {
          this.saveError = e.error?.errors?.[0]?.message
            ?? 'Failed to create closure. The date may already be closed for this office.';
          this.saving = false;
        },
      });
  }

  selectedOfficeName(): string {
    return this.offices.find(o => o.value === this.selectedOfficeId)?.label ?? '';
  }
}
