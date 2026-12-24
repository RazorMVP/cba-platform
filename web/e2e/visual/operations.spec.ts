import AxeBuilder from '@axe-core/playwright';
import { expect, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { FIXED_NOW, openScreen, settleAnimations } from './screen';

/**
 * Restyle wave 3a (plan docs/plans/2026-12-16-restyle-phase-3-screens.md) — what the converted
 * operations screens do, in the shipped build and both looks. Screenshots (visual.spec.ts) cover
 * how they look.
 *
 * Customers list (3a-1): the grid is labelled; search and the KYC tabs go to the server as
 * `search` / `kycStatus` on page 0; Enter on a row opens that customer.
 *
 * Customer detail (3a-2): each command posts exactly what it posted before the conversion. These
 * tests were added on the unchanged screen (commit A) and pass unchanged after it, so their
 * selectors are ones both versions share: button text, placeholders, the last matching button
 * (a dialog's own button sits after the page's in the DOM, and after conversion the page behind
 * an open dialog is hidden from the accessibility tree).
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
    // The whole customer number, not its first 8 characters (the slice binds only the UUID fallback).
    await expect(grid).toContainText('CUST-000101');
  });

  test('a search goes to the server, from page 0', async ({ page }, info) => {
    await openScreen(page, '/operations/customers', theme(info));
    const request = nextCustomers(page);
    // Names are encrypted; the server matches them through a blind index (cont. 98), so the screen
    // sends what was typed, accents included, and the backend normalises it.
    await page.getByRole('textbox', { name: 'Search by name or customer number' }).fill('Adébáyọ̀ oka');
    // The suite freezes Date.now() (setFixedTime), and RxJS debounceTime measures the quiet
    // period with it: move the frozen clock past the 300 ms so the search goes out.
    await page.clock.setFixedTime(new Date(FIXED_NOW.getTime() + 1_000));
    const params = new URL((await request).url()).searchParams;
    expect(params.get('search')).toBe('Adébáyọ̀ oka');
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

const CUSTOMER = 'c1000000-0000-4000-8000-000000000001'; // Adaeze Okonkwo, ACTIVE

test.describe('customer detail (3a-2)', () => {
  test('Withdraw posts the reason, nothing else', async ({ page }, info) => {
    await openScreen(page, `/operations/customers/${CUSTOMER}`, theme(info));
    await page.getByRole('button', { name: 'Withdraw', exact: true }).first().click();
    await page.getByPlaceholder('e.g. Customer requested cancellation').fill('Customer moved abroad');
    await expectRequest(
      page, 'POST', `/api/v1/customers/${CUSTOMER}`,
      () => page.getByRole('button', { name: 'Withdraw', exact: true }).last().click(),
      { reason: 'Customer moved abroad' },
      { exact: true, query: { command: 'withdraw' } },
    );
  });

  test('Propose Transfer posts the office and the note', async ({ page }, info) => {
    await openScreen(page, `/operations/customers/${CUSTOMER}`, theme(info));
    await page.getByRole('button', { name: /^(swap_horiz )?Transfer$/ }).click();
    await page.getByRole('button', { name: /Propose Transfer$/ }).first().click();
    await page.getByPlaceholder('xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx').fill('0f000000-0000-4000-8000-000000000003');
    await page.getByPlaceholder('Reason for transfer').fill('Relocating to Abuja');
    await expectRequest(
      page, 'POST', `/api/v1/customers/${CUSTOMER}`,
      () => page.getByRole('button', { name: /Propose Transfer$/ }).last().click(),
      { destinationOfficeId: '0f000000-0000-4000-8000-000000000003', transferNote: 'Relocating to Abuja' },
      { exact: true, query: { command: 'proposeTransfer' } },
    );
  });

  // Added with the path fix (commit B): before it, the screen posted to /api/v1/api/v1/pockets.
  test('New Pocket posts the customer, name and no accounts', async ({ page }, info) => {
    await openScreen(page, `/operations/customers/${CUSTOMER}`, theme(info));
    await page.getByRole('button', { name: /^(folder_open )?Pockets$/ }).click();
    await page.getByRole('button', { name: /New Pocket$/ }).click();
    await page.getByPlaceholder('e.g. Holiday Fund').fill('School fees');
    await expectRequest(
      page, 'POST', '/api/v1/pockets',
      () => page.getByRole('button', { name: 'Create Pocket' }).click(),
      { customerId: CUSTOMER, name: 'School fees', description: null, accountIds: [] },
      { exact: true },
    );
  });

  test('Add Customer posts the required fields only', async ({ page }, info) => {
    await openScreen(page, '/operations/customers/new', theme(info));
    await page.getByPlaceholder('e.g. Amara').fill('Amara');
    await page.getByPlaceholder('e.g. Osei').fill('Osei');
    await page.getByPlaceholder('amara.osei@example.com').fill('amara.osei@example.com');
    await expectRequest(
      page, 'POST', '/api/v1/customers',
      () => page.getByRole('button', { name: /Save Customer/ }).click(),
      { firstName: 'Amara', lastName: 'Osei', email: 'amara.osei@example.com' },
      { exact: true },
    );
  });

  test('dialogs are labelled, Esc closes, focus goes back to the button (after conversion)', async ({ page }, info) => {
    await openScreen(page, `/operations/customers/${CUSTOMER}`, theme(info));
    const opener = page.getByRole('button', { name: 'Withdraw', exact: true });
    await opener.click();
    const withdraw = page.getByRole('dialog', { name: 'Withdraw Customer' });
    await expect(withdraw).toBeVisible();
    await expect(withdraw.getByRole('textbox', { name: 'Reason (optional)' })).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(withdraw).toHaveCount(0);
    await expect(opener).toBeFocused();
    // Closing a customer can't be undone: an alertdialog.
    await page.getByRole('button', { name: 'Close', exact: true }).click();
    await expect(page.getByRole('alertdialog', { name: 'Close Customer Account' })).toBeVisible();
  });

  test('looks right with the Withdraw dialog open', async ({ page }, info) => {
    await openScreen(page, `/operations/customers/${CUSTOMER}`, theme(info));
    await page.getByRole('button', { name: 'Withdraw', exact: true }).first().click();
    await expect(page.getByPlaceholder('e.g. Customer requested cancellation')).toBeVisible();
    await expect(page).toHaveScreenshot('customer-detail-withdraw-dialog.png');
  });
});

/**
 * List filters reach the server (cont. 96, PR 3a-3a). The backend ignored them until then, and
 * these fixtures answer every query the same way, so the check is on the request the build sends;
 * ListFiltersIT (backend) proves the server honours it.
 */
test.describe('list filters go to the server (3a-3a)', () => {
  /** Every GET to `path` from now on, including the ones the screen makes while it loads. */
  function collect(page: Page, path: string): URLSearchParams[] {
    const seen: URLSearchParams[] = [];
    page.on('request', (r) => {
      const url = new URL(r.url());
      if (r.method() === 'GET' && url.pathname === path) seen.push(url.searchParams);
    });
    return seen;
  }
  const pick = (seen: URLSearchParams[], key: string) =>
    seen.filter((p) => p.get('size') === '1').map((p) => p.get(key)).sort();

  test('customers: each KYC card counts its status with a size-1 request', async ({ page }, info) => {
    const seen = collect(page, '/api/v1/customers');
    await openScreen(page, '/operations/customers', theme(info));
    expect(pick(seen, 'kycStatus')).toEqual(['ACTIVE', 'CLOSED', 'PENDING_KYC', 'SUSPENDED']);
  });

  test('accounts: a type tab sends accountType, from page 0', async ({ page }, info) => {
    await openScreen(page, '/operations/accounts', theme(info));
    const request = page.waitForRequest((r) => r.method() === 'GET' && new URL(r.url()).pathname === '/api/v1/accounts');
    await page.getByRole('button', { name: 'Checking', exact: true }).click();
    const params = new URL((await request).url()).searchParams;
    expect(params.get('accountType')).toBe('CHECKING');
    expect(params.get('page')).toBe('0');
    expect(params.has('customerId')).toBe(false);
  });

  test('loans: each pipeline stage counts its status with a size-1 request', async ({ page }, info) => {
    const seen = collect(page, '/api/v1/loans');
    await openScreen(page, '/operations/loans', theme(info));
    expect(pick(seen, 'status')).toEqual(
      ['ACTIVE', 'APPROVED', 'CLOSED_OBLIGATIONS_MET', 'IN_ARREARS', 'SUBMITTED', 'UNDER_REVIEW']);
  });

  test("customer detail: the Loans tab asks for this customer's loans only", async ({ page }, info) => {
    const seen = collect(page, '/api/v1/loans');
    await openScreen(page, '/operations/customers/c1000000-0000-4000-8000-000000000001', theme(info));
    await page.getByRole('button', { name: 'Loans', exact: true }).click();
    await expect.poll(() => seen.length).toBeGreaterThan(0);
    expect(seen.map((p) => p.get('customerId'))).toEqual(seen.map(() => 'c1000000-0000-4000-8000-000000000001'));
  });
});

/**
 * 3a-3b. Loan detail is a money screen (phase 3 rule 2): only its amounts' currency and two labels
 * change, so its write actions must post byte for byte what they posted before. Added on the
 * unchanged screens (commit A); they pass unchanged after the conversion.
 */
const LOAN = 'd1000000-0000-4000-8000-000000000002';

test.describe('loan detail and teller list write actions (3a-3b)', () => {
  test('Record Repayment posts amount, date and method only', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${LOAN}`, theme(info));
    await page.getByRole('button', { name: /Record Repayment$/ }).first().click();
    await page.getByPlaceholder('0.00').fill('125000');
    await expectRequest(
      page, 'POST', `/api/v1/loans/${LOAN}/repayments`,
      () => page.getByRole('button', { name: 'Record Payment' }).click(),
      { amount: 125000, paymentDate: '2026-12-15', paymentMethod: 'ACCOUNT' },
      { exact: true },
    );
  });

  test('Add Charge posts the definition, amount and no due date', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${LOAN}`, theme(info));
    await page.getByRole('button', { name: /^(receipt )?Charges$/ }).click();
    await page.getByRole('button', { name: /Add Charge$/ }).first().click();
    // A FLAT charge (L.2: …001, a 1% charge, is calculated by the backend and refuses a typed amount — see below).
    await page.locator('select').filter({ hasText: '— Select a charge —' })
      .selectOption('c4000000-0000-4000-8000-000000000002');
    await page.getByPlaceholder('0.00').fill('2500');
    await expectRequest(
      page, 'POST', `/api/v1/loans/${LOAN}/charges`,
      () => page.getByRole('button', { name: 'Add Charge', exact: true }).last().click(),
      { chargeDefinitionId: 'c4000000-0000-4000-8000-000000000002', amount: 2500, dueDate: null },
      { exact: true },
    );
  });

  test('New Teller posts name, branch and today (Lagos)', async ({ page }, info) => {
    await openScreen(page, '/operations/teller', theme(info));
    await page.getByRole('button', { name: /New Teller$/ }).click();
    await page.getByPlaceholder('e.g. Counter 1 — Main Branch').fill('Counter 4 — Ikeja');
    await page.getByPlaceholder('e.g. 001').fill('014');
    await expectRequest(
      page, 'POST', '/api/v1/tellers',
      () => page.getByRole('button', { name: /Create Teller$/ }).last().click(),
      { name: 'Counter 4 — Ikeja', branchCode: '014', startDate: '2026-12-15' },
      { exact: true },
    );
  });
});

