import AxeBuilder from '@axe-core/playwright';
import { expect, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen, settleAnimations } from './screen';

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
    await d
      .getByPlaceholder('Brief description')
      .fill('Federal Government treasury bills held to maturity');
    await expectRequest(
      page,
      'POST',
      '/api/v1/glaccounts',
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
    await page.getByRole('gridcell', { name: '1101', exact: true }).click(); // the row opens the account
    await dialog(page)
      .getByPlaceholder('e.g. Cash and Cash Equivalents')
      .fill('Interest Receivable on Loans');
    await expectRequest(
      page,
      'PUT',
      `/api/v1/glaccounts/${INTEREST_RECEIVABLE}`,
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
    await page.getByRole('gridcell', { name: '1101', exact: true }).click();
    await expectRequest(
      page,
      'POST',
      `/api/v1/glaccounts/${INTEREST_RECEIVABLE}`,
      () => dialog(page).getByRole('button', { name: 'Disable account' }).click(),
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
    await d.getByRole('combobox', { name: 'Financial Activity' }).click();
    await page.getByRole('option', { name: 'Income — Fees', exact: true }).click();
    await d.getByRole('combobox', { name: 'GL Account' }).fill('4001');
    await page.getByRole('option', { name: /4001/ }).click();
    await expectRequest(
      page,
      'POST',
      '/api/v1/financialactivityaccounts',
      () => page.getByRole('button', { name: 'Save' }).click(),
      { financialActivity: 'INCOME_FEES', glAccountId: INTEREST_INCOME },
      { exact: true },
    );
  });

  test('Edit sends the mapping', async ({ page }, info) => {
    await openScreen(page, '/accounting/financial-activity', theme(info));
    await page.getByRole('gridcell', { name: 'Asset — Cash at Teller', exact: true }).click();
    await expectRequest(
      page,
      'PUT',
      `/api/v1/financialactivityaccounts/${CASH_AT_TELLER_MAPPING}`,
      () => page.getByRole('button', { name: 'Save' }).click(),
      { financialActivity: 'ASSET_CASH_AT_TELLER', glAccountId: GL('10') },
      { exact: true },
    );
  });

  test('Remove deletes the mapping, after asking', async ({ page }, info) => {
    await openScreen(page, '/accounting/financial-activity', theme(info));
    await page.getByRole('gridcell', { name: 'Asset — Cash at Teller', exact: true }).click();
    await page.getByRole('button', { name: 'Remove mapping' }).click();
    await expectRequest(
      page,
      'DELETE',
      `/api/v1/financialactivityaccounts/${CASH_AT_TELLER_MAPPING}`,
      () =>
        page.getByRole('alertdialog').getByRole('button', { name: 'Remove', exact: true }).click(),
    );
  });

  test('every activity has a name: the twelve newer ones are no longer raw enum names', async ({
    page,
  }, info) => {
    await openScreen(page, '/accounting/financial-activity', theme(info));
    await expect(
      page.getByRole('gridcell', { name: 'Liability — Time Deposits', exact: true }),
    ).toBeVisible();
    await expect(
      page.getByRole('gridcell', { name: 'Liability — Withholding Tax Payable', exact: true }),
    ).toBeVisible();
    await expect(page.getByText('LIABILITY_TIME_DEPOSITS')).toHaveCount(0);
  });
});

