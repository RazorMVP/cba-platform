import { Routes } from '@angular/router';
import { ConsentDetailComponent } from './consent-detail/consent-detail';

export const OPEN_BANKING_ROUTES: Routes = [
  // Lazy on its own (restyle 3a-4b): the list uses app-data-grid; AG Grid loads with it only.
  { path: '', loadComponent: () => import('./open-banking-list').then(m => m.OpenBankingListComponent) },
  { path: ':id', component: ConsentDetailComponent },
];
