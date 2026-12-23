import { expect, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

/**
 * Restyle wave 3b-1 (plan docs/plans/2026-12-23-restyle-wave-3b-money-screens.md, decision 3b-D1): account detail is a
 * money screen, restyled skin only. Every write that moves money or restricts funds is checked here on the request
 * it sends, byte for byte, query included. The tests were added on the unchanged screen (commit A) and pass unchanged
 * after the restyle (commit B), so their selectors are ones both versions share: header button names, a modal found
 * by its title, placeholders, the modal's last footer button.
 *
 * Pinned elsewhere, also byte for byte: Post interest, Close early, Change instruction, Pay instalment
 * (operations.spec.ts).
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const SAVINGS = 'a1000000-0000-4000-8000-000000000001'; // 0123456781, ACTIVE, NGN 1,250,400.50
const SUBMITTED = 'a1000000-0000-4000-8000-0000000000b1';
const APPROVED = 'a1000000-0000-4000-8000-0000000000b2';
const FROZEN = 'a1000000-0000-4000-8000-0000000000b3';
const DORMANT = 'a1000000-0000-4000-8000-0000000000b4';
const APPROVED_FD = 'a1000000-0000-4000-8000-0000000000b5'; // fixed deposit, not yet funded
const WITH_HOLD = 'a1000000-0000-4000-8000-0000000000b6'; // one ACTIVE hold of NGN 150,000
const HOLD = 'e6000000-0000-4000-8000-000000000001';

const header = (page: Page) => page.locator('.acct-header__actions');
const modal = (page: Page, title: string) => page.locator('.modal').filter({ hasText: title });
const confirm = (page: Page, title: string) => modal(page, title).locator('.modal__footer button').last();

test.describe('account detail: every money write, byte for byte (3b-1)', () => {
  test('Deposit sends the amount and description in the query, an empty body', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${SAVINGS}`, theme(info));
    await header(page).getByRole('button', { name: /Deposit/ }).click();
    const m = modal(page, 'Deposit Funds');
    await m.getByPlaceholder('0.00').fill('25000.5');
    await m.getByPlaceholder('e.g. Cash deposit — counter').fill('Cash at counter 3');
    await expectRequest(page, 'POST', `/api/v1/accounts/${SAVINGS}/deposit`, () => confirm(page, 'Deposit Funds').click(),
      {}, { exact: true, query: { amount: '25000.5', description: 'Cash at counter 3' } });
  });

  test('Withdraw without a description sends the amount alone', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${SAVINGS}`, theme(info));
    await header(page).getByRole('button', { name: /Withdraw/ }).click();
    const m = modal(page, 'Withdraw Funds');
    await m.getByPlaceholder('0.00').fill('10000');
    await expectRequest(page, 'POST', `/api/v1/accounts/${SAVINGS}/withdraw`, () => confirm(page, 'Withdraw Funds').click(),
      {}, { exact: true, query: { amount: '10000' } });
  });

  test('Freeze, Unfreeze and Close set the status in the query', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${SAVINGS}`, theme(info));
    await header(page).getByRole('button', { name: /Freeze/ }).click();
    await expectRequest(page, 'PUT', `/api/v1/accounts/${SAVINGS}/status`, () => confirm(page, 'Freeze Account').click(),
      {}, { exact: true, query: { status: 'FROZEN' } });

    await openScreen(page, `/operations/accounts/${SAVINGS}`, theme(info));
    await header(page).getByRole('button', { name: /^.*Close$/ }).click();
    await expectRequest(page, 'PUT', `/api/v1/accounts/${SAVINGS}/status`, () => confirm(page, 'Close Account').click(),
      {}, { exact: true, query: { status: 'CLOSED' } });

    await openScreen(page, `/operations/accounts/${FROZEN}`, theme(info));
    await header(page).getByRole('button', { name: /Unfreeze/ }).click();
    await expectRequest(page, 'PUT', `/api/v1/accounts/${FROZEN}/status`, () => confirm(page, 'Unfreeze Account').click(),
      {}, { exact: true, query: { status: 'ACTIVE' } });
  });

  test('Place hold sends amount, reason and expiry date', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${SAVINGS}`, theme(info));
    await page.getByRole('button', { name: /Holds/ }).first().click();
    await page.getByRole('button', { name: /Place Hold/ }).first().click();
    const m = modal(page, 'Place Funds Hold');
    await m.getByPlaceholder('0.00').fill('2500');
    await m.getByPlaceholder('e.g. Pending court order').fill('Court order 4471');
    await m.locator('input[type="date"]').fill('2027-01-31');
    await expectRequest(page, 'POST', `/api/v1/accounts/${SAVINGS}/holds`, () => confirm(page, 'Place Funds Hold').click(),
      { amount: 2500, reason: 'Court order 4471', expiryDate: '2027-01-31' }, { exact: true });
  });

  test('Release hold deletes that hold, with no body', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${WITH_HOLD}`, theme(info));
    await page.getByRole('button', { name: /Holds/ }).first().click();
    await page.getByRole('button', { name: 'Release' }).click();
    const request = await expectRequest(page, 'DELETE', `/api/v1/accounts/${WITH_HOLD}/holds/${HOLD}`,
      () => confirm(page, 'Release Hold').click());
    expect(request.postData()).toBeNull();
    expect(new URL(request.url()).search).toBe('');
  });

  test('Activate an approved savings account sends an empty body', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${APPROVED}`, theme(info));
    await header(page).getByRole('button', { name: /Activate/ }).click();
    await expectRequest(page, 'POST', `/api/v1/accounts/${APPROVED}`, () => confirm(page, 'Activate Account').click(),
      {}, { exact: true, query: { command: 'activate' } });
  });

  test("Activate a fixed deposit funds it from the customer's account, nothing else", async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${APPROVED_FD}`, theme(info));
    await header(page).getByRole('button', { name: /Activate/ }).click();
    const dialog = page.getByRole('dialog', { name: 'Activate term deposit' });
    await dialog.getByRole('combobox', { name: 'Account' }).click();
    await page.getByRole('option', { name: /^0123456781/ }).click();
    await expectRequest(page, 'POST', `/api/v1/accounts/${APPROVED_FD}`,
      () => dialog.getByRole('button', { name: 'Fund and activate' }).click(),
      { fundingAccountId: SAVINGS }, { exact: true, query: { command: 'activate' } });
  });

  test('Approve, Reject and Reactivate send the command and an empty body', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${SUBMITTED}`, theme(info));
    await header(page).getByRole('button', { name: /Approve/ }).click();
    await expectRequest(page, 'POST', `/api/v1/accounts/${SUBMITTED}`, () => confirm(page, 'Approve Account').click(),
      {}, { exact: true, query: { command: 'approve' } });

    await openScreen(page, `/operations/accounts/${SUBMITTED}`, theme(info));
    await header(page).getByRole('button', { name: /Reject/ }).click();
    await expectRequest(page, 'POST', `/api/v1/accounts/${SUBMITTED}`,
      () => confirm(page, 'Reject Account Application').click(), {}, { exact: true, query: { command: 'reject' } });

    await openScreen(page, `/operations/accounts/${DORMANT}`, theme(info));
    await header(page).getByRole('button', { name: /Reactivate/ }).click();
    await expectRequest(page, 'POST', `/api/v1/accounts/${DORMANT}`, () => confirm(page, 'Reactivate Account').click(),
      {}, { exact: true, query: { command: 'reactivate' } });
  });

  test('looks right with the Deposit modal open', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${SAVINGS}`, theme(info));
    await header(page).getByRole('button', { name: /Deposit/ }).click();
    await modal(page, 'Deposit Funds').getByPlaceholder('0.00').fill('25000.5');
    await expect(page).toHaveScreenshot('account-deposit-modal.png');
  });
});
