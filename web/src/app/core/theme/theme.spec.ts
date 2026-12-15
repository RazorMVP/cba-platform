import { applyTheme, resolveTheme, THEME_STORAGE_KEY, type ThemeSettings } from './theme';

function memoryStorage(initial: Record<string, string> = {}) {
  const data = new Map(Object.entries(initial));
  return {
    getItem: (k: string) => data.get(k) ?? null,
    setItem: (k: string, v: string) => void data.set(k, v),
    data,
  };
}

const production: ThemeSettings = { theme: 'v1', themeSwitch: false };
const preview: ThemeSettings = { theme: 'v2', themeSwitch: true };
const development: ThemeSettings = { theme: 'v1', themeSwitch: true };

describe('resolveTheme', () => {
  it('production ignores ?theme= and any stored choice (decision D3a)', () => {
    const storage = memoryStorage({ [THEME_STORAGE_KEY]: 'v2' });
    expect(resolveTheme(production, '?theme=v2', storage)).toBe('v1');
    expect(storage.data.get(THEME_STORAGE_KEY)).toBe('v2'); // not written either
  });

  it('uses the build default when nothing is requested', () => {
    expect(resolveTheme(preview, '', memoryStorage())).toBe('v2');
    expect(resolveTheme(development, '', memoryStorage())).toBe('v1');
  });

  it('?theme= overrides the default outside production and is remembered for the tab', () => {
    const storage = memoryStorage();
    expect(resolveTheme(development, '?theme=v2', storage)).toBe('v2');
    expect(storage.data.get(THEME_STORAGE_KEY)).toBe('v2');
    expect(resolveTheme(development, '', storage)).toBe('v2');
    expect(resolveTheme(preview, '?foo=1&theme=v1', storage)).toBe('v1');
  });

  it('ignores unknown values', () => {
    expect(resolveTheme(development, '?theme=dark', memoryStorage({ [THEME_STORAGE_KEY]: 'x' }))).toBe('v1');
    expect(resolveTheme({ theme: 'nonsense', themeSwitch: false }, '', null)).toBe('v1');
  });

  it('works without storage, or when storage throws', () => {
    const broken = {
      getItem: () => { throw new Error('denied'); },
      setItem: () => { throw new Error('denied'); },
    };
    expect(resolveTheme(development, '?theme=v2', broken)).toBe('v2');
    expect(resolveTheme(preview, '', broken)).toBe('v2');
    expect(resolveTheme(development, '', null)).toBe('v1');
  });
});

describe('applyTheme', () => {
  afterEach(() => delete document.documentElement.dataset['theme']);

  it('puts data-theme="v2" on <html> for v2', () => {
    expect(applyTheme(preview, document, memoryStorage())).toBe('v2');
    expect(document.documentElement.getAttribute('data-theme')).toBe('v2');
  });

  it('removes ?theme= from the address bar and keeps other parameters (switch on only)', () => {
    window.history.replaceState(null, '', '/cards?status=ACTIVE&theme=v2#top');
    applyTheme(development, document, memoryStorage());
    expect(`${location.pathname}${location.search}${location.hash}`).toBe('/cards?status=ACTIVE#top');
    expect(document.documentElement.getAttribute('data-theme')).toBe('v2');

    window.history.replaceState(null, '', '/cards?theme=v2');
    applyTheme(production, document, memoryStorage());
    expect(location.search).toBe('?theme=v2'); // production doesn't read it, so leaves it alone
    window.history.replaceState(null, '', '/');
  });

  it('leaves <html> without data-theme for v1', () => {
    document.documentElement.dataset['theme'] = 'v2';
    expect(applyTheme(production, document, memoryStorage())).toBe('v1');
    expect(document.documentElement.hasAttribute('data-theme')).toBe(false);
  });
});
