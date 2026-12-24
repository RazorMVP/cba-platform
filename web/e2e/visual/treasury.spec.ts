import AxeBuilder from '@axe-core/playwright';
import { expect, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen, settleAnimations } from './screen';

/**
 * Restyle 3c-2b — the treasury screens. Written on the unchanged screens (commit A): every write is pinned byte for
 * byte (plan decision 3c-D7a: nothing posts to the GL from treasury yet, so the future posting PR starts from these
 * bodies). The same bodies go out after the restyle (B2); only the steps that reach a button changed — a grid row
 * opens its record, the lifecycle commands and Delete are in its dialog, and the fields are Material fields.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const PLACEMENT = (n: string) => `9b000000-0000-4000-8000-00000000000${n}`;
const POSITION = (n: string) => `9c000000-0000-4000-8000-00000000000${n}`;
const RESERVE = (n: string) => `9d000000-0000-4000-8000-00000000000${n}`;

/** The dialog that is open (the last one: a confirm opens over nothing else, but be safe). */
const dialog = (page: Page) => page.locator('.modal').last();
const row = (page: Page, text: string) => page.locator('tr', { hasText: text });
/** A grid row opens its record by click (restyle 3c-2b). */
const openRow = (page: Page, reference: string) => page.getByRole('gridcell', { name: reference, exact: true }).click();
/** Pick an option of a Material select by its label. */
async function pick(page: Page, label: string, option: string) {
  await dialog(page).getByRole('combobox', { name: label }).click();
  await page.getByRole('option', { name: option }).click();
}

// ── Placements ───────────────────────────────────────────────────────────────

test.describe('treasury placements (3c-2b)', () => {
  test('New Placement sends the placement as typed', async ({ page }, info) => {
    await openScreen(page, '/treasury/placements', theme(info));
    await page
      .getByRole('button', { name: /New Placement/ })
      .first()
      .click();
    const d = dialog(page);
    await d.getByPlaceholder('e.g. TP-2026-001').fill('TP-2026-0050');
    await pick(page, 'Type', 'Bond');
    await d.getByPlaceholder('Counterparty bank name').fill('Example Merchant Bank Ltd');
    await d.getByPlaceholder('e.g. FNBKUSXX').fill('EXMBNGLA');
    await d.getByLabel('Principal').fill('75000000');
    await d.getByLabel('Annual rate %').fill('19.25');
    await d.getByLabel('Start date').fill('15/12/2026');
    await d.getByLabel('Maturity date').fill('15/06/2027');
    await d.getByLabel('Expected return').fill('7200000');
    await d.getByPlaceholder('Optional notes').fill('FGN bond, 6 months');
    await expectRequest(
      page,
      'POST',
      '/api/v1/treasury/placements',
      () => d.getByRole('button', { name: 'Create' }).click(),
      {
        reference: 'TP-2026-0050',
        counterpartyName: 'Example Merchant Bank Ltd',
        counterpartyBic: 'EXMBNGLA',
        placementType: 'BOND',
        principal: 75000000,
        interestRate: 19.25,
        currencyCode: 'NGN',
        startDate: '2026-12-15',
        maturityDate: '2027-06-15',
        expectedReturn: 7200000,
        notes: 'FGN bond, 6 months',
      },
      { exact: true },
    );
  });

  test('Edit sends the whole placement back with the change', async ({ page }, info) => {
    await openScreen(page, '/treasury/placements', theme(info));
    await openRow(page, 'TP-2026-0042');
    const d = dialog(page);
    await d.getByLabel('Annual rate %').fill('21.5');
    await expectRequest(
      page,
      'PUT',
      `/api/v1/treasury/placements/${PLACEMENT('2')}`,
      () => d.getByRole('button', { name: 'Save' }).click(),
      {
        reference: 'TP-2026-0042',
        counterpartyName: 'Example Merchant Bank Ltd',
        counterpartyBic: 'EXMBNGLA',
        placementType: 'FIXED_DEPOSIT',
        principal: 250000000,
        interestRate: 21.5,
        currencyCode: 'NGN',
        startDate: '2026-11-15',
        maturityDate: '2027-02-13',
        expectedReturn: 12945205.48,
      },
      { exact: true },
    );
  });

  for (const [ref, id, label, command] of [
    ['TP-2026-0044', '4', 'Activate', 'activate'],
    ['TP-2026-0041', '1', 'Mature', 'mature'],
    ['TP-2026-0043', '3', 'Cancel placement', 'cancel'],
  ] as const) {
    test(`${label} sends ?command=${command}`, async ({ page }, info) => {
      await openScreen(page, '/treasury/placements', theme(info));
      await openRow(page, ref);
      await dialog(page).getByRole('button', { name: label, exact: true }).click();
      await expectRequest(
        page,
        'POST',
        `/api/v1/treasury/placements/${PLACEMENT(id)}`,
        // The confirm's buttons are "Back" and the command (3c-2b: no clash with a "Cancel" command).
        () => dialog(page).getByRole('button', { name: label, exact: true }).click(),
        {},
        { exact: true, query: { command } },
      );
    });
  }

  test('Delete sends a DELETE for the placement', async ({ page }, info) => {
    await openScreen(page, '/treasury/placements', theme(info));
    await openRow(page, 'TP-2026-0039');
    await dialog(page).getByRole('button', { name: 'Delete', exact: true }).click();
    await expectRequest(page, 'DELETE', `/api/v1/treasury/placements/${PLACEMENT('5')}`, () =>
      dialog(page).getByRole('button', { name: 'Delete' }).click(),
    );
  });
});

