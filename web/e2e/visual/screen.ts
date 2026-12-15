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
  await page.clock.setFixedTime(FIXED_NOW);
  await page.goto(path, { waitUntil: 'networkidle' });
  await page.evaluate(() => document.fonts.ready);
  // Skeleton loaders must settle; a screen stuck on skeletons fails here rather than as a
  // confusing pixel diff.
  await expect(page.locator('.skeleton, .skeleton-row, .spinner')).toHaveCount(0, {
    timeout: 10_000,
  });
  return log;
}
