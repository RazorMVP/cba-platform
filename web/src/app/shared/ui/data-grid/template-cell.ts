import { ChangeDetectionStrategy, Component, TemplateRef } from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { ICellRendererAngularComp } from 'ag-grid-angular';
import { ICellRendererParams } from 'ag-grid-community';

/** What a cell template sees: `let-row` is the row, `let-value="value"` the field's value. */
export interface CellContext<T> {
  $implicit: T;
  row: T;
  value: unknown;
}

export type TemplateCellParams<T> = ICellRendererParams<T> & { template: TemplateRef<CellContext<T>> };

/**
 * Renders a cell from an Angular `<ng-template>` declared in the screen's own template, so the
 * cell gets Angular's escaping and the screen's component styles. The grid never builds cell
 * HTML from strings (no `cellRenderer: (p) => '<b>' + p.value + '</b>'`): customer text in a
 * string renderer is an XSS path.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-template-cell',
  standalone: true,
  imports: [NgTemplateOutlet],
  template: `@if (template) { <ng-container *ngTemplateOutlet="template; context: context" /> }`,
})
export class TemplateCellComponent<T> implements ICellRendererAngularComp {
  template: TemplateRef<CellContext<T>> | null = null;
  context: CellContext<T> | null = null;

  agInit(params: TemplateCellParams<T>): void {
    this.template = params.template;
    this.context = { $implicit: params.data as T, row: params.data as T, value: params.value };
  }

  refresh(params: TemplateCellParams<T>): boolean {
    this.agInit(params);
    return true;
  }
}