test.describe('loans list sheet and New Teller dialog (3a-3b)', () => {
  const loanSheet = (page: Page) => page.getByRole('dialog', { name: 'Loan LN-000102' });
  const tellerDialog = (page: Page) => page.getByRole('dialog', { name: 'New Teller Desk' });
  const overlayAxe = async (page: Page) => {
    await settleAnimations(page);
    return new AxeBuilder({ page })
      .include('.cdk-overlay-container') // the overlay only; the page behind is a11y.spec's
      .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
      .analyze();
  };
  /**
   * Overlay findings, less one known v1 one: the shared app-status-badge's colours fail contrast in
   * v1 on every screen (production's look until phase 4; PR 3.0 fixed them in v2, where this must
   * be zero). Anything else — in either look — fails.
   */
  const findings = (v: Awaited<ReturnType<typeof overlayAxe>>['violations'], look: string) =>
    v.flatMap((x) => x.nodes.map((n) => `${x.id} | ${n.target.join(' ')}`))
      .filter((f) => !(look === 'v1' && /^color-contrast \| .*app-status-badge > \.badge--\w+\.badge/.test(f)));

  async function openLoan(page: Page, info: { project: { metadata: Record<string, unknown> } }) {
    await openScreen(page, '/operations/loans', theme(info));
    const cell = page.locator('[row-index="1"] [role="gridcell"]').first();
    await cell.focus();
    await page.keyboard.press('Enter');
    await expect(loanSheet(page)).toBeVisible();
    await expect(loanSheet(page).getByText('Repayment Schedule')).toBeVisible();
    return cell;
  }

  test('Enter on a loan opens its sheet; Esc closes it and focus goes back to the row', async ({ page }, info) => {
    const cell = await openLoan(page, info);
    await expect(loanSheet(page).getByText('Loan in Arrears')).toBeVisible();
    await expect(loanSheet(page)).not.toContainText('$');
    await expect(loanSheet(page).getByRole('link', { name: 'Record Repayment →' }))
      .toHaveAttribute('href', '/operations/loans/d1000000-0000-4000-8000-000000000002');
    await page.keyboard.press('Escape');
    await expect(loanSheet(page)).toHaveCount(0);
    await expect(cell).toBeFocused();
  });

  test('the loan sheet looks right open and has no accessibility findings', async ({ page }, info) => {
    await openLoan(page, info);
    expect(findings((await overlayAxe(page)).violations, theme(info))).toEqual([]);
    await expect(page).toHaveScreenshot('loans-list-sheet.png');
  });

  test('the New Teller dialog looks right open and has no accessibility findings', async ({ page }, info) => {
    await openScreen(page, '/operations/teller', theme(info));
    await page.getByRole('button', { name: /New Teller$/ }).click();
    await expect(tellerDialog(page)).toBeVisible();
    await expect(tellerDialog(page).getByLabel('Start Date')).toHaveValue('15/12/2026');
    expect(findings((await overlayAxe(page)).violations, theme(info))).toEqual([]);
    await expect(page).toHaveScreenshot('teller-list-create-dialog.png');
  });
});

