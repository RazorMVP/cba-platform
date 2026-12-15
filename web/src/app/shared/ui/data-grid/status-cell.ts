import { ChangeDetectionStrategy, Component } from '@angular/core';
import { ICellRendererAngularComp } from 'ag-grid-angular';
import { ICellRendererParams } from 'ag-grid-community';
import { BadgeVariant, StatusBadgeComponent } from '../../components/status-badge/status-badge';

export type StatusCellParams<T> = ICellRendererParams<T> & {
  variant: (value: string, row: T) => BadgeVariant;
};

/** A status column's cell: the shared `app-status-badge`, its colour chosen by the column. */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-status-cell',
  standalone: true,
  imports: [StatusBadgeComponent],
  template: `@if (label) { <app-status-badge [label]="label" [variant]="variant" /> }`,
})
export class StatusCellComponent<T> implements ICellRendererAngularComp {
  label = '';
  variant: BadgeVariant = 'neutral';

  agInit(params: StatusCellParams<T>): void {
    this.label = params.value == null ? '' : String(params.value);
    this.variant = this.label ? params.variant(this.label, params.data as T) : 'neutral';
  }

  refresh(params: StatusCellParams<T>): boolean {
    this.agInit(params);
    return true;
  }
}
