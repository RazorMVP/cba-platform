import { expect, type Page } from '@playwright/test';
import { mockApi, type MockApiLog } from './mock-api';

/** Fixtures are written for this instant; journal entries and trial balance derive their date range from "today". */
export const FIXED_NOW = new Date('2026-12-15T09:00:00+01:00');

/**
 * Opens a screen with the backend mocked, the clock fixed and fonts loaded, then waits until
 * loading placeholders are gone, so a screenshot or axe scan sees the settled screen.
 */
export async function openScreen(page: Page, path: string): Promise<MockApiLog> {
  const log = await mockApi(page);
  // Record Content-Security-Policy violations: the server sends the real vercel.json CSP, and
  // anything it blocks (an inline script, a style, a font) fails the screen.
  await page.addInitScript(() => {
    const seen: string[] = [];
    (window as unknown as { __cspViolations: string[] }).__cspViolations = seen;
    document.addEventListener('securitypolicyviolation', (e) =>
      seen.push(`${e.violatedDirective} blocked ${e.blockedURI || '(inline)'} at ${e.sourceFile || '?'}:${e.lineNumber}`));
  });
  await page.clock.setFixedTime(FIXED_NOW);
  await page.goto(path, { waitUntil: 'networkidle' });
  // Load EVERY declared font face, not just the ones requested so far: Google Fonts declares
  // several Instrument Sans weights/unicode ranges that load on demand, and native <select>
  // text could trigger one after `fonts.ready` resolved — the capture then used the fallback
  // font (CI diffs on "All Types" / "USD ($)", terminal page height 1083 vs 1093 px).
  await page.evaluate(async () => {
    await Promise.all([...document.fonts].map((face) => face.load().catch(() => undefined)));
    await document.fonts.ready;
  });
  // Skeleton loaders must settle; a screen stuck on skeletons fails here rather than as a
  // confusing pixel diff.
  await expect(page.locator('.skeleton, .skeleton-row, .spinner')).toHaveCount(0, {
    timeout: 10_000 * (process.env["VISUAL_EMULATED"] === "1" ? 6 : 1),
  });
  const csp = await page.evaluate(() => (window as unknown as { __cspViolations?: string[] }).__cspViolations ?? []);
  expect(csp, `Content-Security-Policy violations on ${path}`).toEqual([]);
  return log;
}
