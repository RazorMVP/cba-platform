/**
 * Screens covered by the visual + accessibility suite. Grouped by restyle phase 3 risk order
 * (docs/plans/2026-12-15-back-office-restyle.md). Each later restyle PR adds the routes it touches.
 * `name` is the screenshot file name; keep it stable — renaming orphans the baseline.
 */
export interface VisualRoute {
  name: string;
  path: string;
}

export const VISUAL_ROUTES: VisualRoute[] = [
  // (a) front office
  { name: 'dashboard', path: '/operations/dashboard' },
  { name: 'customers-list', path: '/operations/customers' },
  { name: 'accounts-list', path: '/operations/accounts' },
  { name: 'loans-list', path: '/operations/loans' },
  { name: 'customer-detail', path: '/operations/customers/c1000000-0000-4000-8000-000000000001' },
  { name: 'customer-new', path: '/operations/customers/new' }, // restyle 3a-2
  { name: 'loan-detail', path: '/operations/loans/d1000000-0000-4000-8000-000000000002' },
  { name: 'loan-new', path: '/operations/loans/new' }, // G.1 G1a
  { name: 'account-savings', path: '/operations/accounts/a1000000-0000-4000-8000-000000000001' }, // deposit open items W-2
  { name: 'account-term-deposit', path: '/operations/accounts/a1000000-0000-4000-8000-0000000000f1' }, // GL PR 3d
  { name: 'account-recurring-deposit', path: '/operations/accounts/a1000000-0000-4000-8000-0000000000f2' }, // GL PR 3e-2
  { name: 'account-term-deposit-monthly', path: '/operations/accounts/a1000000-0000-4000-8000-0000000000f3' }, // deposit open items P-2
  { name: 'account-new', path: '/operations/accounts/new' }, // deposit open items R
  // (b) money flows — skin only during the restyle
  { name: 'payments-list', path: '/operations/payments' },
  { name: 'payment-detail', path: '/operations/payments/9b000000-0000-4000-8000-000000000001' }, // 3b-3: completed, cross-currency
  { name: 'payment-detail-external', path: '/operations/payments/9b000000-0000-4000-8000-000000000002' }, // 3b-3: SWIFT, awaiting settlement
  { name: 'teller-list', path: '/operations/teller' },
  { name: 'teller-detail', path: '/operations/teller/7e000000-0000-4000-8000-000000000001' }, // 3b-4: active, an open NGN session
  { name: 'cards-terminal', path: '/cards/terminal' },
  // products
  { name: 'loan-products', path: '/products/loan-products' },
  { name: 'charges', path: '/products/charges' },
  { name: 'deposit-product-term', path: '/products/deposit-products/f2000000-0000-4000-8000-0000000000f1' }, // GL PR 3d
  { name: 'deposit-product-recurring', path: '/products/deposit-products/f2000000-0000-4000-8000-0000000000f2' }, // GL PR 3e-2
  // (c) accounting, cards, reports
  { name: 'gl-accounts', path: '/accounting/gl-accounts' },
  { name: 'journal-entries', path: '/accounting/journal-entries' },
  { name: 'trial-balance', path: '/accounting/trial-balance' },
  { name: 'accounting-rules', path: '/accounting/accounting-rules' }, // restyle 2d pilot
  { name: 'accounting-provisioning', path: '/accounting/provisioning' }, // 3c-1b
  { name: 'accounting-financial-activity', path: '/accounting/financial-activity' }, // 3c-1b
  { name: 'accounting-gl-closures', path: '/accounting/gl-closures' }, // 3c-1b
  { name: 'cards-list', path: '/cards' },
  { name: 'cards-settlement', path: '/cards/settlement' },
  { name: 'cards-disputes', path: '/cards/disputes' },
  { name: 'reports-list', path: '/reports/list' },
  { name: 'reports-cob', path: '/reports/cob' },
  { name: 'treasury-placements', path: '/treasury/placements' },
  { name: 'treasury-interbank', path: '/treasury/interbank' }, // restyle 3c-2b
  { name: 'treasury-liquidity', path: '/treasury/liquidity' }, // restyle 3c-2b
  { name: 'open-banking-consents', path: '/open-banking' },
  { name: 'consent-detail', path: '/open-banking/obc-20261201' }, // restyle 3a-4b
  // (d) admin / system long tail
  { name: 'admin-users', path: '/admin/users' },
  { name: 'admin-audit-log', path: '/admin/audit-log' },
  { name: 'admin-fraud-alerts', path: '/admin/fraud-alerts' },
  { name: 'admin-standing-instructions', path: '/admin/standing-instructions' }, // 3b-4: a FIXED (active) and an OUTSTANDING_BALANCE (disabled) instruction
  { name: 'system-config', path: '/system/config' },
  { name: 'system-exchange-rates', path: '/system/exchange-rates' },
  { name: 'system-charge-caps', path: '/system/charge-caps' }, // L.4b
  { name: 'groups', path: '/groups' },
  { name: 'centers', path: '/groups/centers' }, // restyle 3a-4b
  { name: 'group-detail', path: '/groups/groups/9a000000-0000-4000-8000-000000000001' }, // restyle 3a-4b
  { name: 'center-detail', path: '/groups/centers/9a100000-0000-4000-8000-000000000001' }, // restyle 3a-4b
];
