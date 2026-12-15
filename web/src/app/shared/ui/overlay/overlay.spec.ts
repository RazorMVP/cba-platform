import { ChangeDetectionStrategy, Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { OverlayContainer } from '@angular/cdk/overlay';
import { DialogComponent } from './dialog';
import { SheetComponent } from './sheet';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  standalone: true,
  imports: [DialogComponent, SheetComponent],
  template: `
    @if (dialogOpen) {
      <app-dialog heading="New Platform User" icon="person_add" [role]="role" (dismiss)="dismissed = dismissed + 1">
        <input class="first-field" aria-label="Name">
        <ng-container dialogFooter><button class="save">Save</button></ng-container>
      </app-dialog>
    }
    @if (sheetOpen) {
      <app-sheet label="Audit record" (dismiss)="dismissed = dismissed + 1">
        <ng-container sheetTitle><span class="badge">LOAN</span></ng-container>
        <p class="sheet-body">Details</p>
      </app-sheet>
    }`,
})
class HostComponent {
  dialogOpen = false;
  sheetOpen = false;
  role: 'dialog' | 'alertdialog' = 'dialog';
  dismissed = 0;
}

describe('overlay panels (app-dialog, app-sheet)', () => {
  let overlay: HTMLElement;

  function setup(state: Partial<HostComponent>) {
    const fixture = TestBed.createComponent(HostComponent);
    Object.assign(fixture.componentInstance, state);
    fixture.detectChanges();
    return { fixture, host: fixture.componentInstance };
  }

  const panel = () => overlay.querySelector<HTMLElement>('.cdk-dialog-container');
  const escape = () =>
    document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [HostComponent] });
    overlay = TestBed.inject(OverlayContainer).getContainerElement();
  });

  describe('dialog', () => {
    it('opens while it is in the template, as a labelled modal dialog with body and footer', () => {
      setup({ dialogOpen: true });
      const el = panel()!;
      expect(el.getAttribute('role')).toBe('dialog');
      expect(el.getAttribute('aria-modal')).toBe('true');
      const title = overlay.querySelector(`#${el.getAttribute('aria-labelledby')}`);
      expect(title?.tagName).toBe('H2');
      expect(title?.textContent).toContain('New Platform User');
      expect(el.querySelector('.modal__body .first-field')).not.toBeNull();
      expect(el.querySelector('.modal__footer .save')).not.toBeNull();
    });

    it('a confirmation can be an alertdialog', () => {
      setup({ dialogOpen: true, role: 'alertdialog' });
      expect(panel()!.getAttribute('role')).toBe('alertdialog');
    });

    it('Esc and a backdrop click ask the screen to close — they close nothing themselves', () => {
      const { host } = setup({ dialogOpen: true });
      escape();
      overlay.querySelector<HTMLElement>('.app-overlay-backdrop')!.click();
      expect(host.dismissed).toBe(2);
      expect(panel()).not.toBeNull();
    });

    it('closes when the screen removes it', () => {
      const { fixture, host } = setup({ dialogOpen: true });
      host.dialogOpen = false;
      fixture.detectChanges();
      expect(panel()).toBeNull();
      expect(host.dismissed).toBe(0); // the screen closed it; nothing to tell it
    });
  });

  describe('sheet', () => {
    it('opens labelled, with its title slot and body', () => {
      setup({ sheetOpen: true });
      const el = panel()!;
      expect(el.getAttribute('aria-label')).toBe('Audit record');
      expect(el.getAttribute('aria-modal')).toBe('true');
      expect(el.querySelector('.app-sheet__title .badge')?.textContent).toBe('LOAN');
      expect(el.querySelector('.app-sheet__body .sheet-body')).not.toBeNull();
      expect(overlay.querySelector('.app-overlay-backdrop--light')).not.toBeNull();
    });

    it('the close button and Esc ask the screen to close', () => {
      const { host } = setup({ sheetOpen: true });
      overlay.querySelector<HTMLButtonElement>('.app-sheet__close')!.click();
      escape();
      expect(host.dismissed).toBe(2);
    });
  });
});
