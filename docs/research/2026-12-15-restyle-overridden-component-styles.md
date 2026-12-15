# Component styles that never apply today (restyle input for phase 3)

> Written 2026-12-15 for restyle PR 1a (`docs/plans/2026-12-15-back-office-restyle.md`). Kept as a decision list for phase 3, not a bug list to fix now.

## What this is

Until PR 1a every component re-emitted the shared classes from `_design-system.scss`. Angular scoped each copy, adding one attribute (one class of specificity) per selector part. Where a component's own rule hits the same element and sets the same property with lower specificity, the shared rule wins and the component's declaration has **never applied**. Example: `<td class="muted">` in a `.data-table` renders in the normal text colour, because `.data-table td` beats `.muted`.

PR 1a kept exactly this behaviour (`@include strong`, `_strength.scss`), so nothing below changed. Phase 3 restyles each screen; for every row it should decide on purpose — keep today's look (delete the dead declaration) or apply the component's intent (remove the shared rule's strength) — and review the screenshot.

**Found by:** comparing each shared rule with each component rule for the same property, then checking the pair against the component's parsed template tree (Angular's own template parser), static classes plus `[class.x]` bindings; an element with an `[ngClass]` or `[class]` binding is treated as possibly having any class, so a few rows may not occur in practice — check the template before acting on one. Candidate pairs 483 -> real 341 in 68 components.

## Patterns

| Shared rule that wins | Component rules it silences |
|---|---|
| `.data-table td` | 66 |
| `.btn-primary:disabled` | 51 |
| `.btn-secondary:disabled` | 43 |
| `.data-table tr:last-child td` | 41 |
| `.form-input:disabled` | 31 |
| `.form-field:last-child` | 30 |
| `.btn-icon:hover` | 28 |
| `.btn-danger:disabled` | 28 |
| `.data-table th` | 17 |
| `.tab-item:hover` | 5 |
| `.modal__body p` | 1 |

## CSS variables that are used but never defined (found in 1b)

These `var(--x)` references have no definition anywhere, so the declaration is invalid at computed-value time: a border or background using one does **not render** today (where a fallback is given, the fallback applies). 1b deliberately did not define them (its variables are all `--cba-*`); phase 3 should point each at a `--cba-*` token and review the screenshot.

| Variable | Where (app code) | Today |
|---|---|---|
| `--color-border` | `accounting/trial-balance.scss` ×5, `admin/sms-campaigns.scss` ×5 | no border |
| `--bg-surface` | `admin/sms-campaigns.scss` ×4 (2 with fallback), `operations/payments/payments-list.html` | no fill / fallback |
| `--border`, `--bg-hover` | `system/field-configuration.scss` ×2, ×4 | no border / no hover fill |
| `--color-primary-rgb` | `admin/sms-campaigns.scss` (with fallback) | fallback |
| `--color-warning`, `--color-info` | `operations/accounts/account-detail/account-detail.scss` (with fallback) | fallback |
| `--color-danger` | `operations/customers/customer-detail/customer-detail.html` (with fallback) | fallback |
| `--color-text-muted`, `--color-border-default` | four product detail templates (fixed/recurring deposit, deposit product, share), with fallback | fallback |

`app/app.html` also uses Angular's starter-template variables (`--electric-violet`, `--pill-accent`, …) but is dead: `App` has an inline `<router-outlet>` template. Delete it in phase 4. The `*.prototype.html` design files define their own variables and aren't built.

## By component

### `accounting/accounting-rules.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f9fafb)
- own `.empty-cell` loses to shared `.data-table td` — padding (0.75rem 1.25rem -> 2.5rem 1rem); color (var(--color-text) -> var(--color-muted))
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)

### `accounting/gl-accounts.scss`

- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `accounting/gl-closures.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> #888888)

### `accounting/journal-entries.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)

### `accounting/provisioning.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)

### `accounting/trial-balance.scss`

- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.col-num` loses to shared `.data-table th` — text-align (left -> right)
- own `.gl-code` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))
- own `.val-positive` loses to shared `.data-table td` — color (var(--color-text) -> #065f46)

### `admin/audit-log.scss`

- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> #888888)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))
- own `.id-cell` loses to shared `.data-table td` — color (var(--color-text) -> #888888)
- own `.user-cell` loses to shared `.data-table td` — color (var(--color-text) -> #888888)

### `admin/bulk-import.scss`

- own `.empty-row` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted)); padding (0.75rem 1.25rem -> 24px)
- own `.error-msg` loses to shared `.data-table td` — color (var(--color-text) -> #dc2626)
- own `.error-text` loses to shared `.data-table td` — color (var(--color-text) -> #dc2626)
- own `.success-text` loses to shared `.data-table td` — color (var(--color-text) -> #16a34a)

### `admin/compliance-report.scss`

- own `.num-col` loses to shared `.data-table th` — text-align (left -> right)

### `admin/hooks.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `admin/maker-checker.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `admin/notifications.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))
- own `.tab-item` loses to shared `.tab-item:hover` — color (var(--color-text) -> var(--color-muted))

### `admin/offices.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `admin/open-banking.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `admin/roles.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `admin/sms-campaigns.scss`

- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `admin/staff.scss`

- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f9fafb)
- own `.empty-cell` loses to shared `.data-table td` — padding (0.75rem 1.25rem -> 2.5rem 1rem); color (var(--color-text) -> var(--color-muted))
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `admin/standing-instructions.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f9fafb)
- own `.empty-cell` loses to shared `.data-table td` — padding (0.75rem 1.25rem -> 2.5rem 1rem); color (var(--color-text) -> var(--color-muted))
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `admin/users.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `cards/interchange/interchange.scss`

- own `.rate-cell` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-primary))

### `cards/settlement/settlement.scss`

- own `.diff` loses to shared `.data-table td` — color (var(--color-text) -> #dc2626)

### `cards/webhooks/webhooks.scss`

- own `.group-label` loses to shared `.modal__body p` — margin (0 -> 0.75rem 0 0.375rem)

### `groups/center-detail/center-detail.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `groups/centers-list.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `groups/group-detail/group-detail.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.danger` loses to shared `.data-table td` — color (var(--color-text) -> #dc2626)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))
- own `.success` loses to shared `.data-table td` — color (var(--color-text) -> #16a34a)

### `groups/groups-list.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `open-banking/consent-detail/consent-detail.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)

### `open-banking/open-banking-list.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `operations/accounts/account-detail/account-detail.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.col-amount` loses to shared `.data-table th` — text-align (left -> right)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))
- own `.tab-item` loses to shared `.tab-item:hover` — color (var(--color-text) -> var(--color-muted))

### `operations/accounts/accounts-list.scss`

- own `.amount--neg` loses to shared `.data-table td` — color (var(--color-text) -> #dc2626)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))
- own `.empty-row` loses to shared `.data-table td` — color (var(--color-text) -> #888888); padding (0.75rem 1.25rem -> 40px!)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> #888888)

### `operations/customers/customer-detail/customer-detail.scss`

- own `.amount--neg` loses to shared `.data-table td` — color (var(--color-text) -> #dc2626)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> #888888)
- own `.tab-item` loses to shared `.tab-item:hover` — color (var(--color-text) -> #888888)

### `operations/customers/customers-list.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))
- own `.empty-row` loses to shared `.data-table td` — color (var(--color-text) -> #888888); padding (0.75rem 1.25rem -> 40px!)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> #888888)

### `operations/dashboard/dashboard.scss`

- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))
- own `.empty-row` loses to shared `.data-table td` — color (var(--color-text) -> #888888); padding (0.75rem 1.25rem -> 32px!)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> #888888)

### `operations/loans/loan-detail/loan-detail.scss`

- own `.amount--paid` loses to shared `.data-table td` — color (var(--color-text) -> #16a34a)
- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 16px)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> #888888)
- own `.tab-item` loses to shared `.tab-item:hover` — color (var(--color-text) -> #888888)

### `operations/loans/loans-list.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))
- own `.empty-row` loses to shared `.data-table td` — color (var(--color-text) -> #888888); padding (0.75rem 1.25rem -> 40px!)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> #888888)

### `operations/payments/payment-detail/payment-detail.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)

### `operations/payments/payments-list.scss`

- own `.acct-cell` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))
- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.col-amount` loses to shared `.data-table th` — text-align (left -> right)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `operations/teller/teller-detail/teller-detail.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.col-right` loses to shared `.data-table th` — text-align (left -> right)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))
- own `.tab-item` loses to shared `.tab-item:hover` — color (var(--color-text) -> var(--color-muted))

### `operations/teller/teller-list.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `products/charges/charges.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))

### `products/deposit-products/deposit-product-detail/deposit-product-detail.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)

### `products/deposit-products/deposit-products-list.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))

### `products/fixed-deposits/fixed-deposit-detail/fixed-deposit-detail.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)

### `products/fixed-deposits/fixed-deposits-list.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))

### `products/loan-products/loan-product-detail/loan-product-detail.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)

### `products/loan-products/loan-products-list.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))

### `products/recurring-deposits/recurring-deposit-detail/recurring-deposit-detail.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)

### `products/recurring-deposits/recurring-deposits-list.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))

### `products/shares/share-detail/share-detail.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)

### `products/shares/shares-list.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid rgba(0, 0, 0, 0.04))

### `reports/cob-scheduler.scss`

- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)

### `reports/report-mailing.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `reports/reports-list.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `system/account-number-formats.scss`

- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> var(--color-muted))
- own `.empty-cell` loses to shared `.data-table td` — padding (0.75rem 1.25rem -> 2.5rem 1rem); color (var(--color-text) -> var(--color-muted))
- own `.muted-cell` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `system/codes.scss`

- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)

### `system/credit-bureau.scss`

- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> var(--color-muted))

### `system/datatables.scss`

- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> var(--color-muted))

