import { defineConfig, devices } from '@playwright/test';

/**
 * F8.4/F8.5: Playwright projects, split by what they need to run.
 *
 *   mock     hermetic UI tests against the Vite dev server with `?mock=1` — no AEM, so CI runs it.
 *   normal   live functional console flows + axe accessibility scans (Chromium).
 *   api      live HTTP request specs (no browser, `request` fixture only).
 *   visual   live visual-regression snapshots against committed OS-specific baselines.
 *   webkit   the `normal` specs on WebKit; needs the WebKit browser installed.
 *   firefox  the `normal` specs on Firefox; needs the Firefox browser installed.
 *
 *   npm run e2e        # everything: mock + normal + api + visual + webkit + firefox
 *   npm run e2e:mock   # hermetic subset only, no AEM needed (what CI runs)
 *   npm run e2e:update # rewrite visual baselines (mock + live; review the PNG diff)
 *
 * One project at a time: `npx playwright test --project=normal` (or `--grep @smoke` / `@a11y`).
 * The live projects need a running local SDK with the `all` package installed
 * (`./scripts/deploy-local.sh`); never copy a baseline PNG across platforms (`-darwin`/`-linux`).
 * The `mock` project sets `fullyParallel: true` (each test has its own fixture/server state), while
 * the shared config still caps `workers` at 1 and live projects keep one context at a time against AEM.
 */
const MOCK_BASE_URL = 'http://localhost:5173';
const baseURL = process.env.AJM_E2E_BASE_URL ?? 'http://localhost:4502';
const user = process.env.AJM_E2E_USER ?? 'admin';
const pass = process.env.AJM_E2E_PASS ?? 'admin';
// AEM answers an unauthenticated HTML request with the login page (200), not a 401 challenge, so
// httpCredentials alone never fires. Basic auth is accepted by Sling for the local SDK.
// Token/IMS environments replace the header wholesale via AJM_E2E_AUTH_HEADER (e.g. `Bearer …`).
const basic = process.env.AJM_E2E_AUTH_HEADER
  ?? `Basic ${Buffer.from(`${user}:${pass}`).toString('base64')}`;
// The Vite dev server is only for the hermetic `mock` project: `?mock=1` needs `import.meta.env.DEV`,
// so a production preview would disable the mock branch entirely. Live projects talk to AEM on
// :4502 and must not boot Vite. `e2e`/`e2e:mock` set AJM_E2E_MOCK=1; the argv check covers bare
// invocations (`--project=mock`, `--project mock`, `-p mock`, or a positional `e2e/mock/...` path).
function argvWantsMock(argv: string[]): boolean {
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg.includes('project=mock') || arg === 'e2e/mock' || arg.startsWith('e2e/mock/')) return true;
    if ((arg === '--project' || arg === '-p') && argv[i + 1] === 'mock') return true;
  }
  return false;
}
const wantsMock = process.env.AJM_E2E_MOCK === '1' || argvWantsMock(process.argv);

export default defineConfig({
  testDir: './e2e',
  timeout: 60_000,
  expect: {
    timeout: 15_000,
    toHaveScreenshot: {
      animations: 'disabled',
      caret: 'hide',
      // A 0.01 ratio allowed ~13k changed pixels on a 1440x900 page — a moved 14px icon hides in
      // that. 0.002 is ~2.6k pixels of slack for font rasterisation, and `threshold` decides what
      // counts as a changed pixel in the first place (0.2 = only a visible colour step).
      maxDiffPixelRatio: 0.002,
      threshold: 0.2,
      scale: 'css',
    },
  },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  // Reports and failure artefacts stay inside ui.frontend/ (this config's directory) and are
  // gitignored — Playwright is a local/CI diagnostic, never a committed artefact.
  outputDir: 'test-results',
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
  // Only a run that includes the `mock` project starts Vite; live runs never navigate to it.
  // `reuseExistingServer` keeps a dev server an operator already has on 5173.
  webServer: wantsMock
    ? {
        command: 'npm run dev -- --port 5173 --strictPort',
        url: MOCK_BASE_URL,
        reuseExistingServer: true,
        timeout: 120_000,
      }
    : undefined,
  projects: [
    {
      // Hermetic: the app's `?mock` branch serves fixtures from `src/api/mock.ts`, so these specs
      // run in CI with no AEM instance. Fully parallel: no shared server state to protect, unlike
      // the live projects which keep the global `workers: 1`.
      name: 'mock',
      fullyParallel: true,
      testMatch: /e2e\/mock\/.*\.spec\.ts/,
      use: {
        ...devices['Desktop Chrome'],
        baseURL: MOCK_BASE_URL,
        viewport: { width: 1440, height: 900 },
        // AEM basic auth must not leak into the dev-server origin.
        extraHTTPHeaders: {},
        httpCredentials: undefined,
      },
    },
    {
      // Functional console flows + axe accessibility scans against a real instance.
      name: 'normal',
      testMatch: /e2e\/(console|axe)\.spec\.ts/,
      use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 900 } },
    },
    {
      // Live HTTP request specs: no browser, no rendering.
      name: 'api',
      testMatch: /e2e\/api\.spec\.ts/,
      use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 900 } },
    },
    {
      // Visual regression snapshots against committed OS-specific baselines.
      name: 'visual',
      testMatch: /e2e\/visual\.spec\.ts/,
      use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 900 } },
    },
    {
      // The functional specs on WebKit, part of the full `npm run e2e` run.
      name: 'webkit',
      testMatch: /e2e\/(console|axe)\.spec\.ts/,
      use: { ...devices['Desktop Safari'] },
    },
    {
      // The functional specs on Firefox: Gecko layout/engine differences the
      // Chromium + WebKit projects cannot see. Local/live only, like `webkit`.
      name: 'firefox',
      testMatch: /e2e\/(console|axe)\.spec\.ts/,
      use: { ...devices['Desktop Firefox'], viewport: { width: 1440, height: 900 } },
    },
  ],
});
