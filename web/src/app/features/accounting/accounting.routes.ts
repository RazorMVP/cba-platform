import { Routes } from '@angular/router';
import { JournalEntriesComponent } from './journal-entries';
import { ProvisioningComponent } from './provisioning';
import { GlClosuresComponent } from './gl-closures';
import { AccountingRulesComponent } from './accounting-rules';
import { TrialBalanceComponent } from './trial-balance';

export const ACCOUNTING_ROUTES: Routes = [
  // On app-data-grid (restyle 3c-1b): lazy, so AG Grid loads with these screens only.
  {
    path: 'gl-accounts',
    loadComponent: () => import('./gl-accounts').then((m) => m.GlAccountsComponent),
  },
  { path: 'journal-entries', component: JournalEntriesComponent },
  { path: 'provisioning', component: ProvisioningComponent },
  {
    path: 'financial-activity',
    loadComponent: () =>
      import('./financial-activity-accounts').then((m) => m.FinancialActivityAccountsComponent),
  },
  { path: 'gl-closures', component: GlClosuresComponent },
  { path: 'accounting-rules', component: AccountingRulesComponent },
  { path: 'trial-balance', component: TrialBalanceComponent },
];
