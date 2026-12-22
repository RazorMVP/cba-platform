import { Routes } from '@angular/router';
import { GroupDetailComponent } from './group-detail/group-detail';
import { CenterDetailComponent } from './center-detail/center-detail';

export const GROUPS_ROUTES: Routes = [
  // Lazy on their own (restyle 3a-4b): the lists use app-data-grid, so AG Grid loads with them,
  // not with the detail pages.
  { path: '', loadComponent: () => import('./groups-list').then(m => m.GroupsListComponent) },
  { path: 'centers', loadComponent: () => import('./centers-list').then(m => m.CentersListComponent) },
  { path: 'groups/:id', component: GroupDetailComponent },
  { path: 'centers/:id', component: CenterDetailComponent },
];
