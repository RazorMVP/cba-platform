import {
  ChangeDetectionStrategy, Component, Input, TemplateRef, ViewChild,
} from '@angular/core';
import { DialogConfig, DialogRef } from '@angular/cdk/dialog';
import { OverlayPanel } from './overlay-panel';

let nextId = 0;

const WIDTHS = { sm: '420px', md: '520px', wide: '680px' } as const;

/**
 * A centred modal dialog, in the shared `.modal` classes (so it looks as hand-written modals do).
 *
 * ```html
 * @if (activeModal === 'create') {
 *   <app-dialog heading="New Platform User" icon="person_add" (dismiss)="closeModal()">
 *     …fields…
 *     <ng-container dialogFooter>
 *       <button class="btn-secondary" (click)="closeModal()">Cancel</button>
 *       <button class="btn-primary" (click)="submit()">Create</button>
 *     </ng-container>
 *   </app-dialog>
 * }
 * ```
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-dialog',
  standalone: true,
  templateUrl: './dialog.html',
  styleUrl: './dialog.scss',
})
export class DialogComponent extends OverlayPanel {
  /** The dialog's title; also its accessible name. */
  @Input({ required: true }) heading = '';
  /** Material icon name shown before the title. */
  @Input() icon = '';
  @Input() tone: 'default' | 'danger' = 'default';
  @Input() size: keyof typeof WIDTHS = 'md';
  /** `alertdialog` for confirmations of something that can't be undone. */
  @Input() role: 'dialog' | 'alertdialog' = 'dialog';

  @ViewChild('panel', { static: true }) private panel!: TemplateRef<unknown>;

  readonly titleId = `app-dialog-title-${nextId++}`;

  protected panelTemplate(): TemplateRef<unknown> { return this.panel; }

  protected panelConfig(): Partial<DialogConfig<unknown, DialogRef<unknown, unknown>>> {
    return {
      role: this.role,
      ariaLabelledBy: this.titleId,
      width: WIDTHS[this.size],
      maxWidth: '100vw',
      autoFocus: 'first-tabbable',
      panelClass: 'app-dialog-pane',
      backdropClass: 'app-overlay-backdrop',
    };
  }
}
