import { TestBed } from '@angular/core/testing';
import { AVATAR_TONES, AvatarComponent, avatarTone } from './avatar';

describe('avatarTone', () => {
  it('maps a number straight onto the six tones', () => {
    expect(avatarTone(0)).toBe(0);
    expect(avatarTone(7)).toBe(1);
    expect(avatarTone(-2)).toBe(2);
  });

  it('gives a string the same tone every time, within range', () => {
    const id = 'c1000000-0000-4000-8000-000000000001';
    expect(avatarTone(id)).toBe(avatarTone(id));
    for (const s of ['', 'a', 'b', id, 'Adaeze Okafor']) {
      const t = avatarTone(s);
      expect(t).toBeGreaterThanOrEqual(0);
      expect(t).toBeLessThan(AVATAR_TONES);
    }
  });

  it('spreads different ids over several tones', () => {
    const tones = new Set(Array.from({ length: 30 }, (_, i) => avatarTone(`customer-${i}`)));
    expect(tones.size).toBeGreaterThan(3);
  });
});

describe('AvatarComponent', () => {
  it('shows the initials, is hidden from screen readers and carries its tone class', () => {
    const fixture = TestBed.createComponent(AvatarComponent);
    fixture.componentRef.setInput('initials', 'AO');
    fixture.componentRef.setInput('seed', 3);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent?.trim()).toBe('AO');
    expect(el.getAttribute('aria-hidden')).toBe('true');
    expect(el.classList).toContain('app-avatar');
    expect(el.classList).toContain('app-avatar--3');
    expect(el.classList).not.toContain('app-avatar--sm');
  });

  it('size="sm" adds the small class and keeps the tone', () => {
    const fixture = TestBed.createComponent(AvatarComponent);
    fixture.componentRef.setInput('initials', 'AO');
    fixture.componentRef.setInput('seed', 3);
    fixture.componentRef.setInput('size', 'sm');
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.classList).toContain('app-avatar--sm');
    expect(el.classList).toContain('app-avatar--3');
  });

  it('size="lg" adds the large class', () => {
    const fixture = TestBed.createComponent(AvatarComponent);
    fixture.componentRef.setInput('initials', 'AO');
    fixture.componentRef.setInput('size', 'lg');
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).classList).toContain('app-avatar--lg');
  });
});
