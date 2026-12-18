import { Routes } from '@angular/router';
import { LoanDetailComponent } from './loan-detail/loan-detail';

export const LOANS_ROUTES: Routes = [
  // Lazy on its own (restyle 3a-3b): the list uses app-data-grid, so AG Grid loads with it,
  // not with the loan detail.
  { path: '', loadComponent: () => import('./loans-list').then(m => m.LoansListComponent) },
  { path: ':id', component: LoanDetailComponent },
];
