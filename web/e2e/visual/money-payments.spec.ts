import { expect, Locator, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { FIXED_NOW, openScreen } from './screen';

/**
 * Restyle wave 3b-3 (plan docs/plans/2026-12-23-restyle-wave-3b-money-screens.md, decision 3b-D1): the payments list and
 * payment detail are money screens, restyled skin only. Every write is checked here on the request it sends, byte for
 * byte. The tests were added on the unchanged screens (commit A) and pass unchanged after the restyle (commit B), so
 * their selectors are ones both versions share: button names, a modal found by its title, placeholders.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const SAVINGS = 'a1000000-0000-4000-8000-000000000001'; // 0123456781, Adaeze Okonkwo, NGN
const CHECKING = 'a1000000-0000-4000-8000-000000000002'; // 0123456798, Babatunde Adeyemi, NGN
const USD = 'a1000000-0000-4000-8000-000000000004'; // 0123456811, Babatunde Adeyemi, USD
const COMPLETED_FX = '9b000000-0000-4000-8000-000000000001'; // internal, NGN -> USD, COMPLETED
const EXTERNAL = '9b000000-0000-4000-8000-000000000002'; // SWIFT, PROCESSING, submit outcome UNKNOWN

const modal = (page: Page, title: string) => page.locator('.modal').filter({ hasText: title });
const footerLast = (m: Locator) => m.locator('.modal__footer button').last();

/**
 * The account pickers search with RxJS debounceTime, which measures its quiet period with Date.now() — frozen by
 * openScreen. Each search moves the frozen clock on a second (later than the one before) so it goes out.
 */
async function pickAccount(page: Page, input: Locator, accountNumber: string, step: { n: number }) {
  await input.fill(accountNumber);
  step.n += 1;
  await page.clock.setFixedTime(new Date(FIXED_NOW.getTime() + step.n * 1_000));
  await page.locator('.autocomplete-item').filter({ hasText: accountNumber }).first().click();
}

test.describe('payments: every money write, byte for byte (3b-3)', () => {
  test('New Transfer sends source, destination, amount and the description when typed', async ({ page }, info) => {
    const step = { n: 0 };
    await openScreen(page, '/operations/payments', theme(info));
    await page.getByRole('button', { name: /New Transfer/ }).first().click();
    let m = modal(page, 'New Transfer');
    let inputs = m.getByPlaceholder('Account number or customer name');
    await pickAccount(page, inputs.nth(0), '0123456781', step);
    await pickAccount(page, inputs.nth(1), '0123456798', step);
    await footerLast(m).click();
    await m.getByPlaceholder('0.00').fill('125000.75');
    await m.getByPlaceholder('e.g. Rent payment — July').fill('Rent payment — December');
    await footerLast(m).click();
    await expectRequest(page, 'POST', '/api/v1/payments/transfer', () => footerLast(m).click(),
      { sourceAccountId: SAVINGS, destinationAccountId: CHECKING, amount: 125000.75, description: 'Rent payment — December' },
      { exact: true });

    await openScreen(page, '/operations/payments', theme(info));
    await page.getByRole('button', { name: /New Transfer/ }).first().click();
    m = modal(page, 'New Transfer');
    inputs = m.getByPlaceholder('Account number or customer name');
    await pickAccount(page, inputs.nth(0), '0123456798', step);
    await pickAccount(page, inputs.nth(1), '0123456781', step);
    await footerLast(m).click();
    await m.getByPlaceholder('0.00').fill('5000');
    await footerLast(m).click();
    await expectRequest(page, 'POST', '/api/v1/payments/transfer', () => footerLast(m).click(),
      { sourceAccountId: CHECKING, destinationAccountId: SAVINGS, amount: 5000 }, { exact: true });
  });

  test('Standing Order sends the schedule; end date and description only when typed', async ({ page }, info) => {
    const step = { n: 0 };
    await openScreen(page, '/operations/payments', theme(info));
    await page.getByRole('button', { name: /Standing Order/ }).click();
    let m = modal(page, 'Standing Order');
    let inputs = m.getByPlaceholder('Account number or customer');
    await pickAccount(page, inputs.nth(0), '0123456781', step);
    await pickAccount(page, inputs.nth(1), '0123456804', step);
    await m.getByPlaceholder('0.00').fill('20000');
    await m.locator('input[type="date"]').first().fill('2027-01-01');
    await expectRequest(page, 'POST', '/api/v1/payments/standing-orders', () => footerLast(m).click(),
      { sourceAccountId: SAVINGS, destinationAccountId: 'a1000000-0000-4000-8000-000000000003', amount: 20000,
        frequency: 'MONTHLY', startDate: '2027-01-01' }, { exact: true });

    await openScreen(page, '/operations/payments', theme(info));
    await page.getByRole('button', { name: /Standing Order/ }).click();
    m = modal(page, 'Standing Order');
    inputs = m.getByPlaceholder('Account number or customer');
    await pickAccount(page, inputs.nth(0), '0123456798', step);
    await pickAccount(page, inputs.nth(1), '0123456781', step);
    await m.getByPlaceholder('0.00').fill('150000.5');
    await m.locator('select').selectOption('QUARTERLY');
    await m.locator('input[type="date"]').nth(0).fill('2027-01-31');
    await m.locator('input[type="date"]').nth(1).fill('2027-12-31');
    await m.getByPlaceholder('e.g. Monthly savings transfer').fill('Quarterly savings');
    await expectRequest(page, 'POST', '/api/v1/payments/standing-orders', () => footerLast(m).click(),
      { sourceAccountId: CHECKING, destinationAccountId: SAVINGS, amount: 150000.5, frequency: 'QUARTERLY',
        startDate: '2027-01-31', endDate: '2027-12-31', description: 'Quarterly savings' }, { exact: true });
  });

  test("Send Abroad debits in the source account's currency; optional fields only when typed", async ({ page }, info) => {
    const step = { n: 0 };
    await openScreen(page, '/operations/payments', theme(info));
    await page.getByRole('button', { name: /Send Abroad/ }).click();
    let m = modal(page, 'Send Abroad');
    await pickAccount(page, m.getByPlaceholder('Search account…'), '0123456811', step);
    await m.getByPlaceholder('0.00').fill('2500');
    await m.getByPlaceholder('Full legal name').fill('Example Components Ltd');
    await expectRequest(page, 'POST', '/api/v1/payments/external', () => footerLast(m).click(),
      { sourceAccountId: USD, amount: 2500, currencyCode: 'USD', network: 'SWIFT', beneficiaryName: 'Example Components Ltd',
        chargeType: 'SHA' }, { exact: true });

    await openScreen(page, '/operations/payments', theme(info));
    await page.getByRole('button', { name: /Send Abroad/ }).click();
    m = modal(page, 'Send Abroad');
    await pickAccount(page, m.getByPlaceholder('Search account…'), '0123456811', step);
    await m.locator('select').nth(0).selectOption('SEPA');
    await m.getByPlaceholder('0.00').fill('999.99');
    await m.getByPlaceholder('Full legal name').fill('Example GmbH');
    await m.getByPlaceholder('GB29 NWBK…').fill('DE89370400440532013000');
    await m.getByPlaceholder('NWBKGB2L').fill('COBADEFFXXX');
    await m.getByPlaceholder('NatWest Bank').fill('Example Bank AG');
    await m.getByPlaceholder('GBR').fill('DEU');
    await m.locator('select').nth(1).selectOption('OUR');
    await m.getByPlaceholder('INV-12345').fill('INV-2026-88');
    await m.getByPlaceholder('Payment purpose').fill('Machine parts');
    await expectRequest(page, 'POST', '/api/v1/payments/external', () => footerLast(m).click(),
      { sourceAccountId: USD, amount: 999.99, currencyCode: 'USD', network: 'SEPA', beneficiaryName: 'Example GmbH',
        beneficiaryIban: 'DE89370400440532013000', beneficiaryBic: 'COBADEFFXXX', beneficiaryBankName: 'Example Bank AG',
        beneficiaryCountryCode: 'DEU', chargeType: 'OUR', description: 'Machine parts', externalReference: 'INV-2026-88' },
      { exact: true });
  });

  test('Reverse sends the reason, trimmed', async ({ page }, info) => {
    await openScreen(page, `/operations/payments/${COMPLETED_FX}`, theme(info));
    await page.getByRole('button', { name: /Reverse/ }).click();
    const m = modal(page, 'Reverse Payment');
    await m.getByPlaceholder('e.g. Duplicate payment / Customer dispute').fill('  Customer dispute  ');
    await expectRequest(page, 'POST', `/api/v1/payments/${COMPLETED_FX}/reverse`, () => footerLast(m).click(),
      { reason: 'Customer dispute' }, { exact: true });
  });

  test('an external payment awaiting settlement: Mark settled and Mark returned send the outcome and reason', async ({ page }, info) => {
    await openScreen(page, `/operations/payments/${EXTERNAL}`, theme(info));
    await page.getByRole('button', { name: 'Mark settled' }).click();
    let m = modal(page, 'Mark as settled');
    await m.getByPlaceholder('e.g. Confirmed with the correspondent bank').fill(' Confirmed with the correspondent bank ');
    await expectRequest(page, 'POST', `/api/v1/payments/${EXTERNAL}/external-outcome`, () => footerLast(m).click(),
      { outcome: 'SETTLED', reason: 'Confirmed with the correspondent bank' }, { exact: true });

    await openScreen(page, `/operations/payments/${EXTERNAL}`, theme(info));
    await page.getByRole('button', { name: 'Mark returned' }).click();
    m = modal(page, 'Mark as returned');
    await m.getByPlaceholder('e.g. Confirmed with the correspondent bank').fill('Beneficiary account closed');
    await expectRequest(page, 'POST', `/api/v1/payments/${EXTERNAL}/external-outcome`, () => footerLast(m).click(),
      { outcome: 'RETURNED', reason: 'Beneficiary account closed' }, { exact: true });
  });
});

test.describe('payments look (3b-3)', () => {
  test('the list with an account chosen', async ({ page }, info) => {
    await openScreen(page, '/operations/payments', theme(info));
    await pickAccount(page, page.getByPlaceholder('Search by account number or customer name…'), '0123456781', { n: 0 });
    await expect(page.getByText('PAY-000000411')).toBeVisible();
    await expect(page).toHaveScreenshot('payments-list-account.png', { fullPage: true });
  });

  test('New Transfer on its confirm step', async ({ page }, info) => {
    const step = { n: 0 };
    await openScreen(page, '/operations/payments', theme(info));
    await page.getByRole('button', { name: /New Transfer/ }).first().click();
    const m = modal(page, 'New Transfer');
    const inputs = m.getByPlaceholder('Account number or customer name');
    await pickAccount(page, inputs.nth(0), '0123456781', step);
    await pickAccount(page, inputs.nth(1), '0123456811', step);
    await footerLast(m).click();
    await m.getByPlaceholder('0.00').fill('1550000');
    await footerLast(m).click();
    await expect(m.getByText('FX Notice')).toBeVisible();
    await expect(page).toHaveScreenshot('payments-transfer-confirm.png', { fullPage: true });
  });

  test('payment detail with the Reverse dialog open', async ({ page }, info) => {
    await openScreen(page, `/operations/payments/${COMPLETED_FX}`, theme(info));
    await page.getByRole('button', { name: /Reverse/ }).click();
    await expect(modal(page, 'Reverse Payment')).toBeVisible();
    await expect(page).toHaveScreenshot('payment-reverse-modal.png', { fullPage: true });
  });
});