// ── Interbank ────────────────────────────────────────────────────────────────

test.describe('treasury interbank (3c-2b)', () => {
  test('New Position sends the position as typed', async ({ page }, info) => {
    await openScreen(page, '/treasury/interbank', theme(info));
    await page
      .getByRole('button', { name: /New Position/ })
      .first()
      .click();
    const d = dialog(page);
    await d.getByPlaceholder('e.g. IB-2026-003').fill('IB-2026-0110');
    await pick(page, 'Direction', 'Borrowing — we borrow');
    await d.getByPlaceholder('Counterparty bank name').fill('Sample Commercial Bank Plc');
    await d.getByPlaceholder('e.g. ALBNUSXX').fill('SMPLNGLA');
    await d.getByLabel('Amount').fill('200000000');
    await d.getByLabel('Annual rate %').fill('26.75');
    await d.getByLabel('Start date').fill('15/12/2026');
    await d.getByLabel('Maturity date (optional)').fill('22/12/2026');
    await d.getByPlaceholder('Optional notes').fill('7-day call');
    await expectRequest(
      page,
      'POST',
      '/api/v1/treasury/positions',
      () => d.getByRole('button', { name: 'Create' }).click(),
      {
        reference: 'IB-2026-0110',
        counterpartyName: 'Sample Commercial Bank Plc',
        counterpartyBic: 'SMPLNGLA',
        direction: 'BORROWING',
        amount: 200000000,
        currencyCode: 'NGN',
        interestRate: 26.75,
        startDate: '2026-12-15',
        maturityDate: '2026-12-22',
        notes: '7-day call',
      },
      { exact: true },
    );
  });

  test('New Position without a maturity date leaves it out', async ({ page }, info) => {
    await openScreen(page, '/treasury/interbank', theme(info));
    await page
      .getByRole('button', { name: /New Position/ })
      .first()
      .click();
    const d = dialog(page);
    await d.getByPlaceholder('e.g. IB-2026-003').fill('IB-2026-0111');
    await d.getByPlaceholder('Counterparty bank name').fill('Example Merchant Bank Ltd');
    await d.getByLabel('Amount').fill('100000000');
    await d.getByLabel('Annual rate %').fill('27');
    await d.getByLabel('Start date').fill('15/12/2026');
    await expectRequest(
      page,
      'POST',
      '/api/v1/treasury/positions',
      () => d.getByRole('button', { name: 'Create' }).click(),
      {
        reference: 'IB-2026-0111',
        counterpartyName: 'Example Merchant Bank Ltd',
        direction: 'LENDING',
        amount: 100000000,
        currencyCode: 'NGN',
        interestRate: 27,
        startDate: '2026-12-15',
      },
      { exact: true },
    );
  });

  test('Edit sends the whole position back with the change', async ({ page }, info) => {
    await openScreen(page, '/treasury/interbank', theme(info));
    await openRow(page, 'IB-2026-0101');
    const d = dialog(page);
    await d.getByLabel('Amount').fill('320000000');
    await expectRequest(
      page,
      'PUT',
      `/api/v1/treasury/positions/${POSITION('1')}`,
      () => d.getByRole('button', { name: 'Save' }).click(),
      {
        reference: 'IB-2026-0101',
        counterpartyName: 'Example Merchant Bank Ltd',
        counterpartyBic: 'EXMBNGLA',
        direction: 'LENDING',
        amount: 320000000,
        currencyCode: 'NGN',
        interestRate: 27.5,
        startDate: '2026-12-01',
        maturityDate: '2026-12-29',
        notes: 'Overnight rolled to month end',
      },
      { exact: true },
    );
  });

  for (const [label, command] of [
    ['Settle', 'settle'],
    ['Cancel position', 'cancel'],
  ] as const) {
    test(`${label} sends ?command=${command}`, async ({ page }, info) => {
      await openScreen(page, '/treasury/interbank', theme(info));
      await openRow(page, 'IB-2026-0102');
      await dialog(page).getByRole('button', { name: label, exact: true }).click();
      await expectRequest(
        page,
        'POST',
        `/api/v1/treasury/positions/${POSITION('2')}`,
        // The confirm's buttons are "Back" and the command (3c-2b: no clash with a "Cancel" command).
        () => dialog(page).getByRole('button', { name: label, exact: true }).click(),
        {},
        { exact: true, query: { command } },
      );
    });
  }

  test('Delete sends a DELETE for the position', async ({ page }, info) => {
    await openScreen(page, '/treasury/interbank', theme(info));
    await openRow(page, 'IB-2026-0095');
    await dialog(page).getByRole('button', { name: 'Delete', exact: true }).click();
    await expectRequest(page, 'DELETE', `/api/v1/treasury/positions/${POSITION('3')}`, () =>
      dialog(page).getByRole('button', { name: 'Delete' }).click(),
    );
  });
});

