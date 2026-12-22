import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

/**
 * Deposit open items R — rate charts on a fixed deposit product (Nubeero Fixed 12): two charts, the 2026 one in force
 * on the suite's day and used by deposits. Rates are money: the request bodies are checked byte for byte.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const FD_PRODUCT = 'f2000000-0000-4000-8000-0000000000f1';
const IN_USE_CHART = 'f3000000-0000-4000-8000-000000000002';

test.describe('rate charts (deposit open items R)', () => {
  test('the card opens the chart in force, its bands in words; no Delete on a chart deposits used', async ({
    page,
  }, info) => {
    await openScreen(page, `/products/deposit-products/${FD_PRODUCT}`, theme(info));
    const card = page.locator('app-rate-charts');
    await expect(card.getByRole('button', { name: /2026 rate sheet/ })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    await expect(card.getByRole('button', { name: /2025 rate sheet/ })).toHaveAttribute(
      'aria-pressed',
      'false',
    );
    await expect(card.getByRole('grid', { name: 'Rates by term and amount' })).toBeVisible();
    await expect(card).toContainText('Up to NGN 10,000,000.00');
    await expect(card).toContainText('Over 6, up to 12 months');
    await expect(card).toContainText('In force today');
    await expect(card).toContainText('Used by deposits');
    await expect(card.getByRole('button', { name: 'Delete' })).toHaveCount(0);

    await card.getByRole('button', { name: /2025 rate sheet/ }).click();
    await expect(card.getByRole('button', { name: /2025 rate sheet/ })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    await expect(card).toContainText('Over 12 months');
  });

  test('Add rate chart sends exactly the bands typed; no accessibility findings', async ({
    page,
  }, info) => {
    await openScreen(page, `/products/deposit-products/${FD_PRODUCT}`, theme(info));
    await page.getByRole('button', { name: 'Add rate chart' }).click();
    const dialog = page.getByRole('dialog', { name: 'New rate chart' });
    await dialog.getByRole('textbox', { name: 'Name' }).fill('2027 rate sheet');
    await dialog.getByRole('textbox', { name: 'In force from', exact: true }).fill('01/01/2027');
    const band1 = dialog.getByRole('group', { name: 'Band 1' });
    await band1.getByRole('spinbutton', { name: 'Term up to' }).fill('6');
    await band1.getByRole('spinbutton', { name: 'Rate % a year' }).fill('11');
    await dialog.getByRole('button', { name: 'Add band' }).click();
    const band2 = dialog.getByRole('group', { name: 'Band 2' });
    await expect(band2.getByRole('spinbutton', { name: 'Term over' })).toHaveValue('6');
    await band2.getByRole('spinbutton', { name: 'Rate % a year' }).fill('12.5');

    await expect(page).toHaveScreenshot('deposit-product-rate-chart-dialog.png');
    const results = await new AxeBuilder({ page })
      .include('.cdk-overlay-container')
      .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
      .analyze();
    expect(
      results.violations.map(
        (v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`,
      ),
    ).toEqual([]);

    await expectRequest(
      page,
      'POST',
      `/api/v1/deposit-products/${FD_PRODUCT}/rate-charts`,
      () => dialog.getByRole('button', { name: 'Save rate chart' }).click(),
      {
        name: '2027 rate sheet',
        termType: 'MONTHS',
        effectiveFrom: '2027-01-01',
        effectiveTo: null,
        slabs: [
          { termOver: 0, termUpTo: 6, amountOver: null, amountUpTo: null, annualRate: 11 },
          { termOver: 6, termUpTo: null, amountOver: null, amountUpTo: null, annualRate: 12.5 },
        ],
      },
      { exact: true },
    );
  });

  test('Edit on a chart deposits booked from locks its bands and start date, and sends them unchanged', async ({
    page,
  }, info) => {
    await openScreen(page, `/products/deposit-products/${FD_PRODUCT}`, theme(info));
    await page.locator('app-rate-charts').getByRole('button', { name: 'Edit' }).click();
    const dialog = page.getByRole('dialog', { name: 'Edit rate chart' });
    await expect(dialog).toContainText("its bands and start date can't change");
    await expect(
      dialog
        .getByRole('group', { name: 'Band 1' })
        .getByRole('spinbutton', { name: 'Rate % a year' }),
    ).toBeDisabled();
    await expect(dialog.getByRole('button', { name: 'Add band' })).toHaveCount(0);
    await dialog.getByRole('textbox', { name: 'Until (blank: no end)' }).fill('31/12/2026');
    await expectRequest(
      page,
      'PUT',
      `/api/v1/deposit-products/${FD_PRODUCT}/rate-charts/${IN_USE_CHART}`,
      () => dialog.getByRole('button', { name: 'Save rate chart' }).click(),
      {
        name: '2026 rate sheet',
        termType: 'MONTHS',
        effectiveFrom: '2026-01-01',
        effectiveTo: '2026-12-31',
        slabs: [
          { termOver: 0, termUpTo: 6, amountOver: null, amountUpTo: 10000000, annualRate: 11 },
          { termOver: 0, termUpTo: 6, amountOver: 10000000, amountUpTo: null, annualRate: 11.5 },
          { termOver: 6, termUpTo: 12, amountOver: null, amountUpTo: null, annualRate: 12.5 },
          { termOver: 12, termUpTo: null, amountOver: null, amountUpTo: null, annualRate: 13 },
        ],
      },
      { exact: true },
    );
  });
});