test.describe('GL closures (3c-1b)', () => {
  test('Close Period sends office, date and comments in the query', async ({ page }, info) => {
    await openScreen(page, '/accounting/gl-closures', theme(info));
    await page.getByRole('button', { name: /Close Period/ }).click();
    // The date starts empty (it was today); today is called out before it is sent.
    await dialog(page)
      .getByRole('textbox', { name: 'Close up to and including' })
      .fill('15/12/2026');
    await expect(dialog(page).getByText(/tonight's close of business included/)).toBeVisible();
    await dialog(page)
      .getByPlaceholder('e.g. End of Q1 2026 close…')
      .fill('December interim close');
    await expectRequest(
      page,
      'POST',
      '/api/v1/glclosures',
      () => dialog(page).getByRole('button', { name: 'Close Period' }).click(),
      {},
      {
        exact: true,
        query: {
          officeId: HEAD_OFFICE,
          closingDate: '2026-12-15',
          comments: 'December interim close',
        },
      },
    );
  });
});

test.describe('provisioning (3c-1b)', () => {
  const band = (
    categoryName: string,
    minAge: number,
    maxAge: number,
    provisionPercentage: number,
  ) => ({
    categoryName,
    minAge,
    maxAge,
    provisionPercentage,
    liabilityAccountId: '',
    expenseAccountId: '',
  });
  const loaded = (
    n: number,
    categoryName: string,
    minAge: number,
    maxAge: number,
    provisionPercentage: number,
  ) => ({
    id: `40000000-0000-4000-8000-0000000000${n}`,
    categoryName,
    minAge,
    maxAge,
    provisionPercentage,
    liabilityAccountId: null,
    liabilityAccountCode: null,
    liabilityAccountName: null,
    expenseAccountId: null,
    expenseAccountCode: null,
    expenseAccountName: null,
  });

  test('New Criteria sends the CBN default bands', async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page.getByRole('button', { name: /New Criteria/ }).click();
    await dialog(page).getByPlaceholder('e.g. Standard Loan Loss Provision').fill('SME book');
    await expectRequest(
      page,
      'POST',
      '/api/v1/provisioningcriteria',
      () => page.getByRole('button', { name: 'Create Criteria' }).click(),
      {
        criteriaName: 'SME book',
        definitions: [
          band('PERFORMING', 0, 90, 2),
          band('SUB_STANDARD', 91, 180, 10),
          band('DOUBTFUL', 181, 360, 50),
          band('LOST', 361, 99999, 100),
        ],
      },
      { exact: true },
    );
  });

  test('Edit sends the criteria as loaded, without switching it on or off', async ({
    page,
  }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page.locator('.criteria-card', { hasText: '2027 (draft)' }).getByTitle('Edit').click();
    await expectRequest(
      page,
      'PUT',
      `/api/v1/provisioningcriteria/${DRAFT_CRITERIA}`,
      () => page.getByRole('button', { name: 'Save Changes' }).click(),
      {
        criteriaName: 'CBN Prudential 2027 (draft)',
        definitions: [
          loaded(11, 'PERFORMING', 0, 90, 1),
          loaded(12, 'SUB_STANDARD', 91, 180, 10),
          loaded(13, 'DOUBTFUL', 181, 360, 50),
          loaded(14, 'LOST', 361, 99999, 100),
        ],
      },
      { exact: true },
    );
  });

  test('Put in force sends the criteria as it stands with active: true', async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page
      .locator('.criteria-card', { hasText: '2027 (draft)' })
      .getByRole('button', { name: 'Put in force' })
      .click();
    await expect(dialog(page)).toContainText('CBN Prudential is no longer used');
    await expectRequest(
      page,
      'PUT',
      `/api/v1/provisioningcriteria/${DRAFT_CRITERIA}`,
      () => dialog(page).getByRole('button', { name: 'Put in force' }).click(),
      {
        criteriaName: 'CBN Prudential 2027 (draft)',
        active: true,
        definitions: [
          loaded(11, 'PERFORMING', 0, 90, 1),
          loaded(12, 'SUB_STANDARD', 91, 180, 10),
          loaded(13, 'DOUBTFUL', 181, 360, 50),
          loaded(14, 'LOST', 361, 99999, 100),
        ],
      },
      { exact: true },
    );
  });

  test("the criteria in force is marked and can't be deleted", async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    const inForce = page.locator('.criteria-card', { hasText: 'CBN Prudential' }).first();
    await expect(inForce).toContainText('In force');
    await expect(inForce.getByTitle('Delete')).toBeDisabled();
    await expect(inForce.getByRole('button', { name: 'Put in force' })).toHaveCount(0);
  });

  test('Delete removes the criteria', async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page.locator('.criteria-card', { hasText: '2027 (draft)' }).getByTitle('Delete').click();
    await expectRequest(page, 'DELETE', `/api/v1/provisioningcriteria/${DRAFT_CRITERIA}`, () =>
      dialog(page).getByRole('button', { name: 'Delete' }).click(),
    );
  });

  test('Save PD Table sends the whole table', async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page.getByRole('button', { name: /Edit PD Table/ }).click();
    await expectRequest(
      page,
      'PUT',
      '/api/v1/ecl/pd-rates',
      () => page.getByRole('button', { name: 'Save PD Table' }).click(),
      [
        {
          id: '41000000-0000-4000-8000-000000000001',
          stage: 1,
          minDpd: 0,
          maxDpd: 30,
          pdPercentage: 2,
          description: 'Stage 1 — performing, 12-month PD (placeholder)',
        },
        {
          id: '41000000-0000-4000-8000-000000000002',
          stage: 2,
          minDpd: 31,
          maxDpd: 90,
          pdPercentage: 20,
          description: 'Stage 2 — significant increase in credit risk, lifetime PD (placeholder)',
        },
        {
          id: '41000000-0000-4000-8000-000000000003',
          stage: 3,
          minDpd: 91,
          maxDpd: 99999,
          pdPercentage: 100,
          description: 'Stage 3 — credit-impaired (in default)',
        },
      ],
      { exact: true },
    );
  });
});

