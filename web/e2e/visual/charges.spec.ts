import { test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

/**
 * L.4b — the Charges form and loan-fee caps. Added on the unchanged screen (commit A): they pin, byte for byte, what
 * New Charge and Edit send today. L.4b adds "Regulated as"; a charge left on its default must send exactly the same.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const INSURANCE = 'c4000000-0000-4000-8000-000000000003'; // Loan Insurance Premium, 0.25 % instalment fee, untagged

test.describe('charges form (L.4b)', () => {
  test('New Charge Definition sends the same body when left on its default', async ({ page }, info) => {
    await openScreen(page, '/products/charges', theme(info));
    await page.getByRole('button', { name: /New Charge/ }).first().click();
    await page.getByPlaceholder('e.g. Loan Origination Fee').fill('Arrangement fee');
    const dialog = page.locator('.modal');
    await dialog.locator('select').nth(0).selectOption('LOAN');
    await dialog.locator('select').nth(1).selectOption('DISBURSEMENT');
    await dialog.locator('select').nth(2).selectOption('PERCENT_OF_AMOUNT');
    await dialog.getByPlaceholder('0.00').fill('1');
    await expectRequest(
      page, 'POST', '/api/v1/charges',
      () => page.getByRole('button', { name: 'Create Charge' }).click(),
      {
        name: 'Arrangement fee',
        currencyCode: 'NGN',
        chargeAppliesTo: 'LOAN',
        chargeTimeType: 'DISBURSEMENT',
        chargeCalculation: 'PERCENT_OF_AMOUNT',
        amount: 1,
        penalty: false,
        active: true,
      },
      { exact: true },
    );
  });

  test('Edit of an untagged charge sends the same body', async ({ page }, info) => {
    await openScreen(page, '/products/charges', theme(info));
    await page.getByRole('row', { name: /Loan Insurance Premium/ }).getByTitle('Edit').click();
    await expectRequest(
      page, 'PUT', `/api/v1/charges/${INSURANCE}`,
      () => page.getByRole('button', { name: 'Save Changes' }).click(),
      {
        name: 'Loan Insurance Premium',
        currencyCode: 'NGN',
        chargeAppliesTo: 'LOAN',
        chargeTimeType: 'INSTALLMENT_FEE',
        chargeCalculation: 'PERCENT_OF_AMOUNT',
        amount: 0.25,
        penalty: false,
        active: true,
      },
      { exact: true },
    );
  });
});
