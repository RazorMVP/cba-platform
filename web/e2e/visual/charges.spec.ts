import AxeBuilder from '@axe-core/playwright';
import { expect, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

/**
 * L.4b — the Charges form and loan-fee caps. Added on the unchanged screen (commit A): they pin, byte for byte, what
 * New Charge and Edit send today. L.4b adds "Regulated as"; a charge left on its default must send exactly the same.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const INSURANCE = 'c4000000-0000-4000-8000-000000000003'; // Loan Insurance Premium, 0.25 % instalment fee, untagged
const PROCESSING = 'c4000000-0000-4000-8000-000000000001'; // Loan Processing Fee, 1 % at disbursement, MANAGEMENT_FEE

// Fixture charge-caps.json: the seven CBN 2020 rules (management fee ending 31 Dec 2026) + a bank rule from 2027.
const MGMT_2020 = 'e5000000-0000-4000-8000-000000000004';
const MGMT_2027 = 'e5000000-0000-4000-8000-000000000003';

const answer = (page: Page, path: string, method: string, status: number, body: unknown) =>
  page.route(`**${path}`, (route) =>
    route.request().method() === method
      ? route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
      : route.fallback(),
  );

async function noAxeFindingsInDialog(page: Page): Promise<void> {
  // The dialog fades in and a field's label floats: scan the settled page, not a frame of the animation.
  await page.waitForFunction(() => document.getAnimations().every((a) => a.playState !== 'running'));
  const results = await new AxeBuilder({ page })
    .include('.cdk-overlay-container')
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
    .analyze();
  expect(
    results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`),
  ).toEqual([]);
}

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

test.describe('charges form: Regulated as (L.4b)', () => {
  test('the list says which cap each loan charge counts against', async ({ page }, info) => {
    await openScreen(page, '/products/charges', theme(info));
    await expect(page.getByRole('row', { name: /Loan Processing Fee/ })).toContainText('Regulated as management fee');
    await expect(page.getByRole('row', { name: /Late Repayment Penalty/ })).toContainText(
      'Regulated as penal charge (default)',
    );
    await expect(page.getByRole('row', { name: /Loan Insurance Premium/ })).toContainText(
      'Counts toward all lending fees together',
    );
    await expect(page.getByRole('row', { name: /Withdrawal Fee/ })).not.toContainText('Regulated');
  });

  test('a loan fee can be tagged; a penalty only as a penal charge; other charges not at all', async ({
    page,
  }, info) => {
    await openScreen(page, '/products/charges', theme(info));
    await page.getByRole('button', { name: /New Charge/ }).first().click();
    const dialog = page.locator('.modal');
    const regulated = dialog.getByLabel('Regulated as');
    await expect(regulated).toHaveCount(0);
    await dialog.locator('select').nth(0).selectOption('SAVINGS');
    await expect(regulated).toHaveCount(0);

    await dialog.locator('select').nth(0).selectOption('LOAN');
    await expect(regulated.locator('option')).toHaveText([
      'Default (by charge type)', 'Management fee', 'Commitment fee', 'Restructuring fee', 'Facility enhancement fee',
    ]);
    await regulated.selectOption('COMMITMENT_FEE');
    await dialog.getByText('Penalty charge').click();
    await expect(regulated).toHaveValue('');
    await expect(regulated.locator('option')).toHaveText(['Default (by charge type)', 'Penal charge']);
    await dialog.getByText('Penalty charge').click();

    await page.getByPlaceholder('e.g. Loan Origination Fee').fill('Commitment fee');
    await dialog.locator('select').nth(1).selectOption('SPECIFIED_DUE_DATE');
    await regulated.selectOption('COMMITMENT_FEE');
    await dialog.locator('select').nth(2).selectOption('PERCENT_OF_AMOUNT');
    await dialog.getByPlaceholder('0.00').fill('0.5');
    await expectRequest(
      page, 'POST', '/api/v1/charges',
      () => page.getByRole('button', { name: 'Create Charge' }).click(),
      {
        name: 'Commitment fee',
        currencyCode: 'NGN',
        chargeAppliesTo: 'LOAN',
        chargeTimeType: 'SPECIFIED_DUE_DATE',
        chargeCalculation: 'PERCENT_OF_AMOUNT',
        amount: 0.5,
        penalty: false,
        active: true,
        regulatoryCategory: 'COMMITMENT_FEE',
      },
      { exact: true },
    );
  });

  test('Edit keeps a tag, and back on the default sends null to clear it', async ({ page }, info) => {
    await openScreen(page, '/products/charges', theme(info));
    await page.getByRole('row', { name: /Loan Processing Fee/ }).getByTitle('Edit').click();
    const regulated = page.locator('.modal').getByLabel('Regulated as');
    await expect(regulated).toHaveValue('MANAGEMENT_FEE');
    const base = {
      name: 'Loan Processing Fee',
      currencyCode: 'NGN',
      chargeAppliesTo: 'LOAN',
      chargeTimeType: 'DISBURSEMENT',
      chargeCalculation: 'PERCENT_OF_AMOUNT',
      amount: 1,
      penalty: false,
      active: true,
    };
    await answer(page, `/api/v1/charges/${PROCESSING}`, 'PUT', 400, {
      data: null, meta: {},
      errors: [{ code: 'CHARGE_EXCEEDS_CAP', message: 'Above the management fee cap in force (CBN Guide to Charges 2020, §2.2.1).' }],
    });
    await expectRequest(
      page, 'PUT', `/api/v1/charges/${PROCESSING}`,
      () => page.getByRole('button', { name: 'Save Changes' }).click(),
      { ...base, regulatoryCategory: 'MANAGEMENT_FEE' },
      { exact: true },
    );
    // The backend's refusal is shown as it says it (it was "Save failed. Please try again.").
    await expect(page.locator('.modal')).toContainText('Above the management fee cap in force');

    await regulated.selectOption('');
    await expectRequest(
      page, 'PUT', `/api/v1/charges/${PROCESSING}`,
      () => page.getByRole('button', { name: 'Save Changes' }).click(),
      { ...base, regulatoryCategory: null },
      { exact: true },
    );
  });
});

test.describe('charge caps (L.4b)', () => {
  test('rules in force first; all rules show the later one, which alone can be edited or deleted', async ({
    page,
  }, info) => {
    await openScreen(page, '/system/charge-caps', theme(info));
    const grid = page.getByRole('grid', { name: 'Loan-fee caps' });
    await expect(page.getByRole('button', { name: /In force today/ })).toHaveAttribute('aria-pressed', 'true');
    await expect(grid).toContainText('1% of the principal disbursed');
    await expect(grid).toContainText("1% a month of the unpaid amount, after 7 days' grace");
    await expect(grid).toContainText('Bank currency (NGN)');
    await expect(grid).toContainText('CBN Guide to Charges 2020, §2.2.1');
    await expect(grid).not.toContainText('0.75%');
    const cues = grid.locator('.row-cue');
    await expect(cues.filter({ hasText: 'Edit' })).toHaveCount(0);
    await expect(cues.filter({ hasText: 'End' })).toHaveCount(7);

    await page.getByRole('button', { name: /All rules/ }).click();
    await expect(grid).toContainText('0.75% of the principal disbursed');
    await expect(grid).toContainText('Starts later');
    await expect(cues.filter({ hasText: 'Edit' })).toHaveCount(1);
    await expect(page).toHaveScreenshot('system-charge-caps-all.png');
  });

  test('Add rule sends exactly what was typed; no accessibility findings', async ({ page }, info) => {
    await openScreen(page, '/system/charge-caps', theme(info));
    await page.getByRole('button', { name: 'Add rule' }).click();
    const dialog = page.getByRole('dialog', { name: 'New rule' });
    await dialog.getByRole('combobox', { name: 'Fee' }).click();
    await page.getByRole('option', { name: 'Penal charge' }).click();
    await expect(dialog.getByRole('spinbutton', { name: 'Grace days' })).toHaveValue('7');
    await dialog.getByRole('spinbutton', { name: 'Grace days' }).fill('3');
    await dialog.getByRole('spinbutton', { name: 'Maximum %' }).fill('1');
    await expect(dialog).toContainText('1% a month of the unpaid amount');
    await dialog.getByRole('textbox', { name: 'In force from', exact: true }).fill('01/01/2027');
    await dialog.getByRole('textbox', { name: 'Source' }).fill('  CBN Guide to Charges 2026, §2.1.17  ');

    await expect(page).toHaveScreenshot('system-charge-caps-add-dialog.png');
    await noAxeFindingsInDialog(page);

    await expectRequest(
      page, 'POST', '/api/v1/charge-caps',
      () => dialog.getByRole('button', { name: 'Save rule' }).click(),
      {
        category: 'PENAL_CHARGE',
        currencyScope: 'LOCAL',
        maxPercent: 1,
        graceDays: 3,
        effectiveFrom: '2027-01-01',
        effectiveTo: null,
        source: 'CBN Guide to Charges 2026, §2.1.17',
      },
      { exact: true },
    );
  });

  test('End sends the rule unchanged but for its end date; a refusal is shown', async ({ page }, info) => {
    await openScreen(page, '/system/charge-caps', theme(info));
    // Opened from the keyboard: a row is one tab stop, Enter opens it (the grid's model; no buttons in cells).
    const row = page.getByRole('row').filter({ hasText: '§2.2.1' });
    await row.getByRole('gridcell').first().focus();
    await page.keyboard.press('Enter');
    const dialog = page.getByRole('dialog', { name: 'End rule' });
    await expect(dialog).toContainText('in force since 1 Jan 2020');
    const end = dialog.getByRole('textbox', { name: 'Last day in force' });
    await expect(end).toHaveValue('31/12/2026');
    await end.fill('20/12/2026');
    await noAxeFindingsInDialog(page);

    await answer(page, `/api/v1/charge-caps/${MGMT_2020}`, 'PUT', 400, {
      data: null, meta: {},
      errors: [{ code: 'OVERLAPPING_CAPS', message: 'Another MANAGEMENT_FEE rule for ANY loans is in force on those dates.' }],
    });
    await expectRequest(
      page, 'PUT', `/api/v1/charge-caps/${MGMT_2020}`,
      () => dialog.getByRole('button', { name: 'End rule' }).click(),
      {
        category: 'MANAGEMENT_FEE',
        currencyScope: 'ANY',
        maxPercent: 1,
        graceDays: null,
        effectiveFrom: '2020-01-01',
        effectiveTo: '2026-12-20',
        source: 'CBN Guide to Charges 2020, §2.2.1: maximum of 1% of the principal amount disbursed',
      },
      { exact: true },
    );
    await expect(dialog).toContainText('Another MANAGEMENT_FEE rule');
  });

  test('a rule not yet in force can be edited in full, or deleted', async ({ page }, info) => {
    await openScreen(page, '/system/charge-caps', theme(info));
    await page.getByRole('button', { name: /All rules/ }).click();
    await page.getByRole('row').filter({ hasText: '0.75%' }).click();
    const dialog = page.getByRole('dialog', { name: 'Edit rule' });
    await dialog.getByRole('spinbutton', { name: 'Maximum %' }).fill('0.8');
    await expectRequest(
      page, 'PUT', `/api/v1/charge-caps/${MGMT_2027}`,
      () => dialog.getByRole('button', { name: 'Save rule' }).click(),
      {
        category: 'MANAGEMENT_FEE',
        currencyScope: 'ANY',
        maxPercent: 0.8,
        graceDays: null,
        effectiveFrom: '2027-01-01',
        effectiveTo: null,
        source: 'Board credit policy BCP-2026-11: management fee below the CBN maximum',
      },
      { exact: true },
    );

    // The mock answers every write 404: wait for the refusal (the dialog is busy while a save is in flight).
    await expect(dialog.getByRole('alert')).toBeVisible();
    await dialog.getByRole('button', { name: 'Delete rule' }).click();
    const confirm = page.getByRole('alertdialog', { name: 'Delete rule' });
    await expect(confirm).toContainText('would start on 1 Jan 2027');
    await expectRequest(
      page, 'DELETE', `/api/v1/charge-caps/${MGMT_2027}`,
      () => confirm.getByRole('button', { name: 'Delete' }).click(),
    );
  });
});
