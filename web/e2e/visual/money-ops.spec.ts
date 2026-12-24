import { expect, Locator, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

/**
 * Restyle wave 3b-4 (plan docs/plans/2026-12-23-restyle-wave-3b-money-screens.md, decision 3b-D1): teller detail,
 * journal entries, card settlement and standing instructions are money screens, restyled skin only. Every write is
 * checked here on the request it sends, byte for byte. The tests were added on the unchanged screens (commit A) and pass
 * unchanged after the restyle (commit B), so their selectors are ones both versions share: button names and titles, a
 * modal found by its title, placeholders, ids.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const TELLER = '7e000000-0000-4000-8000-000000000001'; // ACTIVE, two cashiers, an OPEN NGN session
const INACTIVE_TELLER = '7e000000-0000-4000-8000-000000000004';
const SESSION = '7f000000-0000-4000-8000-000000000001'; // OPEN, NGN, float 500,000, +150,000 −40,000
const SECOND_CASHIER = '7c000000-0000-4000-8000-000000000002';
const SAVINGS = 'a1000000-0000-4000-8000-000000000001';

const modal = (page: Page, title: string) => page.locator('.modal').filter({ hasText: title });
const footerLast = (m: Locator) => m.locator('.modal__footer button').last();
const tab = (page: Page, name: RegExp) => page.locator('.tab-item').filter({ hasText: name });
/** Sessions load with their tab; the open NGN session is the first card. */
async function openTheSession(page: Page) {
  await tab(page, /Sessions/).click();
  await page.locator('.session-card__row').first().click();
}

test.describe('teller detail: every till write, byte for byte (3b-4)', () => {
  test('Open Session sends the float and the currency for the cashier chosen', async ({ page }, info) => {
    await openScreen(page, `/operations/teller/${TELLER}`, theme(info));
    await tab(page, /Cashiers/).click();
    await expect(page.getByText('Chinedu Udeh')).toBeVisible();
    await page.getByRole('button', { name: /Open Session/ }).click();
    const m = modal(page, 'Open Session');
    await m.locator('select').selectOption(SECOND_CASHIER);
    await m.getByPlaceholder('0.00').fill('2500');
    await m.locator('input[type="text"]').fill('usd');
    await expectRequest(page, 'POST', `/api/v1/tellers/${TELLER}/cashiers/${SECOND_CASHIER}/sessions`,
      () => footerLast(m).click(), { openingBalance: 2500, currencyCode: 'USD' }, { exact: true });
  });

  test("Cash In and Cash Out send the type, amount, the session's currency, the account and the description", async ({ page }, info) => {
    await openScreen(page, `/operations/teller/${TELLER}`, theme(info));
    await openTheSession(page);
    await page.getByRole('button', { name: /Cash In/ }).click();
    let m = modal(page, 'Cash In');
    await m.getByPlaceholder('0.00').fill('150000.5');
    await m.getByPlaceholder('Paste account UUID').fill(` ${SAVINGS} `);
    await m.getByPlaceholder('e.g. Customer deposit — savings account').fill('Customer deposit');
    await expectRequest(page, 'POST', `/api/v1/tellers/${TELLER}/sessions/${SESSION}/transactions`, () => footerLast(m).click(),
      { transactionType: 'CASH_IN', amount: 150000.5, currencyCode: 'NGN', accountId: SAVINGS, description: 'Customer deposit' },
      { exact: true });

    await openScreen(page, `/operations/teller/${TELLER}`, theme(info));
    await openTheSession(page);
    await page.getByRole('button', { name: /Cash Out/ }).click();
    m = modal(page, 'Cash Out');
    await m.getByPlaceholder('0.00').fill('20000');
    await m.getByPlaceholder('Paste account UUID').fill(SAVINGS);
    await expectRequest(page, 'POST', `/api/v1/tellers/${TELLER}/sessions/${SESSION}/transactions`, () => footerLast(m).click(),
      { transactionType: 'CASH_OUT', amount: 20000, currencyCode: 'NGN', accountId: SAVINGS }, { exact: true });
  });

  test('Settle & Close sends the cash counted and the note when typed', async ({ page }, info) => {
    await openScreen(page, `/operations/teller/${TELLER}`, theme(info));
    await openTheSession(page);
    await page.getByRole('button', { name: /Settle & Close/ }).click();
    let m = modal(page, 'Settle & Close Session');
    await m.getByPlaceholder('0.00').fill('609500');
    await m.getByPlaceholder('e.g. Balanced — end of day').fill('Short by 500');
    await expectRequest(page, 'POST', `/api/v1/tellers/${TELLER}/sessions/${SESSION}/settle`, () => footerLast(m).click(),
      { actualCash: 609500, settlementNote: 'Short by 500' }, { exact: true });

    await openScreen(page, `/operations/teller/${TELLER}`, theme(info));
    await openTheSession(page);
    await page.getByRole('button', { name: /Settle & Close/ }).click();
    m = modal(page, 'Settle & Close Session');
    await m.getByPlaceholder('0.00').fill('610000');
    await expectRequest(page, 'POST', `/api/v1/tellers/${TELLER}/sessions/${SESSION}/settle`, () => footerLast(m).click(),
      { actualCash: 610000 }, { exact: true });
  });

  test('Assign Cashier sends the staff member, today, full day and the description', async ({ page }, info) => {
    await openScreen(page, `/operations/teller/${TELLER}`, theme(info));
    await tab(page, /Cashiers/).click();
    await page.getByRole('button', { name: /Assign Cashier/ }).click();
    const m = modal(page, 'Assign Cashier');
    await m.locator('select').selectOption('5a000000-0000-4000-8000-000000000003');
    await m.getByPlaceholder('e.g. Morning shift').fill('Afternoon shift');
    await expectRequest(page, 'POST', `/api/v1/tellers/${TELLER}/cashiers`, () => footerLast(m).click(),
      { staffId: '5a000000-0000-4000-8000-000000000003', startDate: '2026-12-15', fullDay: true, description: 'Afternoon shift' },
      { exact: true });
  });

  test('Activate and Close Teller post an empty body', async ({ page }, info) => {
    await openScreen(page, `/operations/teller/${INACTIVE_TELLER}`, theme(info));
    await page.getByRole('button', { name: /Activate/ }).click();
    await expectRequest(page, 'POST', `/api/v1/tellers/${INACTIVE_TELLER}/activate`,
      () => footerLast(modal(page, 'Activate Teller')).click(), {}, { exact: true });

    await openScreen(page, `/operations/teller/${TELLER}`, theme(info));
    await page.getByRole('button', { name: /Close Teller/ }).click();
    await expectRequest(page, 'POST', `/api/v1/tellers/${TELLER}/close`,
      () => footerLast(modal(page, 'Close Teller')).click(), {}, { exact: true });
  });
});

test.describe('journal entries: every write, byte for byte (3b-4)', () => {
  test('a manual journal sends date, currency, reference and note when typed, and GL codes', async ({ page }, info) => {
    await openScreen(page, '/accounting/journal-entries', theme(info));
    await page.getByRole('button', { name: /New Manual Entry/ }).click();
    let m = modal(page, 'New Manual Journal Entry');
    await expect(m.locator('input.mono')).toHaveValue('NGN');
    await m.getByPlaceholder('e.g. INV-2026-001').fill('ADJ-2026-12');
    await m.getByPlaceholder('Brief description').fill('Till shortage written back');
    await m.locator('.entry-line__account').nth(0).selectOption('91000000-0000-4000-8000-000000000010');
    await m.locator('.entry-line__amount').nth(0).fill('75000.25');
    await m.locator('.entry-line__account').nth(2).selectOption('91000000-0000-4000-8000-000000000015');
    await m.locator('.entry-line__amount').nth(2).fill('75000.25');
    await expectRequest(page, 'POST', '/api/v1/journalentries', () => footerLast(m).click(),
      { transactionDate: '2026-12-15', currencyCode: 'NGN', referenceNumber: 'ADJ-2026-12', comments: 'Till shortage written back',
        debits: [{ glCode: '1000', amount: 75000.25 }], credits: [{ glCode: '3001', amount: 75000.25 }] }, { exact: true });

    await openScreen(page, '/accounting/journal-entries', theme(info));
    await page.getByRole('button', { name: /New Manual Entry/ }).click();
    m = modal(page, 'New Manual Journal Entry');
    await expect(m.locator('input.mono')).toHaveValue('NGN');
    await m.locator('.entry-line__account').nth(0).selectOption('91000000-0000-4000-8000-000000000015');
    await m.locator('.entry-line__amount').nth(0).fill('1000');
    await m.locator('.entry-line__account').nth(2).selectOption('91000000-0000-4000-8000-000000000010');
    await m.locator('.entry-line__amount').nth(2).fill('1000');
    await expectRequest(page, 'POST', '/api/v1/journalentries', () => footerLast(m).click(),
      { transactionDate: '2026-12-15', currencyCode: 'NGN', debits: [{ glCode: '3001', amount: 1000 }],
        credits: [{ glCode: '1000', amount: 1000 }] }, { exact: true });
  });

  test('Reverse posts an empty body to one line of the manual journal', async ({ page }, info) => {
    await openScreen(page, '/accounting/journal-entries', theme(info));
    await page.getByRole('button', { name: /Reverse/ }).first().click();
    await expectRequest(page, 'POST', '/api/v1/journalentries/9e000000-0000-4000-8000-000000000005/reverse',
      () => footerLast(modal(page, 'Reverse Journal Entry')).click(), {}, { exact: true });
  });
});

test.describe('card settlement: every write, byte for byte (3b-4)', () => {
  test('Close Batch and Export post an empty body to card-service', async ({ page }, info) => {
    await openScreen(page, '/cards/settlement', theme(info));
    await expectRequest(page, 'POST', '/card-svc/api/v1/cards/settlement/batches/cc000000-0000-4000-8000-000000000001/close',
      () => page.getByRole('button', { name: 'Close Batch' }).click(), {}, { exact: true });
    await expectRequest(page, 'POST', '/card-svc/api/v1/cards/settlement/export/cc000000-0000-4000-8000-000000000002',
      () => page.getByRole('button', { name: /Export/ }).first().click(), {}, { exact: true });
  });

  test("a scheme report sends the scheme, date, currency and the scheme's net", async ({ page }, info) => {
    await openScreen(page, '/cards/settlement', theme(info));
    await page.getByRole('button', { name: 'Scheme Reports' }).click();
    await page.locator('#sr-scheme').selectOption('MASTERCARD');
    await page.locator('#sr-date').fill('2026-12-13');
    await page.locator('#sr-ccy').fill('NGN');
    await page.locator('#sr-net').fill('1250000.5');
    await expectRequest(page, 'POST', '/card-svc/api/v1/cards/settlement/scheme-reports',
      () => page.getByRole('button', { name: /Record/ }).click(),
      { scheme: 'MASTERCARD', settlementDate: '2026-12-13', currency: 'NGN', netAmount: 1250000.5 }, { exact: true });
  });

  test('Retry release posts an empty body for the declined authorization', async ({ page }, info) => {
    await openScreen(page, '/cards/settlement', theme(info));
    await page.getByTestId('tab-reconciliation').click();
    await expectRequest(page, 'POST',
      '/card-svc/api/v1/cards/settlement/reconciliation/holds/ab000000-0000-4000-8000-000000000001/release',
      () => page.getByTestId('retry-ab000000-0000-4000-8000-000000000001').click(), {}, { exact: true });
  });
});

test.describe('standing instructions: every write, byte for byte (3b-4)', () => {
  test('New Instruction sends the whole form, in the form\'s order', async ({ page }, info) => {
    await openScreen(page, '/admin/standing-instructions', theme(info));
    await page.getByRole('button', { name: /New Instruction/ }).click();
    const m = modal(page, 'New Standing Instruction');
    await m.getByPlaceholder('e.g. Monthly savings transfer').fill('Quarterly school fees');
    await m.getByPlaceholder('Source account UUID').fill('a1000000-0000-4000-8000-000000000002');
    await m.getByPlaceholder('Destination account UUID').fill(SAVINGS);
    await m.locator('select').nth(1).selectOption('HIGH');
    await m.getByPlaceholder('0.00').fill('250000');
    await m.locator('input[type="number"][min="1"]').fill('3');
    await m.locator('input[type="date"]').nth(0).fill('2027-01-01');
    await m.locator('input[type="date"]').nth(1).fill('2027-12-31');
    await expectRequest(page, 'POST', '/api/v1/standinginstructions', () => footerLast(m).click(),
      { name: 'Quarterly school fees', fromAccountId: 'a1000000-0000-4000-8000-000000000002', toAccountId: SAVINGS,
        instructionType: 'FIXED', priority: 'HIGH', recurrenceType: 'PERIODIC_RECURRENCE', recurrenceFrequency: 3,
        amount: 250000, validFrom: '2027-01-01', validTill: '2027-12-31' }, { exact: true });
  });

  test('Edit sends the instruction back whole, with the change', async ({ page }, info) => {
    await openScreen(page, '/admin/standing-instructions', theme(info));
    await page.getByTitle('Edit').first().click();
    const m = modal(page, 'Edit Standing Instruction');
    await m.getByPlaceholder('0.00').fill('75000');
    await expectRequest(page, 'PUT', '/api/v1/standinginstructions/5b000000-0000-4000-8000-000000000001', () => footerLast(m).click(),
      { name: 'Monthly savings sweep', fromAccountId: 'a1000000-0000-4000-8000-000000000002', toAccountId: SAVINGS,
        instructionType: 'FIXED', priority: 'MEDIUM', recurrenceType: 'PERIODIC_RECURRENCE', recurrenceFrequency: 1,
        amount: 75000, validFrom: '2026-01-01', validTill: '2027-12-31' }, { exact: true });
  });

  test('Disable, Enable and Delete', async ({ page }, info) => {
    await openScreen(page, '/admin/standing-instructions', theme(info));
    await page.getByTitle('Disable').click();
    await expectRequest(page, 'POST', '/api/v1/standinginstructions/5b000000-0000-4000-8000-000000000001',
      () => footerLast(modal(page, 'Disable Instruction')).click(), {}, { exact: true, query: { command: 'disable' } });

    await openScreen(page, '/admin/standing-instructions', theme(info));
    await page.getByTitle('Enable').click();
    await expectRequest(page, 'POST', '/api/v1/standinginstructions/5b000000-0000-4000-8000-000000000002',
      () => footerLast(modal(page, 'Enable Instruction')).click(), {}, { exact: true, query: { command: 'enable' } });

    await openScreen(page, '/admin/standing-instructions', theme(info));
    await page.getByTitle('Delete').first().click();
    const request = await expectRequest(page, 'DELETE', '/api/v1/standinginstructions/5b000000-0000-4000-8000-000000000001',
      () => footerLast(modal(page, 'Delete Instruction')).click());
    expect(request.postData()).toBeNull();
    expect(new URL(request.url()).search).toBe('');
  });
});

test.describe('3b-4 looks', () => {
  test('teller detail with the Cash In dialog open', async ({ page }, info) => {
    await openScreen(page, `/operations/teller/${TELLER}`, theme(info));
    await openTheSession(page);
    await page.getByRole('button', { name: /Cash In/ }).click();
    await expect(modal(page, 'Cash In')).toBeVisible();
    await expect(page).toHaveScreenshot('teller-cash-in-modal.png', { fullPage: true });
  });

  test('a manual journal entry being written', async ({ page }, info) => {
    await openScreen(page, '/accounting/journal-entries', theme(info));
    await page.getByRole('button', { name: /New Manual Entry/ }).click();
    const m = modal(page, 'New Manual Journal Entry');
    await expect(m.locator('input.mono')).toHaveValue('NGN');
    await m.locator('.entry-line__account').nth(0).selectOption('91000000-0000-4000-8000-000000000010');
    await m.locator('.entry-line__amount').nth(0).fill('75000');
    await m.locator('.entry-line__account').nth(2).selectOption('91000000-0000-4000-8000-000000000015');
    await m.locator('.entry-line__amount').nth(2).fill('75000');
    await expect(page).toHaveScreenshot('journal-manual-entry-modal.png', { fullPage: true });
  });

  test('a standing instruction being edited', async ({ page }, info) => {
    await openScreen(page, '/admin/standing-instructions', theme(info));
    await page.getByTitle('Edit').first().click();
    await expect(modal(page, 'Edit Standing Instruction')).toBeVisible();
    await expect(page).toHaveScreenshot('standing-instruction-modal.png', { fullPage: true });
  });
});
