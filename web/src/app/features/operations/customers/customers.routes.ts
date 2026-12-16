import { Routes } from '@angular/router';
import { CustomerDetailComponent } from './customer-detail/customer-detail';

export const CUSTOMERS_ROUTES: Routes = [
  // Lazy on its own (restyle 3a-1): the list uses app-data-grid, so AG Grid loads with it,
  // not with the customer detail.
  { path: '', loadComponent: () => import('./customers-list').then(m => m.CustomersListComponent) },
  { path: ':id', component: CustomerDetailComponent },
];
