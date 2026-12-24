import { expect, type Page } from '@playwright/test';
import { mockApi, type MockApiLog } from './mock-api';

/** Fixtures are written for this instant; journal entries and trial balance derive their date range from "today". */
export const FIXED_NOW = new Date('2026-12-15T09:00:00+01:00');

/**
 * Waits until no animation is running. A dialog fades in over the page: an axe scan during the fade sees the page
 * behind through a half-transparent backdrop and reports its text as low contrast (a flaky finding, not a real one).
 * Scan after this. A screenshot needs no wait: Playwright finishes CSS animations before it takes one.
 */
export async function settleAnimations(page: Page): Promise<void> {
  await page.waitForFunction(() => document.getAnimations().every((a) => a.playState !== 'running'));
}

/**
 * Opens a screen with the backend mocked, the clock fixed and fonts loaded, then waits until
 * loading placeholders are gone, so a screenshot or axe scan sees the settled screen.
 * `theme` is the project's look (playwright.visual.config.ts metadata): v1 or v2.
 */
export async function openScreen(
  page: Page,
  path: string,
  theme: string = 'v1',
): Promise<MockApiLog> {
  const log = await mockApi(page);
  // Record Content-Security-Policy violations: the server sends the real vercel.json CSP, and
  // anything it blocks (an inline script, a style, a font) fails the screen.
  await page.addInitScript(() => {
    const seen: string[] = [];
    (window as unknown as { __cspViolations: string[] }).__cspViolations = seen;
    document.addEventListener('securitypolicyviolation', (e) =>
      seen.push(
        `${e.violatedDirective} blocked ${e.blockedURI || '(inline)'} at ${e.sourceFile || '?'}:${e.lineNumber}`,
      ),
    );
  });
  await page.clock.setFixedTime(FIXED_NOW);
  // v2 (restyle 1d) through the same switch a reviewer uses: ?theme=v2 (honoured because the
  // suite builds with environment.visual.ts; production ignores it).
  const url = theme === 'v1' ? path : `${path}${path.includes('?') ? '&' : '?'}theme=${theme}`;
  await page.goto(url, { waitUntil: 'networkidle' });
  const html = page.locator('html');
  if (theme === 'v1') {
    await expect(html, 'v1: no data-theme on <html>').not.toHaveAttribute('data-theme', /.+/);
  } else {
    await expect(html, `${theme}: data-theme on <html>`).toHaveAttribute('data-theme', theme);
  }
  // Load EVERY declared font face, not just the ones requested so far: Google Fonts declares
  // several Instrument Sans weights/unicode ranges that load on demand, and native <select>
  // text could trigger one after `fonts.ready` resolved — the capture then used the fallback
  // font (CI diffs on "All Types" / "USD ($)", terminal page height 1083 vs 1093 px).
  await page.evaluate(async () => {
    await Promise.all([...document.fonts].map((face) => face.load().catch(() => undefined)));
    await document.fonts.ready;
  });
  // The fonts come from Google over the network and a failed load is swallowed above, so a dropped connection used
  // to give a shot in the fallback font — icons spelled out as words — which `--update-snapshots` then wrote as the
  // baseline (deposit open items R). Stop here instead, naming the font. Not `document.fonts.check()`: it says true
  // when no face is declared at all, which is what a failed stylesheet load looks like.
  const missing = await page.evaluate(() =>
    ['Instrument Sans', 'Material Icons'].filter(
      (family) =>
        ![...document.fonts].some(
          (face) => face.family.replace(/["']/g, '') === family && face.status === 'loaded',
        ),
    ),
  );
  expect(
    missing,
    `fonts not loaded on ${path} (network?) — the shot would use the fallback font`,
  ).toEqual([]);
  // Skeleton loaders must settle; a screen stuck on skeletons fails here rather than as a
  // confusing pixel diff.
  await expect(page.locator('.skeleton, .skeleton-row, .spinner')).toHaveCount(0, {
    timeout: 10_000 * (process.env['VISUAL_EMULATED'] === '1' ? 6 : 1),
  });
  const csp = await page.evaluate(
    () => (window as unknown as { __cspViolations?: string[] }).__cspViolations ?? [],
  );
  expect(csp, `Content-Security-Policy violations on ${path}`).toEqual([]);
  return log;
}
