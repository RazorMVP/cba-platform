import { Routes } from '@angular/router';
import { DepositProductsListComponent } from './deposit-products-list';

export const DEPOSIT_PRODUCTS_ROUTES: Routes = [
  { path: '', component: DepositProductsListComponent },
  // Lazy on its own: the rate charts card uses AG Grid, which the list doesn't need (deposit open items R).
  {
    path: ':id',
    loadComponent: () => import('./deposit-product-detail/deposit-product-detail').then(m => m.DepositProductDetailComponent),
  },
];
