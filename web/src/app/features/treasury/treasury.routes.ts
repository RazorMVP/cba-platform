import { Routes } from '@angular/router';
import { TreasuryLiquidityComponent } from './liquidity';

// Placements and interbank are grids (AG Grid): lazy, so the grid loads with them and not with the treasury chunk.
export const TREASURY_ROUTES: Routes = [
  { path: '', redirectTo: 'placements', pathMatch: 'full' },
  { path: 'placements', loadComponent: () => import('./placements').then(m => m.TreasuryPlacementsComponent) },
  { path: 'interbank',  loadComponent: () => import('./interbank').then(m => m.TreasuryInterbankComponent) },
  { path: 'liquidity',  component: TreasuryLiquidityComponent },
];
