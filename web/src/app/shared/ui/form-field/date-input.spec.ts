import { ChangeDetectionStrategy, Component, ViewChild } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { FormsModule, NgModel } from '@angular/forms';
import { DateInputComponent } from './date-input';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  standalone: true,
  imports: [FormsModule, DateInputComponent],
  template: `<app-date-input label="From" [(ngModel)]="value" #field="ngModel" />`,
})
class HostComponent {
  value: string | null | undefined = undefined;
  @ViewChild('field') field!: NgModel;
  @ViewChild(DateInputComponent) input!: DateInputComponent;
}

describe('DateInputComponent', () => {
  async function setup(value?: string | null) {
    TestBed.configureTestingModule({ imports: [HostComponent] });
    const fixture = TestBed.createComponent(HostComponent);
    fixture.componentInstance.value = value;
    fixture.detectChanges();
    await fixture.whenStable(); // ngModel writes its value asynchronously
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const input = el.querySelector('input')!;
    const type = async (text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      input.dispatchEvent(new Event('blur'));
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
    };
    return { fixture, host: fixture.componentInstance, el, input, type };
  }

  it('is a labelled field showing a yyyy-MM-dd model as DD/MM/YYYY', async () => {
    const { el, input } = await setup('2026-12-15');
    expect(input.value).toBe('15/12/2026');
    const label = el.querySelector(`label[for="${input.id}"]`);
    expect(label?.textContent).toContain('From');
    expect(input.placeholder).toBe('DD/MM/YYYY');
  });

  it('typing DD/MM/YYYY binds yyyy-MM-dd — day first, no time-zone shift', async () => {
    const { host, type } = await setup();
    await type('03/04/2026');
    expect(host.value).toBe('2026-04-03');
    expect(host.field.valid).toBe(true);
  });

  it('anything else binds null, shows "Use DD/MM/YYYY" and is invalid', async () => {
    const { host, el, type } = await setup('2026-12-15');
    await type('12/15/2026'); // month first
    expect(host.value).toBeNull();
    expect(host.input.invalid).toBe(true);
    expect(host.field.errors).toEqual({ dateFormat: true });
    expect(el.querySelector('mat-error')?.textContent).toContain('Use DD/MM/YYYY');

    await type('15/12/2026');
    expect(host.value).toBe('2026-12-15');
    expect(host.field.valid).toBe(true);
    expect(el.querySelector('mat-error')).toBeNull();
  });

  it('emptying the field binds null and is valid', async () => {
    const { host, type } = await setup('2026-12-15');
    await type('');
    expect(host.value).toBeNull();
    expect(host.field.valid).toBe(true);
  });

  it('clearing the model empties the field and its error', async () => {
    const { fixture, host, input, type } = await setup();
    await type('nonsense');
    expect(host.input.invalid).toBe(true);
    host.value = undefined;
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(input.value).toBe('');
    expect(host.input.invalid).toBe(false);
  });
});