/**
 * GL posting PR 3d — a term deposit's own actions. Money screen: each request body is checked byte for byte.
 * The fixture is a running NGN term deposit (0123456790) paid to 0123456781 at maturity.
 */
const TERM_DEPOSIT = 'a1000000-0000-4000-8000-0000000000f1';
const SAVINGS = 'a1000000-0000-4000-8000-000000000001'; // 0123456781, the customer's NGN savings

test.describe('term deposit (GL PR 3d)', () => {
  test('a running deposit is locked: no Deposit/Withdraw/Close, but Close early', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${TERM_DEPOSIT}`, theme(info));
    const actions = page.locator('.acct-header__actions');
    await expect(actions.getByRole('button', { name: 'Close early' })).toBeVisible();
    await expect(actions.getByRole('button', { name: /Deposit|Withdraw/ })).toHaveCount(0);
    await expect(page.locator('.term-card')).toContainText('Pay everything to another account');
    await expect(page.locator('.term-card')).toContainText('0123456781');
  });

  test('Close early shows the quote and posts the reason and payout account, nothing else', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${TERM_DEPOSIT}`, theme(info));
    await page.locator('.acct-header__actions').getByRole('button', { name: 'Close early' }).click();
    const dialog = page.getByRole('alertdialog', { name: 'Close term deposit early' });
    await expect(dialog).toContainText('Customer receives');
    await expect(dialog).toContainText('NGN 5,225,616.44');
    await dialog.getByRole('combobox', { name: 'Pay to' }).click();
    await page.getByRole('option', { name: /^0123456781/ }).click();
    await dialog.getByRole('textbox', { name: 'Reason' }).fill('Customer needs the funds');
    await expectRequest(
      page, 'POST', `/api/v1/accounts/${TERM_DEPOSIT}`,
      () => dialog.getByRole('button', { name: 'Close early' }).click(),
      { reason: 'Customer needs the funds', targetAccountId: SAVINGS },
      { exact: true, query: { command: 'prematureClose' } },
    );
  });

  test('Change instruction posts the instruction alone when the money stays', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${TERM_DEPOSIT}`, theme(info));
    await page.getByRole('button', { name: 'Change instruction' }).click();
    const dialog = page.getByRole('dialog', { name: 'At maturity' });
    await dialog.getByRole('combobox', { name: 'Instruction' }).click();
    await page.getByRole('option', { name: 'Keep in the deposit' }).click();
    await expectRequest(
      page, 'PUT', `/api/v1/accounts/${TERM_DEPOSIT}/term/maturity-instruction`,
      () => dialog.getByRole('button', { name: 'Save' }).click(),
      { maturityInstruction: 'HOLD' },
      { exact: true },
    );
  });

  test('looks right with the Close early dialog open, and adds no accessibility findings', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${TERM_DEPOSIT}`, theme(info));
    await page.locator('.acct-header__actions').getByRole('button', { name: 'Close early' }).click();
    await expect(page.getByRole('alertdialog', { name: 'Close term deposit early' })).toContainText('Customer receives');
    await expect(page).toHaveScreenshot('account-term-preclose-dialog.png');
    const results = await new AxeBuilder({ page })
      .include('.cdk-overlay-container')
      .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
      .analyze();
    expect(results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`)).toEqual([]);
  });
});

/**
 * Deposit open items P-2 — a fixed deposit that pays its interest monthly to the customer's savings account
 * (0123456781): 251,506.84 paid out by 15 November, and a pre-closure quote that takes back what was paid above the
 * penal rate. The instruction body is checked byte for byte.
 */
const MONTHLY_DEPOSIT = 'a1000000-0000-4000-8000-0000000000f3';

test.describe('term deposit paying interest monthly (deposit open items P-2)', () => {
  test('the Term card counts only what is still owed, and shows the payout', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${MONTHLY_DEPOSIT}`, theme(info));
    const card = page.locator('.term-card');
    // 299,178.08 accrued, 251,506.84 paid out.
    await expect(card).toContainText('NGN 47,671.24');
    await expect(card).toContainText('Monthly to 0123456781');
    await expect(card).toContainText('NGN 251,506.84');
    await expect(card).toContainText('Dec 15, 2026');
  });

  test('Change instruction sends the payout only when it changes', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${MONTHLY_DEPOSIT}`, theme(info));
    await page.getByRole('button', { name: 'Change instruction' }).click();
    const dialog = page.getByRole('dialog', { name: 'At maturity' });
    await dialog.getByRole('combobox', { name: 'Pay interest' }).click();
    await page.getByRole('option', { name: 'Every 3 months' }).click();
    await expectRequest(
      page, 'PUT', `/api/v1/accounts/${MONTHLY_DEPOSIT}/term/maturity-instruction`,
      () => dialog.getByRole('button', { name: 'Save' }).click(),
      { maturityInstruction: 'HOLD', interestPayout: 'QUARTERLY', interestPayoutAccountId: SAVINGS },
      { exact: true },
    );
  });

  test('Close early shows what was already paid out and the tax given back; no accessibility findings', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${MONTHLY_DEPOSIT}`, theme(info));
    await page.locator('.acct-header__actions').getByRole('button', { name: 'Close early' }).click();
    const dialog = page.getByRole('alertdialog', { name: 'Close term deposit early' });
    await expect(dialog).toContainText('Already paid out');
    await expect(dialog).toContainText('NGN 82.20');
    await expect(dialog).toContainText('NGN 4,999,260.29');
    await expect(page).toHaveScreenshot('account-term-monthly-preclose-dialog.png');
    const results = await new AxeBuilder({ page })
      .include('.cdk-overlay-container')
      .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
      .analyze();
    expect(results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`)).toEqual([]);
  });
});


/**
 * GL posting PR 3e-2 — a recurring deposit (0123456791): NGN 50,000 a month for 12 months from 15 Aug 2026,
 * three paid, November's missed, December's due on the suite's day. Money screen: the body is checked byte for byte.
 */
const RECURRING_DEPOSIT = 'a1000000-0000-4000-8000-0000000000f2';

test.describe('recurring deposit (GL PR 3e-2)', () => {
  test('the Term card shows the instalments; Pay instalment, no Deposit/Withdraw', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${RECURRING_DEPOSIT}`, theme(info));
    const actions = page.locator('.acct-header__actions');
    await expect(actions.getByRole('button', { name: 'Pay instalment' })).toBeVisible();
    await expect(actions.getByRole('button', { name: /Deposit|Withdraw/ })).toHaveCount(0);
    await expect(page.locator('.term-card')).toContainText('3 of 12 paid');
    await expect(page.locator('.term-card')).toContainText('NGN 50,000.00 overdue');
  });

  test('looks right on the Schedule tab, with the missed instalment marked', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${RECURRING_DEPOSIT}`, theme(info));
    await page.getByRole('button', { name: /Schedule/ }).click();
    const table = page.getByRole('table', { name: 'Instalment schedule' });
    await expect(table.locator('tbody tr')).toHaveCount(12);
    await expect(table.locator('tbody tr').nth(3)).toContainText('Missed');
    await expect(page).toHaveScreenshot('account-recurring-schedule.png');
  });

  test("Pay instalment posts the amount and the customer's account, nothing else", async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${RECURRING_DEPOSIT}`, theme(info));
    await page.locator('.acct-header__actions').getByRole('button', { name: 'Pay instalment' }).click();
    const dialog = page.getByRole('dialog', { name: 'Pay instalment' });
    await expect(dialog.getByRole('spinbutton', { name: 'Amount' })).toHaveValue('50000');
    await dialog.getByRole('spinbutton', { name: 'Amount' }).fill('100000');
    await dialog.getByRole('combobox', { name: 'Account' }).click();
    await page.getByRole('option', { name: /^0123456781/ }).click();
    await expectRequest(
      page, 'POST', `/api/v1/accounts/${RECURRING_DEPOSIT}`,
      () => dialog.getByRole('button', { name: 'Pay instalment' }).click(),
      { amount: 100000, fundingAccountId: SAVINGS },
      { exact: true, query: { command: 'payInstalment' } },
    );
  });

  test('looks right with the Pay instalment dialog open, and adds no accessibility findings', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${RECURRING_DEPOSIT}`, theme(info));
    await page.locator('.acct-header__actions').getByRole('button', { name: 'Pay instalment' }).click();
    await expect(page.getByRole('dialog', { name: 'Pay instalment' })).toContainText('One instalment is');
    await expect(page).toHaveScreenshot('account-recurring-instalment-dialog.png');
    const results = await new AxeBuilder({ page })
      .include('.cdk-overlay-container')
      .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
      .analyze();
    expect(results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`)).toEqual([]);
  });
});