// ── Liquidity ────────────────────────────────────────────────────────────────

test.describe('treasury liquidity (3c-2b)', () => {
  const reservesTab = async (page: Page) => {
    await page.getByRole('button', { name: 'Reserve Requirements' }).click();
    await expect(row(page, 'Prudential liquidity guideline (demo)')).toBeVisible();
  };

  test('Add Requirement sends the rule as typed', async ({ page }, info) => {
    await openScreen(page, '/treasury/liquidity', theme(info));
    await reservesTab(page);
    await page.getByRole('button', { name: /Add Requirement/ }).click();
    const d = dialog(page);
    await d.getByLabel('Currency code').fill('GHS');
    await d.getByLabel('Minimum balance').fill('500000000');
    await d.getByLabel('Minimum ratio % (optional)').fill('8');
    await d.getByLabel('Alert threshold % (optional)').fill('12');
    await d.getByPlaceholder('e.g. CBK Prudential Guidelines 2024').fill('Demo directive');
    await expectRequest(
      page,
      'POST',
      '/api/v1/treasury/liquidity/reserves',
      () => d.getByRole('button', { name: 'Save' }).click(),
      {
        currencyCode: 'GHS',
        minimumBalance: 500000000,
        minimumRatioPercent: 8,
        alertThresholdPercent: 12,
        regulatoryReference: 'Demo directive',
      },
      { exact: true },
    );
  });

  test('Edit sends the whole rule back with the change', async ({ page }, info) => {
    await openScreen(page, '/treasury/liquidity', theme(info));
    await reservesTab(page);
    await row(page, 'Prudential liquidity guideline (demo)')
      .getByRole('button', { name: 'Edit' })
      .click();
    const d = dialog(page);
    await d.getByLabel('Minimum balance').fill('3200000000');
    await expectRequest(
      page,
      'PUT',
      `/api/v1/treasury/liquidity/reserves/${RESERVE('1')}`,
      () => d.getByRole('button', { name: 'Save' }).click(),
      {
        currencyCode: 'NGN',
        minimumBalance: 3200000000,
        minimumRatioPercent: 27.5,
        alertThresholdPercent: 15,
        regulatoryReference: 'Prudential liquidity guideline (demo)',
      },
      { exact: true },
    );
  });

  test('Deactivate sends a DELETE for the rule', async ({ page }, info) => {
    await openScreen(page, '/treasury/liquidity', theme(info));
    await reservesTab(page);
    await row(page, 'Board liquidity policy (demo)').getByTitle('Deactivate').click();
    await expectRequest(page, 'DELETE', `/api/v1/treasury/liquidity/reserves/${RESERVE('2')}`, () =>
      dialog(page).getByRole('button', { name: 'Deactivate' }).click(),
    );
  });

  test('Take Snapshot posts an empty body', async ({ page }, info) => {
    await openScreen(page, '/treasury/liquidity', theme(info));
    await page
      .getByRole('button', { name: /Take Snapshot/ })
      .first()
      .click();
    await expectRequest(
      page,
      'POST',
      '/api/v1/treasury/liquidity/snapshots/take',
      () =>
        dialog(page)
          .getByRole('button', { name: /Take Snapshot/ })
          .click(),
      {},
      { exact: true },
    );
  });
});

