import { expect, Page, test } from '@playwright/test';
import { openScreen } from './screen';

/**
 * Behaviour of the restyle phase 2 building blocks on their pilot screens, in the shipped build
 * (both looks). Screenshots cover how they look; this covers what a keyboard or a click does
 * and what reaches the API.
 *
 * Grid (2a) — Audit Log: Enter or a click on a row opens its details; Next and a header sort
 * go back to the server with the right Spring `page` / `sort` parameters.
 * Sheet + dialog (2b) — Audit Log details in a side sheet, Users "New User" in a dialog: Esc
 * closes, focus stays inside while open and goes back to what opened it. Screenshots of both
 * open (the screen screenshots in visual.spec.ts show them closed).
 * Form fields (2c) — Audit Log filters: labelled Material fields; dates typed DD/MM/YYYY go to
 * the API as yyyy-MM-dd, anything else is refused before a request is made.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const sheet = (page: Page) => page.getByRole('dialog', { name: 'Audit record' });

/** Whether keyboard focus is inside the given element. */
function focusInside(page: Page, selector: string) {
  return page.evaluate(
    (sel) => !!document.querySelector(sel)?.contains(document.activeElement),
    selector,
  );
}

function nextAuditRequest(page: Page, path = '/api/v1/audits') {
  return page.waitForRequest((r) => r.method() === 'GET' && new URL(r.url()).pathname === path);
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
    await expect(sheet(page)).toHaveCount(0);
    await page.keyboard.press('Enter');
    await expect(sheet(page)).toBeVisible();
    await expect(sheet(page)).toContainText('a0d00000-0000-4000-8000-000000000001');
  });

  test('a click on a row opens its details and highlights the row', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.locator('[row-index="1"]').first().click();
    await expect(sheet(page)).toBeVisible();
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

  test('sorting Timestamp asks the server for oldest first, back at page 0', async ({
    page,
  }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    const request = nextAuditRequest(page);
    await page.getByRole('columnheader', { name: /Timestamp/ }).click();
    const params = new URL((await request).url()).searchParams;
    expect(params.get('sort')).toBe('changedAt,asc');
    expect(params.get('page')).toBe('0');
  });
});

test.describe('side sheet — Audit Log details', () => {
  test('Esc closes it and focus goes back to the row that opened it', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    const firstCell = page.locator('[row-index="0"] [role="gridcell"]').first();
    await firstCell.focus();
    await page.keyboard.press('Enter');
    await expect(sheet(page)).toBeVisible();
    expect(await focusInside(page, '.cdk-dialog-container')).toBe(true);

    await page.keyboard.press('Escape');
    await expect(sheet(page)).toHaveCount(0);
    await expect(firstCell).toBeFocused();
  });

  test('looks right open', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.locator('[row-index="0"]').first().click();
    await expect(sheet(page)).toBeVisible();
    await expect(page).toHaveScreenshot('admin-audit-log-sheet.png');
  });
});

test.describe('dialog — Users "New User"', () => {
  const dialog = (page: Page) => page.getByRole('dialog', { name: 'New Platform User' });

  test('keeps focus inside, Esc closes it, focus goes back to the button', async ({
    page,
  }, info) => {
    await openScreen(page, '/admin/users', theme(info));
    const opener = page.getByRole('button', { name: /New User/ });
    await opener.click();
    await expect(dialog(page)).toBeVisible();
    await expect(dialog(page).getByPlaceholder('First name')).toBeFocused();

    // Shift+Tab from the first field wraps to the last button, Tab wraps back: never the page.
    await page.keyboard.press('Shift+Tab');
    await expect(dialog(page).getByRole('button', { name: /Create User/ })).toBeFocused();
    await page.keyboard.press('Tab');
    await expect(dialog(page).getByPlaceholder('First name')).toBeFocused();

    await page.keyboard.press('Escape');
    await expect(dialog(page)).toHaveCount(0);
    await expect(opener).toBeFocused();
  });

  test('looks right open', async ({ page }, info) => {
    await openScreen(page, '/admin/users', theme(info));
    await page.getByRole('button', { name: /New User/ }).click();
    await expect(dialog(page)).toBeVisible();
    await expect(page).toHaveScreenshot('admin-users-create-dialog.png');
  });
});

test.describe('form fields — Audit Log filters', () => {
  test('a date typed DD/MM/YYYY is sent as yyyy-MM-dd, day first', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.getByRole('textbox', { name: 'From', exact: true }).fill('03/12/2026');
    await page.getByRole('textbox', { name: 'To', exact: true }).fill('15/12/2026');
    const request = nextAuditRequest(page, '/api/v1/audits/search');
    await page.getByRole('button', { name: 'Apply' }).click();
    const params = new URL((await request).url()).searchParams;
    expect(params.get('from')).toBe('2026-12-03');
    expect(params.get('to')).toBe('2026-12-15');
  });

  test('a date in any other form is refused before anything is sent', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.getByRole('textbox', { name: 'From', exact: true }).fill('12/15/2026'); // month first
    await page.getByRole('textbox', { name: 'From', exact: true }).blur();
    await expect(page.getByText('Use DD/MM/YYYY')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Apply' })).toBeDisabled();
    await page.getByRole('textbox', { name: 'From', exact: true }).fill('15/12/2026');
    await expect(page.getByText('Use DD/MM/YYYY')).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Apply' })).toBeEnabled();
  });

  test('the calendar starts weeks on Monday and fills in DD/MM/YYYY', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.getByRole('button', { name: 'Open calendar' }).first().click();
    const calendar = page.locator('mat-calendar');
    await expect(calendar.locator('th').first()).toContainText('Monday');
    await calendar.getByRole('button', { name: /^1 December 2026$/ }).click();
    await expect(page.getByRole('textbox', { name: 'From', exact: true })).toHaveValue('01/12/2026');
  });

  test('the entity type select is labelled and its choice goes to the server', async ({
    page,
  }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.getByRole('combobox', { name: 'Entity Type' }).click();
    await page.getByRole('option', { name: 'LOAN', exact: true }).click();
    const request = nextAuditRequest(page, '/api/v1/audits/search');
    await page.getByRole('button', { name: 'Apply' }).click();
    expect(new URL((await request).url()).searchParams.get('entityType')).toBe('LOAN');
  });

  test('a failed load shows the error, not an empty grid', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    // Registered after the fixture mock, so it wins: the next audit request fails.
    await page.route('**/api/v1/audits**', (route) => route.fulfill({ status: 500, body: '{}' }));
    await page.getByRole('button', { name: 'Apply' }).click();
    await expect(page.getByText('Failed to load audit logs.')).toBeVisible();
    await expect(page.getByRole('grid', { name: 'Audit records' })).toBeHidden();
  });
});
