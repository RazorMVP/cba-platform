import { expect, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

/**
 * Restyle wave 3b-2 (plan docs/plans/2026-12-23-restyle-wave-3b-money-screens.md, decision 3b-D1): loan detail is a
 * money screen, restyled skin only. Every write that moves money or changes what the borrower owes is checked here on
 * the request it sends, byte for byte, query included; the requests that only record a decision (reschedule, re-aging,
 * notes) are checked on their fields. The tests were added on the unchanged screen (commit A) and pass unchanged after
 * the restyle (commit B), so their selectors are ones both versions share: header button names, a modal found by its
 * title, placeholders, the modal's last footer button.
 *
 * Pinned elsewhere, also byte for byte: Record Repayment from the linked account and Add Charge
 * (operations.spec.ts, 3a-3b and L.2).
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const ARREARS = 'd1000000-0000-4000-8000-000000000002'; // LN-000102, IN_ARREARS, NGN
const SUBMITTED = 'd1000000-0000-4000-8000-0000000000b1';
const APPROVED = 'd1000000-0000-4000-8000-0000000000b2';
const WRITTEN_OFF = 'd1000000-0000-4000-8000-0000000000b3';
const CHARGE = 'c5000000-0000-4000-8000-000000000001'; // Late Payment Penalty, NGN 5,000 outstanding
const RESCHEDULE = 'e7000000-0000-4000-8000-000000000001'; // PENDING
const TODAY = '2026-12-15';

const header = (page: Page) => page.locator('.status-band__actions');
const modal = (page: Page, title: string) => page.locator('.modal').filter({ hasText: title });
const confirm = (page: Page, title: string) => modal(page, title).locator('.modal__footer button').last();
const tab = (page: Page, label: RegExp) => page.locator('.tab-bar').getByRole('button', { name: label });

test.describe('loan detail: every money write, byte for byte (3b-2)', () => {
  test('Record Repayment in cash sends the till session, nothing else', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await header(page).getByRole('button', { name: /Record Repayment/ }).click();
    const m = modal(page, 'Record Repayment');
    await m.getByPlaceholder('0.00').fill('75000.5');
    await m.locator('select').selectOption('CASH');
    await m.getByPlaceholder('Open session receiving the cash').fill(' 5e000000-0000-4000-8000-000000000001 ');
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/repayments`, () => confirm(page, 'Record Repayment').click(),
      { amount: 75000.5, paymentDate: TODAY, paymentMethod: 'CASH', tellerSessionId: '5e000000-0000-4000-8000-000000000001' },
      { exact: true });
  });

  test('Write Off sends reason, board approval and date', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await header(page).getByRole('button', { name: /Write Off/ }).click();
    const m = modal(page, 'Write Off Loan');
    await m.getByPlaceholder(/Customer deceased/).fill('  Debt declared irrecoverable  ');
    await m.getByPlaceholder('e.g. BRD/2026/14').fill('BRD/2026/21');
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/write-off`, () => confirm(page, 'Write Off Loan').click(),
      { reason: 'Debt declared irrecoverable', approvalReference: 'BRD/2026/21', writeOffDate: TODAY }, { exact: true });
  });

  test('Waive Interest sends reason and scope, and date and approval only when given', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await header(page).getByRole('button', { name: /Waive Interest/ }).click();
    let m = modal(page, 'Waive Interest');
    await m.getByPlaceholder(/Customer hardship/).fill('Customer hardship');
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/waive-interest`, () => confirm(page, 'Waive Interest').click(),
      { reason: 'Customer hardship', scope: 'ALL' }, { exact: true });

    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await header(page).getByRole('button', { name: /Waive Interest/ }).click();
    m = modal(page, 'Waive Interest');
    await m.locator('input[type="radio"][value="ACCRUED"]').check();
    await m.locator('input[type="date"]').fill('2026-12-14');
    await m.getByPlaceholder('e.g. CC/2026/07').fill(' CC/2026/09 ');
    await m.getByPlaceholder(/Customer hardship/).fill('Regulatory directive');
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/waive-interest`, () => confirm(page, 'Waive Interest').click(),
      { reason: 'Regulatory directive', scope: 'ACCRUED', waiveDate: '2026-12-14', approvalReference: 'CC/2026/09' },
      { exact: true });
  });

  test('Foreclose shows the quote and sends reason, date and where the money comes from', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await header(page).getByRole('button', { name: /Foreclose/ }).click();
    let m = modal(page, 'Foreclose Loan');
    await expect(m.getByText('NGN 1,589,007.13')).toBeVisible();
    await m.getByPlaceholder(/Continued default/).fill('Continued default');
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/foreclose`, () => confirm(page, 'Foreclose Loan').click(),
      { reason: 'Continued default', foreclosureDate: TODAY, paymentMethod: 'ACCOUNT' }, { exact: true });

    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await header(page).getByRole('button', { name: /Foreclose/ }).click();
    m = modal(page, 'Foreclose Loan');
    await expect(m.getByText('NGN 1,589,007.13')).toBeVisible();
    await m.locator('select').selectOption('CASH');
    await m.getByPlaceholder('Open session receiving the cash').fill('5e000000-0000-4000-8000-000000000001');
    await m.getByPlaceholder(/Continued default/).fill('Settled at the branch');
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/foreclose`, () => confirm(page, 'Foreclose Loan').click(),
      { reason: 'Settled at the branch', foreclosureDate: TODAY, paymentMethod: 'CASH',
        tellerSessionId: '5e000000-0000-4000-8000-000000000001' }, { exact: true });
  });

  test('a charge is paid from the linked account, waived with an empty body, deleted with none', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await tab(page, /Charges$/).click();
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/charges/${CHARGE}/pay`,
      () => page.getByRole('button', { name: 'Pay', exact: true }).click(), { paymentMethod: 'ACCOUNT' }, { exact: true });

    await page.getByRole('button', { name: 'Waive', exact: true }).click();
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/charges/${CHARGE}/waive`,
      () => confirm(page, 'Waive Charge').click(), {}, { exact: true });

    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await tab(page, /Charges$/).click();
    await page.getByTitle('Delete').click();
    const request = await expectRequest(page, 'DELETE', `/api/v1/loans/${ARREARS}/charges/${CHARGE}`,
      () => confirm(page, 'Delete Charge').click());
    expect(request.postData()).toBeNull();
    expect(new URL(request.url()).search).toBe('');
  });

  test('Approve and Reject a submitted loan', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${SUBMITTED}`, theme(info));
    await header(page).getByRole('button', { name: /Approve/ }).click();
    await expectRequest(page, 'PUT', `/api/v1/loans/${SUBMITTED}/approve`, () => confirm(page, 'Approve Loan').click(),
      {}, { exact: true });

    await openScreen(page, `/operations/loans/${SUBMITTED}`, theme(info));
    await header(page).getByRole('button', { name: /Reject/ }).click();
    await modal(page, 'Reject Loan').getByPlaceholder('Enter reason…').fill('Incomplete documents');
    await expectRequest(page, 'PUT', `/api/v1/loans/${SUBMITTED}/reject`, () => confirm(page, 'Reject Loan').click(),
      { reason: 'Incomplete documents' }, { exact: true });
  });

  test('Disburse an approved loan sends an empty body', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${APPROVED}`, theme(info));
    await expectRequest(page, 'PUT', `/api/v1/loans/${APPROVED}/disburse`,
      () => header(page).getByRole('button', { name: /Disburse/ }).click(), {}, { exact: true });
  });

  test('a written-off loan: Record Recovery posts like a repayment; Undo Write-Off posts an empty body', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${WRITTEN_OFF}`, theme(info));
    await header(page).getByRole('button', { name: /Record Recovery/ }).click();
    await modal(page, 'Record Recovery').getByPlaceholder('0.00').fill('40000');
    await expectRequest(page, 'POST', `/api/v1/loans/${WRITTEN_OFF}/repayments`, () => confirm(page, 'Record Recovery').click(),
      { amount: 40000, paymentDate: TODAY, paymentMethod: 'ACCOUNT' }, { exact: true });

    await openScreen(page, `/operations/loans/${WRITTEN_OFF}`, theme(info));
    await header(page).getByRole('button', { name: /Undo Write-Off/ }).click();
    await expectRequest(page, 'POST', `/api/v1/loans/${WRITTEN_OFF}/undo-write-off`,
      () => confirm(page, 'Undo Write-Off').click(), {}, { exact: true });
  });
});

test.describe('loan detail: decisions recorded, not yet applied (3b-2)', () => {
  test('a reschedule request carries the loan and the terms typed; a pending one is approved or rejected by command', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await tab(page, /Reschedule$/).click();
    await page.getByRole('button', { name: /New Request$/ }).click();
    const m = modal(page, 'New Reschedule Request');
    await m.getByPlaceholder('Reason for rescheduling').fill('Salary delayed');
    await m.getByPlaceholder('e.g. 3').fill('3');
    await expectRequest(page, 'POST', '/api/v1/loanreschedule', () => m.locator('.modal__footer button').last().click(),
      { loanId: ARREARS, rescheduleReason: 'Salary delayed', extraTerms: 3, recalculateInterest: true });

    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await tab(page, /Reschedule$/).click();
    await expectRequest(page, 'POST', `/api/v1/loanreschedule/${RESCHEDULE}`, () => page.getByTitle('Approve').click(),
      {}, { query: { command: 'approve' } });
    await expectRequest(page, 'POST', `/api/v1/loanreschedule/${RESCHEDULE}`, () => page.getByTitle('Reject').click(),
      {}, { query: { command: 'reject' } });
  });

  test('a re-aging request carries the frequency and start date; Re-amortize posts to its own path', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await tab(page, /Re-aging$/).click();
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/reamortization`,
      () => page.getByTitle('Recalculate loan schedule').click(), {});

    await page.getByRole('button', { name: /New Re-aging$/ }).click();
    const m = modal(page, 'New Re-aging Request');
    await m.locator('input[type="date"]').fill('2027-01-31');
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/reaging`, () => m.locator('.modal__footer button').last().click(),
      { frequencyType: 'MONTHS', frequency: 1, startDate: '2027-01-31', isPreview: false });
  });

  test('a note carries its text, trimmed', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await tab(page, /Notes$/).click();
    await page.getByRole('button', { name: /Add Note$/ }).click();
    await modal(page, 'Add Note').getByPlaceholder('Enter note…').fill('  Called the borrower  ');
    await expectRequest(page, 'POST', `/api/v1/loans/${ARREARS}/notes`, () => confirm(page, 'Add Note').click(),
      { note: 'Called the borrower' });
  });
});

test.describe('loan detail looks (3b-2)', () => {
  test('looks right with the Record Repayment dialog open', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${ARREARS}`, theme(info));
    await header(page).getByRole('button', { name: /Record Repayment/ }).click();
    await expect(modal(page, 'Record Repayment')).toBeVisible();
    await expect(page).toHaveScreenshot('loan-repayment-modal.png', { fullPage: true });
  });
});
