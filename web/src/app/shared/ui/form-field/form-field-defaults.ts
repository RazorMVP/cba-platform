import { Provider } from '@angular/core';
import { MAT_FORM_FIELD_DEFAULT_OPTIONS, MatFormFieldDefaultOptions } from '@angular/material/form-field';

/**
 * One look for every Material field: outlined, label always shown, no space reserved for a
 * message until there is one. Provide it on the screen (or its feature route) — not in
 * app.config, which would pull the form-field code into the initial bundle.
 */
export const FORM_FIELD_DEFAULTS: MatFormFieldDefaultOptions = {
  appearance: 'outline',
  floatLabel: 'always',
  subscriptSizing: 'dynamic',
};

export function provideFormFieldDefaults(): Provider[] {
  return [{ provide: MAT_FORM_FIELD_DEFAULT_OPTIONS, useValue: FORM_FIELD_DEFAULTS }];
}
