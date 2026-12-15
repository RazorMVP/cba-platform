import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Page } from '@playwright/test';

/**
 * Answers every backend (localhost:8080) and card-service (localhost:8081) call from a JSON
 * fixture, matched by port + path (query string ignored):
 *   8080 GET /api/v1/customers  ->  e2e/fixtures/api/backend/api/v1/customers.json
 *   8081 GET /api/v1/cards/...  ->  e2e/fixtures/api/card/api/v1/cards/....json
 * A call with no fixture gets 404 — the same "API unreachable" path the deployed Vercel app
 * already degrades through. Writes (non-GET) also get 404: visual tests never change data.
 * Any other host (fonts, icons) passes through untouched.
 */
const FIXTURES = join(__dirname, '..', 'fixtures', 'api');
const ROOT_BY_PORT: Record<string, string> = { '8080': 'backend', '8081': 'card' };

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
  await page.route(/^http:\/\/localhost:(8080|8081)\//, async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const key = `${request.method()} ${url.port} ${url.pathname}`;
    const file = join(FIXTURES, ROOT_BY_PORT[url.port], `${url.pathname.replace(/^\/+/, '')}.json`);
    if (request.method() === 'GET' && existsSync(file)) {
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
