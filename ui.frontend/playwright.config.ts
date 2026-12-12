import { defineConfig, devices } from '@playwright/test';

/**
 * F8.4: Playwright against a real AEM instance. This is deliberately NOT part of `mvn verify`:
 * the Maven build must work with no Docker/quickstart (and does). Run it with one command:
 *
 *   AJM_E2E_BASE_URL=http://localhost:4502 npm run e2e
 *
 * The instance must have the `all` package installed (`mvn -PautoInstallSinglePackage`).
 * `npm run e2e:update` rewrites the committed visual baselines.
 */
const baseURL = process.env.AJM_E2E_BASE_URL ?? 'http://localhost:4502';
const user = process.env.AJM_E2E_USER ?? 'admin';
const pass = process.env.AJM_E2E_PASS ?? 'admin';
// AEM answers an unauthenticated HTML request with the login page (200), not a 401 challenge, so
// httpCredentials alone never fires. Basic auth is accepted by Sling for the local SDK.
const basic = `Basic ${Buffer.from(`${user}:${pass}`).toString('base64')}`;

export default defineConfig({
  testDir: './e2e',
  timeout: 60_000,
  expect: {
    timeout: 15_000,
    toHaveScreenshot: {
      animations: 'disabled',
      caret: 'hide',
      maxDiffPixelRatio: 0.01,
    },
  },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [['list'], ['html', { open: 'never', outputFolder: 'playwright-report' }]],
  use: {
    baseURL,
    httpCredentials: { username: user, password: pass },
    extraHTTPHeaders: { Authorization: basic },
    ignoreHTTPSErrors: true,
    viewport: { width: 1440, height: 900 },
    colorScheme: 'light',
    contextOptions: { reducedMotion: 'reduce' },
    locale: 'en-US',
    timezoneId: 'UTC',
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 900 } },
    },
  ],
});
