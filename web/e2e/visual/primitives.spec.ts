import AxeBuilder from '@axe-core/playwright';
import { expect, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen, settleAnimations } from './screen';

/**
 * Behaviour of the restyle phase 2 building blocks on their pilot screens, in the shipped build
 * (both looks). Screenshots cover how they look; this covers what a keyboard or a click does
 * and what reaches the API.
 *
 * Grid (2a) — Audit Log: Enter or a click on a row opens its details; Next and a header sort
 * go back to the server with the right Spring `page` / `sort` parameters.
 * Sheet + dialog (2b) — Audit Log details in a side sheet, Users "New User" in a dialog: Esc
 * closes, focus stays inside while open and goes back to what opened it. Screenshots of both
 * open (the screen screenshots in visual.spec.ts show them closed).
 * Form fields (2c) — Audit Log filters: labelled Material fields; dates typed DD/MM/YYYY go to
 * the API as yyyy-MM-dd, anything else is refused before a request is made.
 * Combobox (2d) — Accounting Rules GL pickers: typing filters by code or name, arrows + Enter
 * pick, only a listed account can be sent (never typed text), Edit shows the rule's accounts.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const sheet = (page: Page) => page.getByRole('dialog', { name: 'Audit record' });

/** Whether keyboard focus is inside the given element. */
function focusInside(page: Page, selector: string) {
  return page.evaluate(
    (sel) => !!document.querySelector(sel)?.contains(document.activeElement),
    selector,
  );
}

function nextAuditRequest(page: Page, path = '/api/v1/audits') {
  return page.waitForRequest((r) => r.method() === 'GET' && new URL(r.url()).pathname === path);
}

test.describe('data grid — Audit Log', () => {
  test('is labelled for screen readers', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await expect(page.getByRole('grid', { name: 'Audit records' })).toBeVisible();
  });

  test('Enter on a focused row opens its details', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    const firstCell = page.locator('[row-index="0"] [role="gridcell"]').first();
    await firstCell.focus();
    await expect(sheet(page)).toHaveCount(0);
    await page.keyboard.press('Enter');
    await expect(sheet(page)).toBeVisible();
    await expect(sheet(page)).toContainText('a0d00000-0000-4000-8000-000000000001');
  });

  test('a click on a row opens its details and highlights the row', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.locator('[row-index="1"]').first().click();
    await expect(sheet(page)).toBeVisible();
    await expect(page.locator('[row-index="1"].cba-row--active').first()).toBeVisible();
  });

  test('Next asks the server for page 1, newest first', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    const request = nextAuditRequest(page);
    await page.getByRole('button', { name: 'Next' }).click();
    const params = new URL((await request).url()).searchParams;
    expect(params.get('page')).toBe('1');
    expect(params.get('sort')).toBe('changedAt,desc');
  });

  test('sorting Timestamp asks the server for oldest first, back at page 0', async ({
    page,
  }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    const request = nextAuditRequest(page);
    await page.getByRole('columnheader', { name: /Timestamp/ }).click();
    const params = new URL((await request).url()).searchParams;
    expect(params.get('sort')).toBe('changedAt,asc');
    expect(params.get('page')).toBe('0');
  });
});

test.describe('side sheet — Audit Log details', () => {
  test('Esc closes it and focus goes back to the row that opened it', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    const firstCell = page.locator('[row-index="0"] [role="gridcell"]').first();
    await firstCell.focus();
    await page.keyboard.press('Enter');
    await expect(sheet(page)).toBeVisible();
    expect(await focusInside(page, '.cdk-dialog-container')).toBe(true);

    await page.keyboard.press('Escape');
    await expect(sheet(page)).toHaveCount(0);
    await expect(firstCell).toBeFocused();
  });

  test('looks right open', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.locator('[row-index="0"]').first().click();
    await expect(sheet(page)).toBeVisible();
    await expect(page).toHaveScreenshot('admin-audit-log-sheet.png');
  });
});

test.describe('dialog — Users "New User"', () => {
  const dialog = (page: Page) => page.getByRole('dialog', { name: 'New Platform User' });

  test('keeps focus inside, Esc closes it, focus goes back to the button', async ({
    page,
  }, info) => {
    await openScreen(page, '/admin/users', theme(info));
    const opener = page.getByRole('button', { name: /New User/ });
    await opener.click();
    await expect(dialog(page)).toBeVisible();
    await expect(dialog(page).getByPlaceholder('First name')).toBeFocused();

    // Shift+Tab from the first field wraps to the last button, Tab wraps back: never the page.
    await page.keyboard.press('Shift+Tab');
    await expect(dialog(page).getByRole('button', { name: /Create User/ })).toBeFocused();
    await page.keyboard.press('Tab');
    await expect(dialog(page).getByPlaceholder('First name')).toBeFocused();

    await page.keyboard.press('Escape');
    await expect(dialog(page)).toHaveCount(0);
    await expect(opener).toBeFocused();
  });

  test('looks right open', async ({ page }, info) => {
    await openScreen(page, '/admin/users', theme(info));
    await page.getByRole('button', { name: /New User/ }).click();
    await expect(dialog(page)).toBeVisible();
    await expect(page).toHaveScreenshot('admin-users-create-dialog.png');
  });
});

