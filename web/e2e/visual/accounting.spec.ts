import { expect, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

/**
 * Restyle 3c-1b — the accounting screens. Written on the unchanged screens (commit A): every write is pinned byte for
 * byte, and the same bodies must go out after the restyle. Only the steps that reach a button may change with the
 * markup; the bodies may not.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const GL = (n: string) => `91000000-0000-4000-8000-0000000000${n}`;
const INTEREST_RECEIVABLE = GL('12'); // 1101
const INTEREST_INCOME = GL('16'); // 4001
const HEAD_OFFICE = '0f000000-0000-4000-8000-000000000001';
const CASH_AT_TELLER_MAPPING = '42000000-0000-4000-8000-000000000010';
const DRAFT_CRITERIA = '40000000-0000-4000-8000-000000000060';

/** The dialog that is open. */
const dialog = (page: Page) => page.locator('.modal').first();

test.describe('GL accounts (3c-1b)', () => {
  test('New GL Account sends the account as typed', async ({ page }, info) => {
    await openScreen(page, '/accounting/gl-accounts', theme(info));
    await page.getByRole('button', { name: /New GL Account/ }).click();
    const d = dialog(page);
    await d.getByPlaceholder('e.g. 1001').fill('1300');
    await d.getByPlaceholder('e.g. Cash and Cash Equivalents').fill('Treasury Bills');
    await d.getByPlaceholder('Brief description').fill('Federal Government treasury bills held to maturity');
    await expectRequest(
      page, 'POST', '/api/v1/glaccounts',
      () => page.getByRole('button', { name: 'Create Account' }).click(),
      {
        glCode: '1300',
        name: 'Treasury Bills',
        accountType: 'ASSET',
        usage: 'DETAIL',
        manualEntriesAllowed: true,
        description: 'Federal Government treasury bills held to maturity',
      },
      { exact: true },
    );
  });

  test('Edit sends the whole account with the change', async ({ page }, info) => {
    await openScreen(page, '/accounting/gl-accounts', theme(info));
    await page.getByRole('row', { name: /1101/ }).getByTitle('Edit').click();
    await dialog(page).getByPlaceholder('e.g. Cash and Cash Equivalents').fill('Interest Receivable on Loans');
    await expectRequest(
      page, 'PUT', `/api/v1/glaccounts/${INTEREST_RECEIVABLE}`,
      () => page.getByRole('button', { name: 'Save Changes' }).click(),
      {
        glCode: '1101',
        name: 'Interest Receivable on Loans',
        accountType: 'ASSET',
        usage: 'DETAIL',
        manualEntriesAllowed: false,
        description: 'Interest Receivable (asset)',
      },
      { exact: true },
    );
  });

  test('Disable sends the command', async ({ page }, info) => {
    await openScreen(page, '/accounting/gl-accounts', theme(info));
    await expectRequest(
      page, 'POST', `/api/v1/glaccounts/${INTEREST_RECEIVABLE}`,
      () => page.getByRole('row', { name: /1101/ }).getByTitle('Disable').click(),
      {},
      { exact: true, query: { command: 'disable' } },
    );
  });
});

test.describe('financial activity (3c-1b)', () => {
  test('Add Mapping sends the activity and the GL account', async ({ page }, info) => {
    await openScreen(page, '/accounting/financial-activity', theme(info));
    await page.getByRole('button', { name: /Add Mapping/ }).click();
    const d = dialog(page);
    await d.locator('select').nth(0).selectOption('INCOME_FEES');
    await d.locator('select').nth(1).selectOption(INTEREST_INCOME);
    await expectRequest(
      page, 'POST', '/api/v1/financialactivityaccounts',
      () => page.getByRole('button', { name: 'Save' }).click(),
      { financialActivity: 'INCOME_FEES', glAccountId: INTEREST_INCOME },
      { exact: true },
    );
  });

  test('Edit sends the mapping', async ({ page }, info) => {
    await openScreen(page, '/accounting/financial-activity', theme(info));
    await page.getByRole('row', { name: /Cash at Teller/ }).getByTitle('Edit').click();
    await expectRequest(
      page, 'PUT', `/api/v1/financialactivityaccounts/${CASH_AT_TELLER_MAPPING}`,
      () => page.getByRole('button', { name: 'Save' }).click(),
      { financialActivity: 'ASSET_CASH_AT_TELLER', glAccountId: GL('10') },
      { exact: true },
    );
  });

  test('Remove deletes the mapping', async ({ page }, info) => {
    await openScreen(page, '/accounting/financial-activity', theme(info));
    page.once('dialog', (d) => d.accept());
    await expectRequest(
      page, 'DELETE', `/api/v1/financialactivityaccounts/${CASH_AT_TELLER_MAPPING}`,
      () => page.getByRole('row', { name: /Cash at Teller/ }).getByTitle('Remove').click(),
    );
  });
});

test.describe('GL closures (3c-1b)', () => {
  test('Close Period sends office, date and comments in the query', async ({ page }, info) => {
    await openScreen(page, '/accounting/gl-closures', theme(info));
    await page.getByRole('button', { name: /Close Period/ }).click();
    await dialog(page).getByPlaceholder('e.g. End of Q1 2026 close…').fill('December interim close');
    await expectRequest(
      page, 'POST', '/api/v1/glclosures',
      () => dialog(page).getByRole('button', { name: 'Close Period' }).click(),
      {},
      { exact: true, query: { officeId: HEAD_OFFICE, closingDate: '2026-12-15', comments: 'December interim close' } },
    );
  });
});

test.describe('provisioning (3c-1b)', () => {
  const band = (categoryName: string, minAge: number, maxAge: number, provisionPercentage: number) => ({
    categoryName, minAge, maxAge, provisionPercentage, liabilityAccountId: '', expenseAccountId: '',
  });
  const loaded = (n: number, categoryName: string, minAge: number, maxAge: number, provisionPercentage: number) => ({
    id: `40000000-0000-4000-8000-0000000000${n}`,
    categoryName, minAge, maxAge, provisionPercentage,
    liabilityAccountId: null, liabilityAccountCode: null, liabilityAccountName: null,
    expenseAccountId: null, expenseAccountCode: null, expenseAccountName: null,
  });

  test('New Criteria sends the CBN default bands', async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page.getByRole('button', { name: /New Criteria/ }).click();
    await dialog(page).getByPlaceholder('e.g. Standard Loan Loss Provision').fill('SME book');
    await expectRequest(
      page, 'POST', '/api/v1/provisioningcriteria',
      () => page.getByRole('button', { name: 'Create Criteria' }).click(),
      {
        criteriaName: 'SME book',
        definitions: [
          band('PERFORMING', 0, 90, 2), band('SUB_STANDARD', 91, 180, 10),
          band('DOUBTFUL', 181, 360, 50), band('LOST', 361, 99999, 100),
        ],
      },
      { exact: true },
    );
  });

  test('Edit sends the criteria as loaded, without switching it on or off', async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page.locator('.criteria-card', { hasText: '2027 (draft)' }).getByTitle('Edit').click();
    await expectRequest(
      page, 'PUT', `/api/v1/provisioningcriteria/${DRAFT_CRITERIA}`,
      () => page.getByRole('button', { name: 'Save Changes' }).click(),
      {
        criteriaName: 'CBN Prudential 2027 (draft)',
        definitions: [
          loaded(11, 'PERFORMING', 0, 90, 1), loaded(12, 'SUB_STANDARD', 91, 180, 10),
          loaded(13, 'DOUBTFUL', 181, 360, 50), loaded(14, 'LOST', 361, 99999, 100),
        ],
      },
      { exact: true },
    );
  });

  test('Delete removes the criteria', async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page.locator('.criteria-card', { hasText: '2027 (draft)' }).getByTitle('Delete').click();
    await expectRequest(
      page, 'DELETE', `/api/v1/provisioningcriteria/${DRAFT_CRITERIA}`,
      () => dialog(page).getByRole('button', { name: 'Delete' }).click(),
    );
  });

  test('Save PD Table sends the whole table', async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page.getByRole('button', { name: /Edit PD Table/ }).click();
    await expectRequest(
      page, 'PUT', '/api/v1/ecl/pd-rates',
      () => page.getByRole('button', { name: 'Save PD Table' }).click(),
      [
        { id: '41000000-0000-4000-8000-000000000001', stage: 1, minDpd: 0, maxDpd: 30, pdPercentage: 2, description: 'Stage 1 — performing, 12-month PD (placeholder)' },
        { id: '41000000-0000-4000-8000-000000000002', stage: 2, minDpd: 31, maxDpd: 90, pdPercentage: 20, description: 'Stage 2 — significant increase in credit risk, lifetime PD (placeholder)' },
        { id: '41000000-0000-4000-8000-000000000003', stage: 3, minDpd: 91, maxDpd: 99999, pdPercentage: 100, description: 'Stage 3 — credit-impaired (in default)' },
      ],
      { exact: true },
    );
  });
});

test.describe('trial balance (3c-1b)', () => {
  test('opens on this month to date, in the bank day', async ({ page }, info) => {
    const sent = page.waitForRequest((r) => new URL(r.url()).pathname === '/api/v1/accounting/trial-balance');
    await openScreen(page, '/accounting/trial-balance', theme(info));
    const params = Object.fromEntries(new URL((await sent).url()).searchParams);
    expect(params).toEqual({ fromDate: '2026-12-01', toDate: '2026-12-15' });
  });
});
