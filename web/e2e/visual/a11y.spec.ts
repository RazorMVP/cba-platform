import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';
import { VISUAL_ROUTES } from './routes';
import { openScreen } from './screen';

/**
 * WCAG 2.2 AA scan (axe) of every covered screen. Violations that existed when the gate was
 * introduced are listed in a11y-known.json; only NEW violations fail. The known list must
 * shrink to zero by restyle phase 4 (docs/plans/2026-12-15-back-office-restyle.md).
 *
 * Regenerate the known list (only when a PR fixes violations, never to hide new ones):
 *   UPDATE_A11Y=1 npm run e2e:visual:docker
 */
const KNOWN_FILE = join(__dirname, 'a11y-known.json');
const TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];
const UPDATE = process.env.UPDATE_A11Y === '1';

type Known = Record<string, string[]>;
const known: Known = UPDATE ? {} : JSON.parse(readFileSync(KNOWN_FILE, 'utf8'));
const found: Known = {};

for (const route of VISUAL_ROUTES) {
  test(`no new accessibility violations: ${route.name}`, async ({ page }) => {
    await openScreen(page, route.path);
    const { violations } = await new AxeBuilder({ page }).withTags(TAGS).analyze();
    // One entry per rule + element, e.g. "color-contrast | .sidebar__item > span".
    const current = violations
      .flatMap((v) => v.nodes.map((n) => `${v.id} | ${n.target.join(' ')}`))
      .sort();
    found[route.name] = [...new Set(current)];
    if (!UPDATE) {
      const allowed = new Set(known[route.name] ?? []);
      const added = found[route.name].filter((entry) => !allowed.has(entry));
      expect(added, `new WCAG 2.2 AA violations on ${route.path}`).toEqual([]);
    }
  });
}

test.afterAll(() => {
  if (UPDATE) {
    const sorted = Object.fromEntries(Object.entries(found).sort(([a], [b]) => a.localeCompare(b)));
    writeFileSync(KNOWN_FILE, JSON.stringify(sorted, null, 2) + '\n');
  }
});
