import { Locator, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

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
      page, 'POST', '/api/v1/groups',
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
      page, 'POST', '/api/v1/centers',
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
    await page.getByLabel('Reason (recorded in the audit log)').fill('  Customer asked by phone, ticket 4471  ');
    await expectRequest(
      page, 'POST', '/api/v1/open-banking/consents/obc-20261201/revoke',
      () => page.getByRole('button', { name: /^\s*Revoke$/ }).click(),
      { reason: 'Customer asked by phone, ticket 4471' },
      { exact: true },
    );
  });
});