/**
 * Deposit open items W-2 — savings interest accrues nightly and is credited, net of withholding tax, at the end of
 * the posting period. The savings account (0123456781) owes NGN 8,632.6066 to 14 Dec, credited on 31 Dec.
 */
test.describe('savings interest (deposit open items W-2)', () => {
  test('the Interest tab shows what is owed and when it is credited', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${SAVINGS}`, theme(info));
    await page.getByRole('button', { name: 'Interest' }).click();
    await expect(page.locator('.interest-owed')).toContainText('credited at the end of each month');
    await expect(page).toHaveScreenshot('account-savings-interest.png');
  });

  test('Post interest shows gross, tax and net, and posts the command alone', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${SAVINGS}`, theme(info));
    await page.getByRole('button', { name: 'Interest' }).click();
    await page.getByRole('button', { name: 'Post Interest' }).click();
    const dialog = page.getByRole('dialog', { name: 'Post interest' });
    await expect(dialog).toContainText('Customer receives');
    await expectRequest(
      page, 'POST', `/api/v1/accounts/${SAVINGS}`,
      () => dialog.getByRole('button', { name: 'Credit interest' }).click(),
      {},
      { exact: true, query: { command: 'postInterest' } },
    );
  });

  test('looks right with the Post interest dialog open, and adds no accessibility findings', async ({ page }, info) => {
    await openScreen(page, `/operations/accounts/${SAVINGS}`, theme(info));
    await page.getByRole('button', { name: 'Interest' }).click();
    await page.getByRole('button', { name: 'Post Interest' }).click();
    await expect(page.getByRole('dialog', { name: 'Post interest' })).toContainText('Customer receives');
    await expect(page).toHaveScreenshot('account-savings-post-interest-dialog.png');
    const results = await new AxeBuilder({ page })
      .include('.cdk-overlay-container')
      .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
      .analyze();
    expect(results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`)).toEqual([]);
  });

  test('the customer can be exempted from withholding tax: the request carries the flag alone', async ({ page }, info) => {
    await openScreen(page, `/operations/customers/${CUSTOMER}`, theme(info));
    await page.locator('.wht-change').click();
    const dialog = page.getByRole('dialog', { name: 'Exempt from withholding tax' });
    await expect(dialog).toContainText('Keep the evidence');
    await expect(page).toHaveScreenshot('customer-withholding-tax-dialog.png');
    const results = await new AxeBuilder({ page })
      .include('.cdk-overlay-container')
      .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
      .analyze();
    expect(results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`)).toEqual([]);
    await expectRequest(
      page, 'PUT', `/api/v1/customers/${CUSTOMER}/withholding-tax-exemption`,
      () => dialog.getByRole('button', { name: 'Exempt customer' }).click(),
      { exempt: true },
      { exact: true },
    );
  });
});