test.describe('trial balance (3c-1b)', () => {
  test('opens on this month to date, in the bank day', async ({ page }, info) => {
    const sent = page.waitForRequest(
      (r) => new URL(r.url()).pathname === '/api/v1/accounting/trial-balance',
    );
    await openScreen(page, '/accounting/trial-balance', theme(info));
    const params = Object.fromEntries(new URL((await sent).url()).searchParams);
    expect(params).toEqual({ fromDate: '2026-12-01', toDate: '2026-12-15' });
  });
});

/** The open dialog (and any list it opened) has no WCAG 2.2 AA finding of its own, scanned once it has settled. */
async function noAxeFindingsInDialog(page: Page): Promise<void> {
  // The click returns before the dialog is rendered: with no animation started yet, "none running" would pass at once
  // and axe would scan the fade-in (every text "low contrast"). Its fade starts when it is inserted, so wait for it.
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

test.describe('accounting dialogs (3c-1b)', () => {
  test('GL account', async ({ page }, info) => {
    await openScreen(page, '/accounting/gl-accounts', theme(info));
    await page.getByRole('gridcell', { name: '1101', exact: true }).click();
    await noAxeFindingsInDialog(page);
    await expect(page).toHaveScreenshot('accounting-gl-account-dialog.png');
  });

  test('financial activity mapping', async ({ page }, info) => {
    await openScreen(page, '/accounting/financial-activity', theme(info));
    await page.getByRole('gridcell', { name: 'Liability — Time Deposits', exact: true }).click();
    await noAxeFindingsInDialog(page);
    await expect(page).toHaveScreenshot('accounting-mapping-dialog.png');
  });

  test('close period, today called out', async ({ page }, info) => {
    await openScreen(page, '/accounting/gl-closures', theme(info));
    await page.getByRole('button', { name: /Close Period/ }).click();
    await dialog(page)
      .getByRole('textbox', { name: 'Close up to and including' })
      .fill('15/12/2026');
    await noAxeFindingsInDialog(page);
    await expect(page).toHaveScreenshot('accounting-close-period-dialog.png');
  });

  test('provisioning criteria', async ({ page }, info) => {
    await openScreen(page, '/accounting/provisioning', theme(info));
    await page.locator('.criteria-card', { hasText: '2027 (draft)' }).getByTitle('Edit').click();
    await noAxeFindingsInDialog(page);
    await expect(page).toHaveScreenshot('accounting-criteria-dialog.png');
  });
});
