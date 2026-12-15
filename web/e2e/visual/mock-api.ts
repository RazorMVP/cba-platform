import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Page } from '@playwright/test';

/**
 * Answers every API call of the production build from a JSON fixture, matched by path (query
 * string ignored). The build calls same-origin paths (environment.prod.ts):
 *   GET /api/v1/customers           ->  e2e/fixtures/api/backend/api/v1/customers.json
 *   GET /card-svc/api/v1/cards/...  ->  e2e/fixtures/api/card/api/v1/cards/....json
 * A call with no fixture gets 404 — the same "API unreachable" path the deployed Vercel app
 * already degrades through. Writes (non-GET) also get 404: visual tests never change data.
 * Any other host (fonts, icons) passes through untouched.
 */
const FIXTURES = join(__dirname, '..', 'fixtures', 'api');

/** Same-origin prefix -> fixture folder and the path inside it. */
function fixtureFor(pathname: string): string | null {
  if (pathname.startsWith('/api/v1/')) return join(FIXTURES, 'backend', `${pathname.slice(1)}.json`);
  if (pathname.startsWith('/card-svc/')) {
    return join(FIXTURES, 'card', `${pathname.slice('/card-svc/'.length)}.json`);
  }
  return null;
}

const NOT_FOUND = JSON.stringify({
  data: null,
  meta: {},
  errors: [{ code: 'NOT_FOUND', message: 'No visual-test fixture for this call', field: null }],
});

export interface MockApiLog {
  served: string[];
  missing: string[];
}

export async function mockApi(page: Page): Promise<MockApiLog> {
  const log: MockApiLog = { served: [], missing: [] };
  await page.route(/^http:\/\/127\.0\.0\.1:\d+\/(api\/v1|card-svc)\//, async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const key = `${request.method()} ${url.pathname}`;
    const file = fixtureFor(url.pathname);
    if (request.method() === 'GET' && file && existsSync(file)) {
      log.served.push(key);
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: readFileSync(file, 'utf8'),
      });
    } else {
      log.missing.push(key);
      await route.fulfill({ status: 404, contentType: 'application/json', body: NOT_FOUND });
    }
  });
  return log;
}