test.describe('Users — link a user to a staff record (T.2)', () => {
  test('sends exactly the chosen staff id to PUT /users/{id}/staff', async ({ page }, info) => {
    await openScreen(page, '/admin/users', theme(info));
    await page.getByRole('button', { name: 'Link oadebayo to a staff record' }).click();
    const link = page.getByRole('dialog', { name: 'Link staff record' });
    await expect(link).toBeVisible();
    const select = link.getByLabel('Staff record');
    // Amaka Okafor and Chinedu Udeh are linked to other users and Tunde Bakare isn't active.
    await expect(select.locator('option')).toHaveText(['None (unlink)', 'Ngozi Eze']);
    await select.selectOption({ label: 'Ngozi Eze' });
    await expectRequest(page, 'PUT', '/api/v1/users/e1000000-0000-4000-8000-000000000001/staff',
      () => link.getByRole('button', { name: 'Save' }).click(),
      { staffId: '5a000000-0000-4000-8000-000000000003' }, { exact: true });
  });
});

test.describe('form fields — Audit Log filters', () => {
  test('a date typed DD/MM/YYYY is sent as yyyy-MM-dd, day first', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.getByRole('textbox', { name: 'From', exact: true }).fill('03/12/2026');
    await page.getByRole('textbox', { name: 'To', exact: true }).fill('15/12/2026');
    const request = nextAuditRequest(page, '/api/v1/audits/search');
    await page.getByRole('button', { name: 'Apply' }).click();
    const params = new URL((await request).url()).searchParams;
    expect(params.get('from')).toBe('2026-12-03');
    expect(params.get('to')).toBe('2026-12-15');
  });

  test('a date in any other form is refused before anything is sent', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.getByRole('textbox', { name: 'From', exact: true }).fill('12/15/2026'); // month first
    await page.getByRole('textbox', { name: 'From', exact: true }).blur();
    await expect(page.getByText('Use DD/MM/YYYY')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Apply' })).toBeDisabled();
    await page.getByRole('textbox', { name: 'From', exact: true }).fill('15/12/2026');
    await expect(page.getByText('Use DD/MM/YYYY')).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Apply' })).toBeEnabled();
  });

  test('the calendar starts weeks on Monday and fills in DD/MM/YYYY', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.getByRole('button', { name: 'Open calendar' }).first().click();
    const calendar = page.locator('mat-calendar');
    await expect(calendar.locator('th').first()).toContainText('Monday');
    await calendar.getByRole('button', { name: /^1 December 2026$/ }).click();
    await expect(page.getByRole('textbox', { name: 'From', exact: true })).toHaveValue('01/12/2026');
  });

  test('the entity type select is labelled and its choice goes to the server', async ({
    page,
  }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    await page.getByRole('combobox', { name: 'Entity Type' }).click();
    await page.getByRole('option', { name: 'LOAN', exact: true }).click();
    const request = nextAuditRequest(page, '/api/v1/audits/search');
    await page.getByRole('button', { name: 'Apply' }).click();
    expect(new URL((await request).url()).searchParams.get('entityType')).toBe('LOAN');
  });

  test('a failed load shows the error, not an empty grid', async ({ page }, info) => {
    await openScreen(page, '/admin/audit-log', theme(info));
    // Registered after the fixture mock, so it wins: the next audit request fails.
    await page.route('**/api/v1/audits**', (route) => route.fulfill({ status: 500, body: '{}' }));
    await page.getByRole('button', { name: 'Apply' }).click();
    await expect(page.getByText('Failed to load audit logs.')).toBeVisible();
    await expect(page.getByRole('grid', { name: 'Audit records' })).toBeHidden();
  });
});

