import { expect, Page, test } from '@playwright/test';
import { openScreen } from './screen';

/**
 * Behaviour of the restyle phase 2 building blocks on their pilot screens, in the shipped build
 * (both looks). Screenshots cover how they look; this covers what a keyboard or a click does
 * and what reaches the API.
 *
 * Grid (2a) — Audit Log: Enter or a click on a row opens its details; Next and a header sort
 * go back to the server with the right Spring `page` / `sort` parameters.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

function nextAuditRequest(page: Page) {
  return page.waitForRequest(r => r.method() === 'GET' && new URL(r.url()).pathname === '/api/v1/audits');
}

test.describe('data grid — Audit Log', () => {
  test('is labelled for screen readers', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await expect(page.getByRole('grid', { name: 'Audit records' })).toBeVisible();
  });

  test('Enter on a focused row opens its details', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    const firstCell = page.locator('[row-index="0"] [role="gridcell"]').first();
    await firstCell.focus();
    await expect(page.locator('.detail-panel')).toHaveCount(0);
    await page.keyboard.press('Enter');
    await expect(page.locator('.detail-panel')).toBeVisible();
    await expect(page.locator('.detail-panel')).toContainText('a0d00000-0000-4000-8000-000000000001');
  });

  test('a click on a row opens its details and highlights the row', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.locator('[row-index="1"]').first().click();
    await expect(page.locator('.detail-panel')).toBeVisible();
    await expect(page.locator('[row-index="1"].cba-row--active').first()).toBeVisible();
  });

  test('Next asks the server for page 1, newest first', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    const request = nextAuditRequest(page);
    await page.getByRole('button', { name: 'Next' }).click();
    const params = new URL((await request).url()).searchParams;
    expect(params.get('page')).toBe('1');
    expect(params.get('sort')).toBe('changedAt,desc');
  });

  test('sorting Timestamp asks the server for oldest first, back at page 0', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    const request = nextAuditRequest(page);
    await page.getByRole('columnheader', { name: /Timestamp/ }).click();
    const params = new URL((await request).url()).searchParams;
    expect(params.get('sort')).toBe('changedAt,asc');
    expect(params.get('page')).toBe('0');
  });
});
