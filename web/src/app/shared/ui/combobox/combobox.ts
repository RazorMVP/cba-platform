import {
  ChangeDetectionStrategy, Component, EventEmitter, Input, OnChanges, Output, SimpleChanges, booleanAttribute, forwardRef,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ControlValueAccessor, FormControl, NG_VALUE_ACCESSOR, ReactiveFormsModule } from '@angular/forms';
import { MatAutocompleteModule } from '@angular/material/autocomplete';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { provideFormFieldDefaults } from '../form-field';
import { ComboOption, filterOptions, optionText } from './combo-option';

/**
 * A labelled "type to find, then pick" field for long lists (GL accounts, offices, products).
 * Binds the chosen option's **`value`** (an id) or null.
 *
 * ```html
 * <app-combobox label="Debit Account" required [options]="glOptions" [(ngModel)]="form.debitAccountId" />
 * ```
 *
 * - Typing filters by code or label; arrow keys move, Enter picks, Esc closes.
 * - **Only a listed option can become the value.** While the text isn't a chosen option the
 *   value is null; leave the field without picking and the text is cleared (Material's
 *   `requireSelection`). A typo can never be sent as an id.
 * - The whole Material field lives in here, as in `app-date-input`.
 *
 * Built on `mat-autocomplete`, not `@angular/aria`'s combobox: see `shared/ui/README.md`.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-combobox',
  standalone: true,
  imports: [ReactiveFormsModule, MatFormFieldModule, MatInputModule, MatAutocompleteModule],
  templateUrl: './combobox.html',
  styleUrl: './combobox.scss',
  providers: [
    { provide: NG_VALUE_ACCESSOR, useExisting: forwardRef(() => ComboboxComponent), multi: true },
    provideFormFieldDefaults(),
  ],
})
export class ComboboxComponent implements ControlValueAccessor, OnChanges {
  @Input({ required: true }) label = '';
  @Input() options: readonly ComboOption[] = [];
  @Input() placeholder = 'Type to search';
  /** Shown in the list when nothing matches what was typed. */
  @Input() noMatchText = 'No matches';
  @Input({ transform: booleanAttribute }) required = false;
  /** The screen finds the options for the typed text (`(searchText)`); they are shown unfiltered. */
  @Input({ transform: booleanAttribute }) serverSearch = false;
  /** What was typed, on every keystroke (debounce it in the screen). */
  @Output() readonly searchText = new EventEmitter<string>();

  /**
   * The chosen option. With `requireSelection` Material writes here only when an option is
   * picked, or null when the list closes after typing without a pick — never the typed text.
   */
  readonly control = new FormControl<ComboOption | null>(null);
  filtered: ComboOption[] = [];

  readonly display = (v: ComboOption | null): string => (v ? optionText(v) : '');

  /** What the form holds: the chosen option's value. */
  private value: string | null = null;
  /** Text typed since the last pick ('' when the field shows a pick or nothing). */
  private query = '';
  private onChange: (value: string | null) => void = () => undefined;
  private onTouched: () => void = () => undefined;

  constructor() {
    this.control.valueChanges.pipe(takeUntilDestroyed()).subscribe(option => {
      this.query = '';
      this.filtered = [...this.options];
      this.emit(option?.value ?? null);
    });
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (!changes['options']) return;
    if (this.query) {
      this.filtered = this.matching(this.query); // keep the user's typing
    } else {
      this.resolve(); // options often arrive after the form's value (e.g. Edit on a slow load)
    }
  }

  /**
   * Typing filters the list, and the form's value is null until an option is picked — unless
   * the text is still exactly the picked option's (typed back, or a key that changed nothing).
   */
  onInput(text: string): void {
    this.query = text;
    this.filtered = this.matching(text);
    this.searchText.emit(text);
    const picked = this.control.value;
    this.emit(picked && optionText(picked) === text ? picked.value : null);
  }

  /** "No matches" waits for typing when the server searches (an empty list then means "not yet"). */
  get noMatchVisible(): boolean {
    return !this.serverSearch || this.query.trim().length > 0;
  }

  writeValue(value: string | null | undefined): void {
    this.value = value || null;
    this.resolve();
  }

  registerOnChange(fn: (value: string | null) => void): void { this.onChange = fn; }
  registerOnTouched(fn: () => void): void { this.onTouched = fn; }

  setDisabledState(disabled: boolean): void {
    if (disabled) this.control.disable({ emitEvent: false });
    else this.control.enable({ emitEvent: false });
  }

  touched(): void { this.onTouched(); }

  /** Shows the option for `value`; nothing if it isn't (yet) among the options. */
  private resolve(): void {
    this.query = '';
    const option = this.options.find(o => o.value === this.value) ?? null;
    this.control.setValue(option, { emitEvent: false });
    this.filtered = [...this.options];
  }

  private matching(text: string): ComboOption[] {
    return this.serverSearch ? [...this.options] : filterOptions(this.options, text);
  }

  private emit(value: string | null): void {
    if (value === this.value) return;
    this.value = value;
    this.onChange(value);
  }
}
