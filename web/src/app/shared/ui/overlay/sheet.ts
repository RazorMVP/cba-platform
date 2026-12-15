import {
  ChangeDetectionStrategy, Component, Input, TemplateRef, ViewChild,
} from '@angular/core';
import { DialogConfig, DialogRef } from '@angular/cdk/dialog';
import { createGlobalPositionStrategy } from '@angular/cdk/overlay';
import { OverlayPanel } from './overlay-panel';

/**
 * A side sheet anchored to the right edge, for a record's details beside the list it came from.
 *
 * ```html
 * @if (selected) {
 *   <app-sheet label="Audit record" (dismiss)="closeDetail()">
 *     <ng-container sheetTitle>…badges or a title…</ng-container>
 *     …body…
 *   </app-sheet>
 * }
 * ```
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-sheet',
  standalone: true,
  templateUrl: './sheet.html',
  styleUrl: './sheet.scss',
})
export class SheetComponent extends OverlayPanel {
  /** Accessible name of the sheet (the visible title may be badges). */
  @Input({ required: true }) label = '';
  @Input() width = '480px';

  @ViewChild('panel', { static: true }) private panel!: TemplateRef<unknown>;

  protected panelTemplate(): TemplateRef<unknown> { return this.panel; }

  protected panelConfig(): Partial<DialogConfig<unknown, DialogRef<unknown, unknown>>> {
    return {
      ariaLabel: this.label,
      width: this.width,
      maxWidth: '95vw',
      height: '100vh',
      positionStrategy: createGlobalPositionStrategy(this.injector).top('0').right('0'),
      // Focus the sheet itself: a reader starts at its top, and no button shows a focus ring.
      autoFocus: 'dialog',
      panelClass: 'app-sheet-pane',
      backdropClass: ['app-overlay-backdrop', 'app-overlay-backdrop--light'],
    };
  }
}
