import AxeBuilder from '@axe-core/playwright';
import { readFileSync } from 'fs';
import { join } from 'path';
import { expect, Locator, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { FIXED_NOW, openScreen } from './screen';

/**
 * Groups, centers and consents (restyle 3a-4b). The write actions these screens keep are pinned
 * here before the restyle (commit A) and must pass unchanged after it (commit B): the bodies are
 * checked byte for byte, so the conversion can't change what is sent.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const IKEJA = '0f000000-0000-4000-8000-000000000003';

/** Picks an office in a create dialog: a native <select> before the restyle, a combobox after. */
async function pickOffice(page: Page, scope: Locator, name: string) {
  const native = scope.locator('select');
  if (await native.count()) {
    await native.first().selectOption({ label: name });
    return;
  }
  await scope.getByRole('combobox', { name: 'Office' }).fill(name);
  await page.getByRole('option', { name: new RegExp(name) }).click();
}

/** The create dialog: the old modal before the restyle, `app-dialog` after. */
const createDialog = (page: Page, heading: string) =>
  page.locator('.modal, [role="dialog"]').filter({ hasText: heading }).last();

test.describe('groups and centers: create (3a-4b)', () => {
  test('New Group posts the name and office', async ({ page }, info) => {
    await openScreen(page, '/groups', theme(info));
    await page.getByRole('button', { name: /New Group$/ }).click();
    const dialog = createDialog(page, 'New Group');
    await dialog.getByPlaceholder('e.g. Solidarity Group A').fill('Ikeja Bakers Circle');
    await pickOffice(page, dialog, 'Ikeja');
    await expectRequest(
      page,
      'POST',
      '/api/v1/groups',
      () => dialog.getByRole('button', { name: /Create Group$/ }).click(),
      { name: 'Ikeja Bakers Circle', officeId: IKEJA },
      { exact: true },
    );
  });

  test('New Center posts the name and office', async ({ page }, info) => {
    await openScreen(page, '/groups/centers', theme(info));
    await page.getByRole('button', { name: /New Center$/ }).click();
    const dialog = createDialog(page, 'New Center');
    await dialog.getByPlaceholder('e.g. Westlands Center').fill('Allen Avenue Center');
    await pickOffice(page, dialog, 'Ikeja');
    await expectRequest(
      page,
      'POST',
      '/api/v1/centers',
      () => dialog.getByRole('button', { name: /Create Center$/ }).click(),
      { name: 'Allen Avenue Center', officeId: IKEJA },
      { exact: true },
    );
  });
});

test.describe('consent detail: revoke (3a-4b)', () => {
  test('Revoke for customer posts the trimmed reason', async ({ page }, info) => {
    await openScreen(page, '/open-banking/obc-20261201', theme(info));
    await page.getByRole('button', { name: /Revoke for customer$/ }).click();
    await page
      .getByLabel('Reason (recorded in the audit log)')
      .fill('  Customer asked by phone, ticket 4471  ');
    await expectRequest(
      page,
      'POST',
      '/api/v1/open-banking/consents/obc-20261201/revoke',
      () => page.getByRole('button', { name: /^\s*Revoke$/ }).click(),
      { reason: 'Customer asked by phone, ticket 4471' },
      { exact: true },
    );
  });
});

test.describe('group detail: member, staff and collection sheet (3a-4b)', () => {
  const GROUP = '9a000000-0000-4000-8000-000000000001';
  const ADAEZE = 'c1000000-0000-4000-8000-000000000001';
  const AMAKA = '5a000000-0000-4000-8000-000000000002';

  /** RxJS debounceTime measures with Date.now(), which openScreen freezes: move the clock on. */
  const passTime = (page: Page) => page.clock.setFixedTime(new Date(FIXED_NOW.getTime() + 1_000));

  test('Add Member finds the customer on the server and posts to the member path', async ({
    page,
  }, info) => {
    await openScreen(page, `/groups/groups/${GROUP}`, theme(info));
    await page.getByRole('button', { name: /Add Member$/ }).click();
    const dialog = page.getByRole('dialog', { name: 'Add Group Member' });
    const customer = dialog.getByRole('combobox', { name: 'Customer' });
    const search = page.waitForRequest(
      (r) =>
        r.method() === 'GET' &&
        r.url().includes('/api/v1/customers?') &&
        r.url().includes('search=Ada'),
    );
    await customer.fill('Ada');
    await passTime(page);
    await search;
    await page.getByRole('option', { name: /Adaeze Okonkwo/ }).click();
    await expectRequest(
      page,
      'POST',
      `/api/v1/groups/${GROUP}/members/${ADAEZE}`,
      () => dialog.getByRole('button', { name: /^\s*Add$/ }).click(),
      {},
      { exact: true },
    );
  });

  test("Assign Staff offers the office's staff and posts the staff id", async ({ page }, info) => {
    await openScreen(page, `/groups/groups/${GROUP}`, theme(info));
    await page.getByRole('button', { name: 'Staff', exact: true }).click();
    await page.getByRole('button', { name: /Assign Staff$/ }).click();
    const dialog = page.getByRole('dialog', { name: 'Assign Loan Officer' });
    await dialog.getByRole('combobox', { name: 'Staff member' }).fill('Amaka');
    await page.getByRole('option', { name: /Amaka Okafor/ }).click();
    await expectRequest(
      page,
      'POST',
      `/api/v1/groups/${GROUP}/assignstaff`,
      () => dialog.getByRole('button', { name: /^\s*Assign$/ }).click(),
      {},
      { exact: true, query: { staffId: AMAKA } },
    );
  });

  test('Generate posts the meeting date typed as DD/MM/YYYY', async ({ page }, info) => {
    await openScreen(page, `/groups/groups/${GROUP}`, theme(info));
    await page.getByRole('button', { name: 'Collection Sheet', exact: true }).click();
    await page.getByRole('textbox', { name: 'Meeting date' }).fill('15/12/2026');
    await expectRequest(
      page,
      'POST',
      '/api/v1/collectionsheets',
      () => page.getByRole('button', { name: /^\s*Generate$/ }).click(),
      { groupId: GROUP, meetingDate: '2026-12-15' },
      { exact: true },
    );
  });
});

test.describe('groups grid and dialogs (3a-4b)', () => {
  const overlayAxe = (page: Page) =>
    new AxeBuilder({ page })
      .include('.cdk-overlay-container')
      .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
      .analyze();
  const findings = (v: Awaited<ReturnType<typeof overlayAxe>>['violations']) =>
    v.flatMap((x) => x.nodes.map((n) => `${x.id} | ${n.target.join(' ')}`));

  test("the group's loans tab (GLIM)", async ({ page }, info) => {
    await openScreen(page, '/groups/groups/9a000000-0000-4000-8000-000000000001', theme(info));
    await page.getByRole('button', { name: /^(GLIM Accounts|Group Loans)$/ }).click();
    await expect(page.getByText('001-LN-0000311').first()).toBeVisible();
    await expect(page).toHaveScreenshot('group-detail-loans.png', { fullPage: true });
  });

  test('Enter on a group row opens the group', async ({ page }, info) => {
    await openScreen(page, '/groups', theme(info));
    await page.locator('[row-index="0"] [role="gridcell"]').first().focus();
    await page.keyboard.press('Enter');
    await expect(
      page.getByRole('heading', { level: 1, name: 'Ajegunle Women Traders' }),
    ).toBeVisible();
  });

  test('the New Group dialog is labelled, closes on Esc and has no accessibility findings', async ({
    page,
  }, info) => {
    await openScreen(page, '/groups', theme(info));
    await page.getByRole('button', { name: /New Group$/ }).click();
    const dialog = page.getByRole('dialog', { name: 'New Group' });
    await expect(dialog.getByRole('combobox', { name: 'Office' })).toBeVisible();
    expect(findings((await overlayAxe(page)).violations)).toEqual([]);
    await page.keyboard.press('Escape');
    await expect(dialog).toBeHidden();
  });

  test('the Revoke dialog is an alertdialog with no accessibility findings', async ({
    page,
  }, info) => {
    await openScreen(page, '/open-banking/obc-20261201', theme(info));
    await page.getByRole('button', { name: /Revoke for customer$/ }).click();
    await expect(
      page.getByRole('alertdialog', { name: 'Revoke consent for the customer' }),
    ).toBeVisible();
    expect(findings((await overlayAxe(page)).violations)).toEqual([]);
  });
});

test.describe('New Loan through a group (G.1 G1a)', () => {
  const GROUP = '9a000000-0000-4000-8000-000000000001';
  const ADAEZE = 'c1000000-0000-4000-8000-000000000001';
  const passTime = (page: Page) => page.clock.setFixedTime(new Date(FIXED_NOW.getTime() + 1_000));

  test("sends the borrower's account and the group, byte for byte", async ({ page }, info) => {
    await openScreen(page, '/operations/loans/new', theme(info));
    const search = page.waitForRequest(
      (r) => r.method() === 'GET' && r.url().includes('/api/v1/customers?') && r.url().includes('search=Ada'),
    );
    await page.getByRole('combobox', { name: 'Customer' }).fill('Ada');
    await passTime(page);
    await search;
    await page.getByRole('option', { name: /Adaeze Okonkwo/ }).click();
    await page.getByRole('combobox', { name: /^Loan product/ }).click();
    await page.getByRole('option', { name: /SME Working Capital/ }).click();
    // The customer's only running NGN savings or current account is picked for them.
    await expect(page.getByRole('combobox', { name: /^Account paid into/ })).toContainText('0123456781');
    await page.getByRole('combobox', { name: /^Group/ }).click();
    await page.getByRole('option', { name: 'Ajegunle Women Traders' }).click();
    await page.getByRole('spinbutton', { name: /^Principal amount/ }).fill('750000');
    await page.getByRole('spinbutton', { name: /^Term/ }).fill('6');
    await expect(page).toHaveScreenshot('loan-new-filled.png', { fullPage: true });
    await expectRequest(
      page,
      'POST',
      '/api/v1/loans',
      () => page.getByRole('button', { name: /Submit Application/ }).click(),
      {
        customerId: ADAEZE,
        productId: 'f1000000-0000-4000-8000-000000000001',
        linkedAccountId: 'a1000000-0000-4000-8000-000000000001',
        principalAmount: 750000,
        termMonths: 6,
        groupId: GROUP,
      },
      { exact: true },
    );
  });
});

test.describe('collection sheet: record collections (G.1 G1b-2)', () => {
  const GROUP = '9a000000-0000-4000-8000-000000000001';
  /** The PENDING sheet for the 15 Dec 2026 meeting (the fixed clock's day): three members' group loans, NGN. */
  const SHEET = JSON.parse(
    readFileSync(
      join(__dirname, `../fixtures/api/backend/api/v1/groups/${GROUP}/collectionsheets.json`),
      'utf8',
    ),
  ).data[0];

  /** Generate answers with the fixture sheet (mockApi answers GETs only; the newest route wins). */
  const answerGenerate = (page: Page) =>
    page.route('**/api/v1/collectionsheets', (route) =>
      route.request().method() === 'POST'
        ? route.fulfill({
            status: 200,
            contentType: 'application/json',
            body: JSON.stringify({ data: SHEET, meta: {}, errors: [] }),
          })
        : route.fallback(),
    );

  test('the collection sheet for the meeting', async ({ page }, info) => {
    await openScreen(page, `/groups/groups/${GROUP}`, theme(info));
    await answerGenerate(page);
    await page.getByRole('button', { name: 'Collection Sheet', exact: true }).click();
    await page.getByRole('textbox', { name: 'Meeting date' }).fill('15/12/2026');
    await page.getByRole('button', { name: /^\s*Generate$/ }).click();
    await expect(page.getByText('001-LN-0000311')).toBeVisible();
    await expect(page).toHaveScreenshot('group-detail-sheet.png', { fullPage: true });
  });
});
