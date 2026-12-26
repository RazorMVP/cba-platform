import { expect, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

/**
 * C.1b (plan docs/plans/2026-12-19-c1-bank-currency-defaults.md) — new records are pre-filled in
 * the bank's own currency (`GET /configurations/functional-currency`), never a hard-coded USD.
 *
 * Added on the unchanged screens (commit A), where they pin what each form sends today: USD. The
 * conversion (commit B) changes only the expected currency, so the diff between the two shows the
 * behaviour change and nothing else.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const BANK_CURRENCY = 'NGN'; // fixture configurations/functional-currency.json — the demo bank is Nigerian

test.describe('new records start in the bank currency (C.1b)', () => {
  test('New Charge Definition posts the bank currency', async ({ page }, info) => {
    await openScreen(page, '/products/charges', theme(info));
    await page.getByRole('button', { name: /New Charge/ }).first().click();
    await page.getByPlaceholder('e.g. Loan Origination Fee').fill('Account maintenance');
    const dialog = page.locator('.modal');
    await dialog.locator('select').nth(0).selectOption('LOAN');
    await dialog.locator('select').nth(1).selectOption('DISBURSEMENT');
    await dialog.getByPlaceholder('0.00').fill('150');
    await expectRequest(
      page, 'POST', '/api/v1/charges',
      () => page.getByRole('button', { name: 'Create Charge' }).click(),
      { name: 'Account maintenance', currencyCode: BANK_CURRENCY, chargeAppliesTo: 'LOAN', amount: 150 },
    );
  });

  test('New Placement posts the bank currency', async ({ page }, info) => {
    await openScreen(page, '/treasury/placements', theme(info));
    await page.getByRole('button', { name: /New Placement/ }).first().click();
    await page.getByPlaceholder('e.g. TP-2026-001').fill('TP-2026-C1B');
    await page.getByPlaceholder('Counterparty bank name').fill('First Example Bank');
    const dialog = page.locator('.modal').last();
    // Restyle 3c-2b: Material fields and app-date-input (typed DD/MM/YYYY).
    await dialog.getByLabel('Principal').fill('1000000');
    await dialog.getByLabel('Annual rate %').fill('18.5');
    await dialog.getByLabel('Start date').fill('15/12/2026');
    await dialog.getByLabel('Maturity date').fill('15/03/2027');
    await expect(dialog.getByRole('button', { name: 'Create' })).toBeEnabled();
    await expectRequest(
      page, 'POST', '/api/v1/treasury/placements',
      () => dialog.getByRole('button', { name: 'Create' }).click(),
      { reference: 'TP-2026-C1B', principal: 1000000, currencyCode: BANK_CURRENCY },
    );
  });
});