/**
 * Deposit open items R — New Account asks the backend for the rate a term deposit would book as its amount and term
 * are filled in: from the product's rate chart in force today (fixture: 12.5 % from "2026 rate sheet").
 */
const FIXED_12 = 'f2000000-0000-4000-8000-0000000000f1';

test.describe('New Account rate (deposit open items R)', () => {
  test('shows the rate the deposit would book, once amount and term are known', async ({ page }, info) => {
    await openScreen(page, '/operations/accounts/new', theme(info));
    await page.getByRole('combobox', { name: /Deposit Product/ }).selectOption(FIXED_12);
    const fieldset = page.locator('.term-fieldset');
    await expect(fieldset).toContainText('Enter the amount and term to see the rate this deposit books.');

    const quote = page.waitForRequest(
      (r) => r.method() === 'GET' && new URL(r.url()).pathname === `/api/v1/deposit-products/${FIXED_12}/rate`);
    await page.getByRole('spinbutton', { name: /Deposit amount/ }).fill('5000000');
    await page.getByRole('spinbutton', { name: /^Term/ }).fill('12');
    await page.getByRole('spinbutton', { name: /^Term/ }).press('Tab');
    expect(Object.fromEntries(new URL((await quote).url()).searchParams))
      .toEqual({ amount: '5000000', period: '12', periodType: 'MONTHS' });
    await expect(fieldset).toContainText('Rate booked: 12.50% a year, from rate chart “2026 rate sheet”.');
    await expect(fieldset).toHaveScreenshot('account-new-rate.png');
  });
});

