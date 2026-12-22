import { Routes } from '@angular/router';
import { LoanDetailComponent } from './loan-detail/loan-detail';

export const LOANS_ROUTES: Routes = [
  // Lazy on its own (restyle 3a-3b): the list uses app-data-grid, so AG Grid loads with it,
  // not with the loan detail.
  { path: '', loadComponent: () => import('./loans-list').then(m => m.LoansListComponent) },
  // G.1 G1a: the application form, on its own (it was a branch of loan detail that asked for pasted ids).
  { path: 'new', loadComponent: () => import('./loan-new/loan-new').then(m => m.LoanNewComponent) },
  { path: ':id', component: LoanDetailComponent },
];
