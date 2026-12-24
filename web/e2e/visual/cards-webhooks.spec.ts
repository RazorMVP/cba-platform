import { expect, Page, test } from '@playwright/test';
import { expectRequest } from './request';
import { openScreen } from './screen';

/**
 * Wave 3c PR 0 — a webhook's signing secret is shown once. card-service creates it and returns it only in the
 * answer to the registration; the screen used to ask for a secret of its own (ignored by card-service) and
 * threw the real one away. The webhooks screen enters the visual suite with its restyle (3c-4b); this checks
 * behaviour only.
 */
const theme = (info: { project: { metadata: Record<string, unknown> } }) =>
  String(info.project.metadata['theme'] ?? 'v1');

const REGISTER = '/card-svc/card-api/v1/webhooks';

const answer = (page: Page, path: string, method: string, status: number, body: unknown) =>
  page.route(`**${path}`, (route) =>
    route.request().method() === method
      ? route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
      : route.fallback(),
  );

async function fillAndRegister(page: Page) {
  await page.getByRole('button', { name: /Register Webhook/ }).click();
  const dialog = page.locator('.modal');
  await dialog.locator('input.form-input').nth(0).fill('Fraud desk');
  await dialog.locator('input.form-input').nth(1).fill('https://hooks.example.test/fraud');
  await dialog.getByLabel('FRAUD.RULE_TRIGGERED').check();
  return dialog;
}

test.describe('webhooks: the signing secret is shown once (3c-0)', () => {
  test('Register sends no secret, then shows the one card-service returned', async ({ page }, info) => {
    await openScreen(page, '/cards/webhooks', theme(info));
    await expect(page.getByText('Ledger sync')).toBeVisible();
    await answer(page, REGISTER, 'POST', 201, {
      data: {
        webhook: { id: 'fb000000-0000-4000-8000-000000000002', name: 'Fraud desk',
          callbackUrl: 'https://hooks.example.test/fraud', events: ['FRAUD.RULE_TRIGGERED'], active: true },
        secret: 'whsec_3c0-shown-once-only',
      },
    });
    const dialog = await fillAndRegister(page);
    await expect(dialog.getByText(/Secret \(for HMAC/)).toHaveCount(0);

    await expectRequest(page, 'POST', REGISTER, () => dialog.getByRole('button', { name: 'Register' }).click(),
      { name: 'Fraud desk', callbackUrl: 'https://hooks.example.test/fraud', events: ['FRAUD.RULE_TRIGGERED'] },
      { exact: true });

    await expect(dialog.locator('.secret-box code')).toHaveText('whsec_3c0-shown-once-only');
    await expect(dialog.getByText(/shown once/)).toBeVisible();
    await dialog.getByRole('button', { name: 'Done' }).click();
    await expect(page.locator('.modal')).toHaveCount(0);
  });

  test("a refused registration shows card-service's reason and no secret", async ({ page }, info) => {
    await openScreen(page, '/cards/webhooks', theme(info));
    await answer(page, REGISTER, 'POST', 400, {
      errors: [{ code: 'INVALID_FIELD', message: 'callbackUrl must not be blank', field: 'callbackUrl' }],
    });
    const dialog = await fillAndRegister(page);
    await dialog.getByRole('button', { name: 'Register' }).click();
    await expect(dialog.getByRole('alert')).toHaveText('callbackUrl must not be blank');
    await expect(dialog.locator('.secret-box')).toHaveCount(0);
  });
});
