import { ChangeDetectionStrategy, Component, ElementRef, Input, ViewChild, forwardRef } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  AbstractControl, ControlValueAccessor, FormControl, NG_VALIDATORS, NG_VALUE_ACCESSOR,
  ReactiveFormsModule, ValidationErrors, Validator,
} from '@angular/forms';
import { DateAdapter, MAT_DATE_FORMATS, MAT_DATE_LOCALE } from '@angular/material/core';
import { MatDatepickerModule } from '@angular/material/datepicker';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { DMY_DATE_FORMATS, DmyDateAdapter } from './dmy-date-adapter';
import { fromIsoDate, toIsoDate } from './dmy-date';
import { provideFormFieldDefaults } from './form-field-defaults';

/**
 * A labelled date field: type DD/MM/YYYY or pick from the calendar. Binds a **yyyy-MM-dd
 * string** (or null) — the same value `<input type="date">` gave — so a screen swaps one for
 * the other without changing its logic or what it sends.
 *
 * ```html
 * <app-date-input label="From" [(ngModel)]="filter.from" />
 * ```
 *
 * Text that isn't a real DD/MM/YYYY date shows "Use DD/MM/YYYY", binds null and makes the
 * control invalid (`invalid`, and the `dateFormat` error in a form) — check it before using the
 * value.
 *
 * The whole Material field lives in here: a `mat-form-field` can't find an input projected into
 * it through another component.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-date-input',
  standalone: true,
  imports: [ReactiveFormsModule, MatFormFieldModule, MatInputModule, MatDatepickerModule],
  templateUrl: './date-input.html',
  styleUrl: './date-input.scss',
  providers: [
    { provide: NG_VALUE_ACCESSOR, useExisting: forwardRef(() => DateInputComponent), multi: true },
    { provide: NG_VALIDATORS, useExisting: forwardRef(() => DateInputComponent), multi: true },
    { provide: DateAdapter, useClass: DmyDateAdapter },
    { provide: MAT_DATE_FORMATS, useValue: DMY_DATE_FORMATS },
    { provide: MAT_DATE_LOCALE, useValue: 'en-NG' },
    provideFormFieldDefaults(),
  ],
})
export class DateInputComponent implements ControlValueAccessor, Validator {
  @Input({ required: true }) label = '';

  readonly control = new FormControl<Date | null>(null);

  @ViewChild('text', { static: true }) private text!: ElementRef<HTMLInputElement>;

  private onChange: (value: string | null) => void = () => undefined;
  private onTouched: () => void = () => undefined;
  private onValidatorChange: () => void = () => undefined;

  constructor() {
    this.control.valueChanges.pipe(takeUntilDestroyed()).subscribe(date => {
      this.onChange(date ? toIsoDate(date) : null);
      this.onValidatorChange();
    });
  }

  /** The text typed can't be read as DD/MM/YYYY. */
  get invalid(): boolean {
    return this.control.hasError('matDatepickerParse');
  }

  writeValue(value: string | null | undefined): void {
    const date = fromIsoDate(value);
    this.control.setValue(date, { emitEvent: false });
    // A typo already binds null, so Material sees "no change" and leaves the typed text on
    // screen (its parse error does clear). Empty the text ourselves, e.g. on a filter's Clear.
    if (!date) this.text.nativeElement.value = '';
  }

  registerOnChange(fn: (value: string | null) => void): void { this.onChange = fn; }
  registerOnTouched(fn: () => void): void { this.onTouched = fn; }
  registerOnValidatorChange(fn: () => void): void { this.onValidatorChange = fn; }

  setDisabledState(disabled: boolean): void {
    if (disabled) this.control.disable({ emitEvent: false });
    else this.control.enable({ emitEvent: false });
  }

  validate(_: AbstractControl): ValidationErrors | null {
    return this.invalid ? { dateFormat: true } : null;
  }

  touched(): void { this.onTouched(); }
}
