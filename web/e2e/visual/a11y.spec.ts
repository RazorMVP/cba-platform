import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';
import { VISUAL_ROUTES } from './routes';
import { openScreen } from './screen';

/**
 * WCAG 2.2 AA scan (axe) of every covered screen, in each look. Violations that existed when the
 * gate was introduced are listed in a11y-known.json (v1) and a11y-known-v2.json (v2, restyle 1d);
 * only NEW violations fail. The known list must
 * shrink to zero by restyle phase 4 (docs/plans/2026-12-15-back-office-restyle.md).
 *
 * Regenerate the known list (only when a PR fixes violations, never to hide new ones):
 *   UPDATE_A11Y=1 npm run e2e:visual:docker
 */
// One known list per look (restyle 1d): v1 keeps the list phase 0 introduced; v2 has its own.
const knownFile = (theme: string) =>
  join(__dirname, theme === 'v1' ? 'a11y-known.json' : `a11y-known-${theme}.json`);
const TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];
const UPDATE = process.env.UPDATE_A11Y === '1';

type Known = Record<string, string[]>;
const knownByTheme = new Map<string, Known>();
const known = (theme: string): Known => {
  if (!knownByTheme.has(theme))
    knownByTheme.set(theme, JSON.parse(readFileSync(knownFile(theme), 'utf8')));
  return knownByTheme.get(theme)!;
};
// Per theme, in case one worker ever runs both projects.
const found = new Map<string, Known>();

/**
 * A Material Icons glyph ("search", "trending_up", …) is an icon, not text: WCAG 1.4.3 text contrast doesn't
 * apply to it (icons fall under 1.4.11 non-text contrast, which axe doesn't test). axe skips such glyphs itself
 * by rendering the ligature to a canvas — a check Chromium 160 (Playwright 1.66; 1.64 ships 156) defeats on some screens, so the
 * same icons came back as "color-contrast" text findings though they render identically. Skip them explicitly,
 * by the element's own class, and only for color-contrast: every other rule still sees the icon.
 */
/**
 * AG Grid numbers its cell components (`div[comp-id="75"]`) in creation order, which is not the same from run to
 * run: the same badge in the same row came back as comp-id 75 in one CI run and 82 in another, and failed as "new".
 * Entries are compared — and stored — without the number; the element is still identified by the rest of the path.
 */
const stable = (entry: string): string => entry.replace(/\[comp-id="\d+"\]/g, '[comp-id]');

const isIconGlyphContrast = (rule: string, html: string): boolean =>
  rule === 'color-contrast' && /^<[a-z]+\b[^>]*\bclass="[^"]*\bmaterial-icons\b/i.test(html);

for (const route of VISUAL_ROUTES) {
  test(`no new accessibility violations: ${route.name}`, async ({ page }, testInfo) => {
    const theme = String(testInfo.project.metadata['theme'] ?? 'v1');
    await openScreen(page, route.path, theme);
    const { violations } = await new AxeBuilder({ page }).withTags(TAGS).analyze();
    // One entry per rule + element, e.g. "color-contrast | .sidebar__item > span".
    const current = violations
      .flatMap((v) =>
        v.nodes
          .filter((n) => !isIconGlyphContrast(v.id, n.html))
          .map((n) => stable(`${v.id} | ${n.target.join(' ')}`)),
      )
      .sort();
    if (!found.has(theme)) found.set(theme, {});
    const foundHere = found.get(theme)!;
    foundHere[route.name] = [...new Set(current)];
    if (!UPDATE) {
      const allowed = new Set((known(theme)[route.name] ?? []).map(stable));
      const added = foundHere[route.name].filter((entry) => !allowed.has(entry));
      expect(added, `new WCAG 2.2 AA violations on ${route.path}`).toEqual([]);
    }
  });
}

test.afterAll(() => {
  if (UPDATE) {
    for (const [theme, entries] of found) {
      // Merge: a run filtered with -g (one screen) must not drop the other screens' entries.
      const merged = { ...known(theme), ...entries };
      const sorted = Object.fromEntries(
        Object.entries(merged).sort(([a], [b]) => a.localeCompare(b)),
      );
      writeFileSync(knownFile(theme), JSON.stringify(sorted, null, 2) + '\n');
    }
  }
});
