import { Injectable } from '@angular/core';
import { MatDateFormats, NativeDateAdapter } from '@angular/material/core';
import { formatDmy, parseDmy } from './dmy-date';

/** Material's native adapter, but typed dates are strict DD/MM/YYYY and weeks start on Monday. */
@Injectable()
export class DmyDateAdapter extends NativeDateAdapter {
  override parse(value: unknown): Date | null {
    if (value == null || value === '') return null;
    if (typeof value !== 'string') return super.parse(value);
    // Not null for unreadable text: the datepicker treats null as "empty" and would accept the
    // field. An invalid date makes it report a parse error ("Use DD/MM/YYYY").
    return parseDmy(value) ?? this.invalid();
  }

  override format(date: Date, displayFormat: object): string {
    return displayFormat === DMY_DATE_FORMATS.display.dateInput ? formatDmy(date) : super.format(date, displayFormat);
  }

  /** Monday, whatever the browser reports for the locale (CBN working week). */
  override getFirstDayOfWeek(): number {
    return 1;
  }
}

export const DMY_DATE_FORMATS: MatDateFormats = {
  parse: { dateInput: 'DD/MM/YYYY' },
  display: {
    dateInput: { year: 'numeric', month: '2-digit', day: '2-digit' },
    monthYearLabel: { year: 'numeric', month: 'short' },
    dateA11yLabel: { year: 'numeric', month: 'long', day: 'numeric' },
    monthYearA11yLabel: { year: 'numeric', month: 'long' },
  },
};