### `system/exchange-rates.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f9fafb)
- own `.empty-cell` loses to shared `.data-table td` — padding (0.75rem 1.25rem -> 2.5rem 1rem); color (var(--color-text) -> var(--color-muted))
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `system/floating-rates.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)

### `system/funds.scss`

- own `.empty-cell` loses to shared `.data-table td` — padding (0.75rem 1.25rem -> 2.5rem 1rem); color (var(--color-text) -> var(--color-muted))
- own `.muted-cell` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `system/global-config.scss`

- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)

### `system/holidays.scss`

- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `system/payment-types.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f9fafb)
- own `.desc-cell` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))
- own `.empty-cell` loses to shared `.data-table td` — padding (0.75rem 1.25rem -> 2.5rem 1rem); color (var(--color-text) -> var(--color-muted))
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)

### `system/surveys.scss`

- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> transparent); color (var(--color-primary) -> var(--color-muted))

### `system/taxes.scss`

- own `.action-cell` loses to shared `.data-table th` — text-align (left -> right)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `treasury/interbank.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

### `treasury/liquidity.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))
- own `.positive` loses to shared `.data-table td` — color (var(--color-text) -> #16a34a)

### `treasury/placements.scss`

- own `.btn-danger` loses to shared `.btn-danger:disabled` — cursor (not-allowed -> pointer)
- own `.btn-icon` loses to shared `.btn-icon:hover` — background (#f1f5f9 -> none); color (var(--color-primary) -> var(--color-muted))
- own `.btn-primary` loses to shared `.btn-primary:disabled` — cursor (not-allowed -> pointer)
- own `.btn-secondary` loses to shared `.btn-secondary:disabled` — cursor (not-allowed -> pointer)
- own `.data-table td` loses to shared `.data-table tr:last-child td` — border-bottom (none -> 1px solid #f1f5f9)
- own `.form-field` loses to shared `.form-field:last-child` — margin-bottom (0 -> 1rem)
- own `.form-input` loses to shared `.form-input:disabled` — color (var(--color-muted) -> var(--color-text)); background (#f9fafb -> #fff)
- own `.muted` loses to shared `.data-table td` — color (var(--color-text) -> var(--color-muted))

