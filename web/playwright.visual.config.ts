import { defineConfig, devices } from '@playwright/test';

/**
 * Visual-regression + accessibility suite (restyle phase 0, docs/plans/2026-12-15-back-office-restyle.md).
 *
 * Unlike playwright.config.ts (smoke tests against the deployed Vercel URL), this builds the app
 * for production and serves it with the headers from vercel.json (e2e/visual/serve-dist.js) —
 * what ships, real CSP included — and answers every API call from JSON fixtures
 * (e2e/fixtures/api/README.md), so each screen renders the same pixels on every run.
 * Not `ng serve`: the dev server does no critical-CSS inlining and sends no CSP, which hid a
 * production-only bug (docs/plans/2026-12-15-back-office-restyle.md, 0b findings).
 *
 * Screenshots are platform-specific: baselines are generated and compared ONLY inside the
 * Playwright Linux image (mcr.microsoft.com/playwright:v<same version as @playwright/test>-noble),
 * locally via `npm run e2e:visual:docker` and in CI by the "Visual regression" job.
 */
const PORT = 4300;
// scripts/visual-docker.sh sets this when the amd64 image runs under emulation (Apple Silicon):
// same pixels, several times slower, so only the time limits grow.
const SLOW = process.env.VISUAL_EMULATED === '1' ? 6 : 1;

export default defineConfig({
  testDir: './e2e/visual',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: 0, // a visual diff is a finding, not a flake to retry away
  workers: process.env.CI ? 2 : undefined,
  timeout: 30_000 * SLOW,
  reporter: process.env.CI ? [['html', { open: 'never' }], ['list']] : 'list',
  snapshotPathTemplate: '{testDir}/__screenshots__/{arg}{ext}',
  expect: {
    timeout: 5_000 * SLOW,
    toHaveScreenshot: {
      animations: 'disabled',
      caret: 'hide',
      scale: 'css',
      stylePath: './e2e/visual/screenshot.css',
    },
  },
  use: {
    baseURL: `http://127.0.0.1:${PORT}`,
    viewport: { width: 1440, height: 900 },
    deviceScaleFactor: 1,
    locale: 'en-NG',
    timezoneId: 'Africa/Lagos',
    colorScheme: 'light',
    trace: 'retain-on-failure',
    // Fonts come from Google over the network, and a font that fails to load is swallowed (screen.ts): the shot
    // silently uses the fallback font. Chromium reaches Google over HTTP/3 (QUIC, on UDP), which some networks
    // drop — net::ERR_QUIC_PROTOCOL_ERROR on every Instrument Sans request while curl (TCP) worked. TCP only.
    launchOptions: { args: ['--disable-quic'] },
  },
  // One project per look (restyle 1d). v1 = what production shows; its baselines and known
  // accessibility list are the ones phase 0 introduced. v2 = the restyle, opened with ?theme=v2,
  // with its own baselines (__screenshots__/v2/) and its own known list (a11y-known-v2.json).
  projects: [
    {
      name: 'v1',
      metadata: { theme: 'v1' },
      use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 900 } },
    },
    {
      name: 'v2',
      metadata: { theme: 'v2' },
      snapshotPathTemplate: '{testDir}/__screenshots__/v2/{arg}{ext}',
      use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 900 } },
    },
  ],
  webServer: {
    // `ng build` directly, not `npm run build`: its prebuild step rewrites environment.prod.ts
    // from environment variables; the committed file is the deterministic default.
    // `production,visual`: the production build with only the environment swapped for
    // environment.visual.ts (the production one with the theme switch on), so ?theme=v2 works.
    command: `npx ng build --configuration production,visual && node e2e/visual/serve-dist.js ${PORT}`,
    url: `http://127.0.0.1:${PORT}`,
    reuseExistingServer: !process.env.CI,
    timeout: 180_000 * SLOW,
  },
});