test.describe('combobox — Accounting Rules GL pickers', () => {
  const dialog = (page: Page, name = 'New Accounting Rule') => page.getByRole('dialog', { name });
  const picker = (page: Page, label: 'Debit Account' | 'Credit Account', name?: string) =>
    dialog(page, name).getByRole('combobox', { name: label });
  const create = (page: Page) => dialog(page).getByRole('button', { name: 'Create Rule' });

  /** Types, waits for the list to show `first` highlighted at the top, then Enter picks it. */
  async function pick(page: Page, label: 'Debit Account' | 'Credit Account', text: string, first: RegExp) {
    await picker(page, label).fill(text);
    await expect(page.getByRole('listbox').getByRole('option').first()).toHaveText(first);
    await page.keyboard.press('Enter');
    await expect(page.getByRole('listbox')).toHaveCount(0);
  }

  async function openNew(page: Page, look: string) {
    await openScreen(page, '/accounting/accounting-rules', look);
    await page.getByRole('button', { name: /New Rule/ }).click();
    await expect(dialog(page)).toBeVisible();
    // The dialog slides up 16 px (shared .modal `slide-up`, 0.2 s). A list opened before that
    // ends is placed against the field's mid-slide position and stays a few px low (CI is fast
    // enough to type that soon), so let the entrance finish first.
    await page.evaluate(() =>
      Promise.all(
        (document.querySelector('.cdk-overlay-container')?.getAnimations({ subtree: true }) ?? [])
          .filter((a) => a.effect?.getComputedTiming().iterations !== Infinity)
          .map((a) => a.finished),
      ),
    );
  }

  test('typing filters by code or name; arrow keys and Enter pick', async ({ page }, info) => {
    await openNew(page, theme(info));
    await picker(page, 'Debit Account').fill('loan');
    await expect(page.getByRole('listbox').getByRole('option')).toHaveText([
      /1100\s+Loan Portfolio/,
      /1105\s+Loan Loss Allowance/,
      /4001\s+Interest Income on Loans/,
    ]);
    await page.keyboard.press('ArrowDown'); // the first match starts highlighted
    await page.keyboard.press('Enter');
    await expect(picker(page, 'Debit Account')).toHaveValue('1105 — Loan Loss Allowance');
    await expect(page.getByRole('listbox')).toHaveCount(0);

    await pick(page, 'Credit Account', '1000', /1000\s+Cash at Teller/);
    await expect(picker(page, 'Credit Account')).toHaveValue('1000 — Cash at Teller');
  });

  test('typed text never becomes an account', async ({ page }, info) => {
    await openNew(page, theme(info));
    await dialog(page).getByRole('textbox', { name: 'Name' }).fill('Fee Income');
    await pick(page, 'Credit Account', '4001', /4001\s+Interest Income on Loans/);

    await picker(page, 'Debit Account').fill('zzz');
    await expect(page.getByRole('listbox').getByRole('option')).toHaveText(['No matching GL account']);
    await page.keyboard.press('Tab'); // leave without picking
    await expect(picker(page, 'Debit Account')).toHaveValue('');
    await expect(create(page)).toBeDisabled();

    // Nearly an account name, highlighted match and all: leaving still doesn't pick it.
    await picker(page, 'Debit Account').fill('Loan Portfoli');
    await page.keyboard.press('Tab');
    await expect(picker(page, 'Debit Account')).toHaveValue('');
    await expect(create(page)).toBeDisabled();
  });

  test('Create sends the ids of the picked accounts', async ({ page }, info) => {
    await openNew(page, theme(info));
    await dialog(page).getByRole('textbox', { name: 'Name' }).fill('Fee Income');
    await pick(page, 'Debit Account', 'cash', /1000\s+Cash at Teller/);
    await pick(page, 'Credit Account', 'interest income', /4001\s+Interest Income on Loans/);
    await expect(create(page)).toBeEnabled();

    // Byte for byte (restyle 3.0 helper, exact mode): the whole body, in the order the screen sends it.
    await expectRequest(page, 'POST', '/api/v1/accountingrules', () => create(page).click(), {
      name: 'Fee Income',
      description: '',
      debitAccountId: '91000000-0000-4000-8000-000000000010', // 1000 Cash at Teller
      creditAccountId: '91000000-0000-4000-8000-000000000016', // 4001 Interest Income on Loans
      allowMultipleDebits: false,
      allowMultipleCredits: false,
      active: true,
    }, { exact: true });
  });

  test("Edit shows the rule's accounts", async ({ page }, info) => {
    await openScreen(page, '/accounting/accounting-rules', theme(info));
    await page.getByRole('button', { name: 'Edit' }).first().click();
    const name = 'Edit Accounting Rule';
    await expect(picker(page, 'Debit Account', name)).toHaveValue('1100 — Loan Portfolio');
    await expect(picker(page, 'Credit Account', name)).toHaveValue('1000 — Cash at Teller');
  });

  test('the open dialog and its list have no WCAG 2.2 AA violations', async ({ page }, info) => {
    await openNew(page, theme(info));
    await dialog(page).getByRole('textbox', { name: 'Name' }).fill('Loan Disbursement');
    await picker(page, 'Debit Account').fill('loan');
    await expect(page.getByRole('listbox').getByRole('option')).toHaveCount(3);
    await settleAnimations(page);
    const { violations } = await new AxeBuilder({ page })
      .include('.cdk-overlay-container') // the dialog and the list; the page behind is a11y.spec's
      .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
      .analyze();
    expect(violations.flatMap((v) => v.nodes.map((n) => `${v.id} | ${n.target.join(' ')}`))).toEqual([]);
  });

  test('looks right open, with the list filtered', async ({ page }, info) => {
    await openNew(page, theme(info));
    await dialog(page).getByRole('textbox', { name: 'Name' }).fill('Loan Disbursement');
    await picker(page, 'Debit Account').fill('loan');
    await expect(page.getByRole('listbox').getByRole('option')).toHaveCount(3);
    await expect(page).toHaveScreenshot('accounting-rules-combobox.png');
  });
});
