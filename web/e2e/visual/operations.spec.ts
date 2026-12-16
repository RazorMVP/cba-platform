import { expect, Page, test } from '@playwright/test';
import { FIXED_NOW, openScreen } from './screen';

/**
 * Restyle wave 3a (plan docs/plans/2026-12-16-restyle-phase-3-screens.md) — what the converted
 * operations screens do, in the shipped build and both looks. Screenshots (visual.spec.ts) cover
 * how they look.
 *
 * Customers list (3a-1): the grid is labelled; search and the KYC tabs go to the server as
 * `search` / `kycStatus` on page 0; Enter on a row opens that customer.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

function nextCustomers(page: Page) {
  return page.waitForRequest((r) => r.method() === 'GET' && new URL(r.url()).pathname === '/api/v1/customers');
}

test.describe('customers list (3a-1)', () => {
  test('the grid is labelled and shows the first page', async ({ page }, info) => {
    await openScreen(page, '/operations/customers', theme(info));
    const grid = page.getByRole('grid', { name: 'Customers' });
    await expect(grid).toBeVisible();
    await expect(grid).toContainText('Adaeze Okonkwo');
  });

  test('a search goes to the server, from page 0', async ({ page }, info) => {
    await openScreen(page, '/operations/customers', theme(info));
    const request = nextCustomers(page);
    // exact: the top bar's own field is named "Search customers, accounts, loans…".
    await page.getByRole('textbox', { name: 'Search customers', exact: true }).fill('okonkwo');
    // The suite freezes Date.now() (setFixedTime), and RxJS debounceTime measures the quiet
    // period with it: move the frozen clock past the 300 ms so the search goes out.
    await page.clock.setFixedTime(new Date(FIXED_NOW.getTime() + 1_000));
    const params = new URL((await request).url()).searchParams;
    expect(params.get('search')).toBe('okonkwo');
    expect(params.get('page')).toBe('0');
  });

  test('a KYC tab filters on the server and says it is on', async ({ page }, info) => {
    await openScreen(page, '/operations/customers', theme(info));
    const tab = page.getByRole('group', { name: 'KYC status' }).getByRole('button', { name: 'Pending KYC' });
    const request = nextCustomers(page);
    await tab.click();
    expect(new URL((await request).url()).searchParams.get('kycStatus')).toBe('PENDING_KYC');
    await expect(tab).toHaveAttribute('aria-pressed', 'true');
  });

  test('Enter on a row opens that customer', async ({ page }, info) => {
    await openScreen(page, '/operations/customers', theme(info));
    await page.locator('[row-index="0"] [role="gridcell"]').first().focus();
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(/\/operations\/customers\/c1000000-0000-4000-8000-000000000001$/);
  });
});