test.describe('loan detail: Add Charge (L.2)', () => {
  const LOAN = 'd1000000-0000-4000-8000-000000000002';
  const PROCESSING_FEE = 'c4000000-0000-4000-8000-000000000001'; // 1% of the loan amount
  const LATE_PENALTY = 'c4000000-0000-4000-8000-000000000002'; // FLAT NGN 5,000

  test('a percentage charge is sent with no amount (the backend calculates it); a flat one with its amount', async ({ page }, info) => {
    await openScreen(page, `/operations/loans/${LOAN}`, theme(info));
    await page.getByRole('button', { name: /Charges/ }).first().click();
    await page.getByRole('button', { name: /Add Charge/ }).click();
    const modal = page.locator('.modal').filter({ hasText: 'Add Charge' });

    // Before L.2 the form prefilled the definition's 1 (the percentage) and sent it as NGN 1.00.
    await modal.locator('select').selectOption(PROCESSING_FEE);
    await expect(modal.getByText('1% of the loan amount')).toBeVisible();
    await expect(modal.getByRole('spinbutton')).toHaveCount(0);
    await expectRequest(
      page,
      'POST',
      `/api/v1/loans/${LOAN}/charges`,
      () => modal.getByRole('button', { name: 'Add Charge' }).click(),
      { chargeDefinitionId: PROCESSING_FEE, dueDate: null },
      { exact: true },
    );

    await modal.locator('select').selectOption(LATE_PENALTY);
    await expect(modal.getByRole('spinbutton')).toHaveValue('5000');
    await expectRequest(
      page,
      'POST',
      `/api/v1/loans/${LOAN}/charges`,
      () => modal.getByRole('button', { name: 'Add Charge' }).click(),
      { chargeDefinitionId: LATE_PENALTY, amount: 5000, dueDate: null },
      { exact: true },
    );
  });
});
