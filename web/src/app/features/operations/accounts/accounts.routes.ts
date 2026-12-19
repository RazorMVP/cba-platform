import { Routes } from '@angular/router';
import { AccountDetailComponent } from './account-detail/account-detail';

export const ACCOUNTS_ROUTES: Routes = [
  // Lazy on its own (restyle 3a-3b): the list uses app-data-grid, so AG Grid loads with it,
  // not with the account detail.
  { path: '', loadComponent: () => import('./accounts-list').then(m => m.AccountsListComponent) },
  { path: ':id', component: AccountDetailComponent },
];