// ── Dialogs and views (3c-2b) ───────────────────────────────────────────────

async function noAxeFindingsInDialog(page: Page): Promise<void> {
  // The click returns before the dialog is rendered: wait for it, then for its fade-in, before axe scans it.
  await expect(dialog(page)).toBeVisible();
  await settleAnimations(page);
  const results = await new AxeBuilder({ page })
    .include('.cdk-overlay-container')
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
    .analyze();
  expect(
    results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`),
  ).toEqual([]);
}

test.describe('treasury dialogs and views (3c-2b)', () => {
  test('placement, with its lifecycle in the footer', async ({ page }, info) => {
    await openScreen(page, '/treasury/placements', theme(info));
    await openRow(page, 'TP-2026-0044');
    await noAxeFindingsInDialog(page);
    await expect(page).toHaveScreenshot('treasury-placement-dialog.png');
  });

  test('interbank position', async ({ page }, info) => {
    await openScreen(page, '/treasury/interbank', theme(info));
    await openRow(page, 'IB-2026-0102');
    await noAxeFindingsInDialog(page);
    await expect(page).toHaveScreenshot('treasury-position-dialog.png');
  });

  test('reserve requirement', async ({ page }, info) => {
    await openScreen(page, '/treasury/liquidity', theme(info));
    await page.getByRole('button', { name: 'Reserve Requirements' }).click();
    await row(page, 'Prudential liquidity guideline (demo)').getByRole('button', { name: 'Edit' }).click();
    await noAxeFindingsInDialog(page);
    await expect(page).toHaveScreenshot('treasury-reserve-dialog.png');
  });

  for (const [tab, shot] of [
    ['Cash Flow Forecast', 'treasury-liquidity-cashflow.png'],
    ['Reserve Requirements', 'treasury-liquidity-reserves.png'],
    ['Snapshot History', 'treasury-liquidity-history.png'],
  ] as const) {
    test(`liquidity: ${tab}`, async ({ page }, info) => {
      await openScreen(page, '/treasury/liquidity', theme(info));
      await page.getByRole('button', { name: tab }).click();
      await expect(page.getByRole('button', { name: tab })).toHaveAttribute('aria-pressed', 'true');
      await expect(page.locator('.skeleton')).toHaveCount(0);
      await expect(page).toHaveScreenshot(shot, { fullPage: true });
    });
  }

  test('the forecast follows the currency picked', async ({ page }, info) => {
    await openScreen(page, '/treasury/liquidity', theme(info));
    await page.getByRole('button', { name: 'Cash Flow Forecast' }).click();
    const usd = page.waitForRequest((r) => r.url().includes('/treasury/liquidity/cashflow') && r.url().includes('currency=USD'));
    await page.getByRole('button', { name: /^USD/ }).click();
    await usd;
  });
});

