/**
 * One choice in an `app-combobox`. `value` is what the form binds (an id); `code` + `label` are
 * what people see and search, e.g. a GL account `{ value: id, code: '1100', label: 'Loan Portfolio' }`.
 */
export interface ComboOption {
  value: string;
  label: string;
  code?: string;
}

/** The text shown in the field once an option is chosen: "1100 — Loan Portfolio". */
export function optionText(option: ComboOption): string {
  return option.code ? `${option.code} — ${option.label}` : option.label;
}

/**
 * Options whose code or label contain every word typed, in any order and case: "loan 11"
 * finds "1100 — Loan Portfolio" and "1105 — Loan Loss Allowance". Punctuation on its own
 * (the "—" of a chosen option's text) is ignored, so it never hides everything.
 */
export function filterOptions(options: readonly ComboOption[], query: string): ComboOption[] {
  const words = query
    .toLowerCase()
    .split(/\s+/)
    .filter(word => /[\p{L}\p{N}]/u.test(word));
  if (!words.length) return [...options];
  return options.filter(option => {
    const text = `${option.code ?? ''} ${option.label}`.toLowerCase();
    return words.every(word => text.includes(word));
  });
}
