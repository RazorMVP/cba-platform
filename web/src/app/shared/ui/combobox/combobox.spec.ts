import { ChangeDetectionStrategy, Component, ViewChild } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';
import { OverlayContainer } from '@angular/cdk/overlay';
import { ComboboxComponent } from './combobox';
import { ComboOption } from './combo-option';

const GL: ComboOption[] = [
  { value: 'a', code: '1000', label: 'Cash at Teller' },
  { value: 'b', code: '1100', label: 'Loan Portfolio' },
  { value: 'c', code: '1105', label: 'Loan Loss Allowance' },
];

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  standalone: true,
  imports: [FormsModule, ComboboxComponent],
  template: `<app-combobox label="Debit Account" required [options]="options" [(ngModel)]="value" />`,
})
class HostComponent {
  options: ComboOption[] = GL;
  value: string | null = null;
  @ViewChild(ComboboxComponent) combo!: ComboboxComponent;
}

describe('ComboboxComponent', () => {
  async function setup(value: string | null = null, initial = GL) {
    TestBed.configureTestingModule({ imports: [HostComponent] });
    const fixture = TestBed.createComponent(HostComponent);
    fixture.componentInstance.value = value;
    fixture.componentInstance.options = initial;
    fixture.detectChanges();
    await fixture.whenStable(); // ngModel writes its value asynchronously
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const input = el.querySelector('input')!;
    const overlay = TestBed.inject(OverlayContainer).getContainerElement();
    const settle = async () => {
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
    };
    const type = async (text: string) => {
      input.focus();
      input.value = text;
      input.dispatchEvent(new Event('input'));
      await settle();
    };
    const options = () =>
      Array.from(overlay.querySelectorAll<HTMLElement>('mat-option')).map(o => o.textContent!.replace(/\s+/g, ' ').trim());
    return { fixture, host: fixture.componentInstance, el, input, overlay, type, options, settle };
  }

  it('is a labelled, required combobox showing the bound option as "code — name"', async () => {
    const { el, input } = await setup('b');
    expect(input.getAttribute('role')).toBe('combobox');
    expect(input.required).toBe(true);
    expect(el.querySelector(`label[for="${input.id}"]`)?.textContent).toContain('Debit Account');
    expect(input.value).toBe('1100 — Loan Portfolio');
  });

  it('typing filters the list by code or name', async () => {
    const { type, options } = await setup();
    await type('loan');
    expect(options()).toEqual(['1100 Loan Portfolio', '1105 Loan Loss Allowance']);
    await type('1000');
    expect(options()).toEqual(['1000 Cash at Teller']);
  });

  it('picking an option binds its value; text that is not a pick binds null', async () => {
    const { host, type, overlay, settle } = await setup();
    await type('allow');
    overlay.querySelector<HTMLElement>('mat-option')!.click();
    await settle();
    expect(host.value).toBe('c');

    await type('Loan Loss Allowanc'); // edited after picking: no longer a choice
    expect(host.value).toBeNull();

    await type('1105 — Loan Loss Allowance'); // typed back exactly: still the pick
    expect(host.value).toBe('c');
  });

  it('nothing matching shows the no-match line, which cannot be picked', async () => {
    const { type, overlay } = await setup();
    await type('zzz');
    const only = overlay.querySelectorAll('mat-option');
    expect(only).toHaveLength(1);
    expect(only[0].textContent).toContain('No matches');
    expect(only[0].getAttribute('aria-disabled')).toBe('true');
  });

  it('a value written before its options load is shown once they arrive', async () => {
    const { fixture, host, input } = await setup('a', []);
    expect(input.value).toBe('');
    host.options = GL;
    fixture.detectChanges();
    await fixture.whenStable(); // the autocomplete writes its text in a microtask
    expect(input.value).toBe('1000 — Cash at Teller');
    expect(host.value).toBe('a'); // showing it isn't a change
  });

  it('the form clearing the value clears the text', async () => {
    const { fixture, host, input } = await setup('b');
    host.value = null;
    fixture.detectChanges();
    await fixture.whenStable();
    expect(input.value).toBe('');
  });

  describe('serverSearch', () => {
    @Component({
      changeDetection: ChangeDetectionStrategy.Eager,
      standalone: true,
      imports: [FormsModule, ComboboxComponent],
      template: `<app-combobox label="Customer" serverSearch noMatchText="No matching customer" [options]="options"
                               (searchText)="typed.push($event)" [(ngModel)]="value" />`,
    })
    class ServerHost {
      options: ComboOption[] = [];
      value: string | null = null;
      typed: string[] = [];
    }

    async function serverSetup() {
      TestBed.configureTestingModule({ imports: [ServerHost] });
      const fixture = TestBed.createComponent(ServerHost);
      fixture.detectChanges();
      await fixture.whenStable();
      const input = (fixture.nativeElement as HTMLElement).querySelector('input')!;
      const overlay = TestBed.inject(OverlayContainer).getContainerElement();
      const settle = async () => { fixture.detectChanges(); await fixture.whenStable(); fixture.detectChanges(); };
      const options = () =>
        Array.from(overlay.querySelectorAll<HTMLElement>('mat-option')).map(o => o.textContent!.replace(/\s+/g, ' ').trim());
      return { fixture, host: fixture.componentInstance, input, settle, options };
    }

    it('sends what is typed and shows the answer as given, without filtering it again', async () => {
      const { fixture, host, input, settle, options } = await serverSetup();
      input.focus();
      input.value = 'adebayo';
      input.dispatchEvent(new Event('input'));
      await settle();
      expect(host.typed).toEqual(['adebayo']);
      expect(options()).toEqual(['No matching customer']); // nothing back yet

      // The server matched an accented name the browser filter would not.
      host.options = [{ value: 'c1', code: 'CUST-000101', label: 'Adébáyọ̀ Okafor' }];
      await settle();
      expect(options()).toEqual(['CUST-000101 Adébáyọ̀ Okafor']);
      expect(host.value).toBeNull(); // typing never sets a value
      fixture.destroy();
    });

    it('shows no "no match" line before anything is typed', async () => {
      const { input, settle, options } = await serverSetup();
      input.focus();
      input.dispatchEvent(new Event('focusin'));
      await settle();
      expect(options()).toEqual([]);
    });
  });
});
