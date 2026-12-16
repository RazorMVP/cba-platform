import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

/**
 * Initials in a coloured circle (restyle 3a). Replaces the per-screen `AVATAR_COLORS` arrays,
 * which were hard-coded hex with white text (several below WCAG's 4.5:1, and blind to v2).
 *
 * The colour is one of six token backgrounds, each ≥ 5:1 against white text in v1 and v2, picked
 * from `seed` — pass a stable id so a person keeps their colour across pages and visits. The
 * avatar is decorative (`aria-hidden`): put the name next to it.
 *
 *   <app-avatar [initials]="initials(c)" [seed]="c.id" />
 *
 * `size="sm"` (24 px) is for grid cells, whose rows are short in the dense v2 look; `size="lg"`
 * (72 px) for a profile header.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-avatar',
  standalone: true,
  template: '{{ initials() }}',
  styleUrl: './avatar.scss',
  host: {
    'aria-hidden': 'true',
    '[class]': '"app-avatar app-avatar--" + tone() + (size() === "md" ? "" : " app-avatar--" + size())',
  },
})
export class AvatarComponent {
  readonly initials = input.required<string>();
  /** Anything stable for the person (an id); the same seed always gives the same colour. */
  readonly seed = input<string | number>('');
  /** md 34 px (default); sm 24 px, for grid cells; lg 72 px, for a profile header. */
  readonly size = input<'sm' | 'md' | 'lg'>('md');

  readonly tone = computed(() => avatarTone(this.seed()));
}

export const AVATAR_TONES = 6;

/** 0…5 from a seed: a number is used as is, a string is hashed (FNV-1a). */
export function avatarTone(seed: string | number): number {
  if (typeof seed === 'number') return Math.abs(Math.trunc(seed)) % AVATAR_TONES;
  let h = 0x811c9dc5;
  for (let i = 0; i < seed.length; i++) {
    h ^= seed.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  return (h >>> 0) % AVATAR_TONES;
}
