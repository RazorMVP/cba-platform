import { Routes } from '@angular/router';
import { TellerDetailComponent } from './teller-detail/teller-detail';

export const TELLER_ROUTES: Routes = [
  // Lazy on its own (restyle 3a-3b): the list uses app-data-grid, so AG Grid loads with it,
  // not with the teller detail.
  { path: '', loadComponent: () => import('./teller-list').then(m => m.TellerListComponent) },
  { path: ':id', component: TellerDetailComponent },
];
