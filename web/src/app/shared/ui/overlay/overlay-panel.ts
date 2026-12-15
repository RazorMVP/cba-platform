import {
  Directive, EventEmitter, Injector, OnDestroy, OnInit, Output, TemplateRef, ViewContainerRef, inject,
} from '@angular/core';
import { Dialog, DialogConfig, DialogRef } from '@angular/cdk/dialog';
import { createNoopScrollStrategy } from '@angular/cdk/overlay';
import { Subscription } from 'rxjs';

/**
 * What a sheet and a dialog share: while the component exists, its panel template is open in a
 * CDK dialog — focus trapped inside, everything else hidden from screen readers, focus returned
 * on close to what had it before (the row or button that opened it).
 *
 * The screen stays in charge of whether it is open: put the component inside the screen's
 * `@if`. Esc and a backdrop click don't close anything themselves — they emit `dismiss`, and the
 * screen decides (a "saving…" modal can refuse). When the `@if` turns false the component is
 * destroyed and the panel closes.
 */
@Directive()
export abstract class OverlayPanel implements OnInit, OnDestroy {
  /** Esc, a backdrop click or the close button: the screen should close it (or refuse). */
  @Output() readonly dismiss = new EventEmitter<void>();

  protected readonly injector = inject(Injector);
  private readonly dialog = inject(Dialog);
  private readonly viewContainerRef = inject(ViewContainerRef);
  private ref: DialogRef<unknown, unknown> | null = null;
  private readonly subs = new Subscription();

  protected abstract panelTemplate(): TemplateRef<unknown>;
  protected abstract panelConfig(): Partial<DialogConfig<unknown, DialogRef<unknown, unknown>>>;

  ngOnInit(): void {
    const ref = this.dialog.open(this.panelTemplate(), {
      viewContainerRef: this.viewContainerRef,
      disableClose: true,               // the screen decides; see dismiss
      hasBackdrop: true,
      ariaModal: true,
      restoreFocus: true,
      closeOnNavigation: true,
      // The app scrolls inside the shell, not the page: blocking page scroll would only add a
      // scrollbar gutter to <html> and shift the layout.
      scrollStrategy: createNoopScrollStrategy(),
      ...this.panelConfig(),
    });
    this.ref = ref;
    this.subs.add(ref.backdropClick.subscribe(() => this.dismiss.emit()));
    this.subs.add(ref.keydownEvents.subscribe(e => {
      if (e.key === 'Escape') { e.preventDefault(); this.dismiss.emit(); }
    }));
    // Closed by something else (navigation, closeAll): tell the screen, so its state follows.
    this.subs.add(ref.closed.subscribe(() => {
      if (this.ref) { this.ref = null; this.dismiss.emit(); }
    }));
  }

  ngOnDestroy(): void {
    this.subs.unsubscribe();
    const ref = this.ref;
    this.ref = null;
    ref?.close();
  }
}
