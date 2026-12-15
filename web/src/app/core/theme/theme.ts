import { environment } from '../../../environments/environment';

/**
 * Back-office look (restyle plan, docs/plans/2026-12-15-back-office-restyle.md).
 * v1 = today's look, v2 = the restyle. The styles live in src/styles.scss: v2 is the same
 * --cba-* variables with other values, under html[data-theme="v2"].
 *
 * Who sees v2 before the cut-over (decision D3a): preview builds by default (environment.theme),
 * and anyone outside production who opens a URL with ?theme=v2. Production builds have
 * themeSwitch false, so the URL and stored choices are ignored there — a teller never sees
 * two looks in one shift.
 */
export type Theme = 'v1' | 'v2';

export interface ThemeSettings {
  /** The build's default look. */
  theme: string;
  /** Whether ?theme=v1|v2 (and the choice remembered for the tab) may override it. */
  themeSwitch: boolean;
}

/** Remembered per tab, so the look survives a reload after the router drops ?theme=. */
export const THEME_STORAGE_KEY = 'cba.theme';

const asTheme = (value: string | null | undefined): Theme | null =>
  value === 'v1' || value === 'v2' ? value : null;

export function resolveTheme(
  settings: ThemeSettings,
  search: string,
  storage: Pick<Storage, 'getItem' | 'setItem'> | null,
): Theme {
  const buildDefault = asTheme(settings.theme) ?? 'v1';
  if (!settings.themeSwitch) return buildDefault;

  const requested = asTheme(new URLSearchParams(search).get('theme'));
  if (requested) {
    try {
      storage?.setItem(THEME_STORAGE_KEY, requested);
    } catch {
      // storage can be unavailable (privacy mode); the URL choice still applies to this page
    }
    return requested;
  }
  try {
    return asTheme(storage?.getItem(THEME_STORAGE_KEY)) ?? buildDefault;
  } catch {
    return buildDefault;
  }
}

/** Sets data-theme on <html> before the app renders (called from main.ts). */
export function applyTheme(
  settings: ThemeSettings = environment,
  doc: Document = document,
  storage: Pick<Storage, 'getItem' | 'setItem'> | null = safeSessionStorage(),
): Theme {
  const theme = resolveTheme(settings, doc.location?.search ?? '', storage);
  if (settings.themeSwitch) dropThemeParam(doc);
  if (theme === 'v2') {
    doc.documentElement.dataset['theme'] = 'v2';
  } else {
    delete doc.documentElement.dataset['theme'];
  }
  return theme;
}

/**
 * Removes ?theme= from the address bar once it's been read (the choice is remembered for the tab).
 * Left in, it breaks links that match the URL exactly — the sidebar's Dashboard item
 * (routerLinkActiveOptions exact: true compares query params too) showed as not active.
 */
function dropThemeParam(doc: Document): void {
  const location = doc.location;
  const history = doc.defaultView?.history;
  if (!location || !history) return;
  const params = new URLSearchParams(location.search);
  if (!params.has('theme')) return;
  params.delete('theme');
  const query = params.toString();
  history.replaceState(history.state, '', `${location.pathname}${query ? `?${query}` : ''}${location.hash}`);
}

function safeSessionStorage(): Storage | null {
  try {
    return window.sessionStorage;
  } catch {
    return null;
  }
}
