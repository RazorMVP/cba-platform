import { expect, type Page, type Request } from '@playwright/test';

// Restyle phase 3 (plan docs/plans/2026-12-16-restyle-phase-3-screens.md, definition of done 5): every
// screen's main write action is checked on the request it sends. mockApi answers only GETs, so the
// write itself gets a 404 — the request is captured on its way out, before any answer.
//
//   await expectRequest(page, 'POST', '/api/v1/accountingrules', () => create.click(), { name: 'Fee' });
//
// `body` is matched with toMatchObject (the fields named must be there, with these values). For a
// money screen pass { exact: true }: the raw body must equal JSON.stringify(body) byte for byte —
// field order included — and the same test runs on the commit before the restyle and after it,
// which proves the restyle didn't change what is posted.

export interface ExpectRequestOptions {
  /** Compare the raw body with JSON.stringify(body), byte for byte (money screens). */
  exact?: boolean;
  /**
   * Query parameters the URL must carry, e.g. { command: 'approve' }. With `exact` they must be all of
   * them (deposit, withdraw and status changes send their values in the query, not the body).
   */
  query?: Record<string, string>;
}

export async function expectRequest(
  page: Page,
  method: 'POST' | 'PUT' | 'PATCH' | 'DELETE',
  path: string,
  action: () => Promise<unknown>,
  body?: unknown,
  options: ExpectRequestOptions = {},
): Promise<Request> {
  const sent = page.waitForRequest((r) => r.method() === method && new URL(r.url()).pathname === path);
  await action();
  const request = await sent;
  if (options.query) {
    const params = Object.fromEntries(new URL(request.url()).searchParams);
    if (options.exact) expect(params, `${method} ${path} query (all of it)`).toEqual(options.query);
    else expect(params, `${method} ${path} query`).toMatchObject(options.query);
  }
  if (body !== undefined) {
    if (options.exact) expect(request.postData(), `${method} ${path} body (byte for byte)`).toBe(JSON.stringify(body));
    else expect(request.postDataJSON(), `${method} ${path} body`).toMatchObject(body as object);
  }
  return request;
}
