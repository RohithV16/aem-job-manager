import AxeBuilder from '@axe-core/playwright';
import { expect, test as base, type APIRequestContext, type Locator, type Page } from '@playwright/test';

/**
 * Shared test type: every spec imports `test` from here so an uncaught client error fails the
 * test that caused it, instead of only the few specs that remembered to listen for `pageerror`.
 * (`console.error` is deliberately not gated: AEM's shell and Vite both log benign errors.)
 */
export const test = base.extend<{ pageErrors: string[] }>({
  pageErrors: async ({ page }, use) => {
    const errors: string[] = [];
    const onError = (error: Error) => errors.push(error.message);
    page.on('pageerror', onError);
    await use(errors);
    page.off('pageerror', onError);
    expect(errors, 'uncaught client errors during the test').toEqual([]);
  },
});

/** The dashboard page ships at this path (content page under /apps). */
export const CONSOLE_PATH = '/apps/aem-job-manager/content/dashboard.html';
export const API_PATH = '/apps/aem-job-manager/content/dashboard/jcr:content/api';

export async function gotoConsole(page: Page, query = ''): Promise<void> {
  await page.goto(`${CONSOLE_PATH}${query}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#aem-job-manager-root').waitFor({ state: 'visible' });
}

/**
 * Switch console section through the rail: Jobs is a *view* in the Views nav, Audit/About/Admin are
 * pages in the System nav. Both live in the sidebar `aside[aria-label="Console sections"]`.
 */
export async function openTab(page: Page, label: 'Jobs' | 'Audit' | 'About' | 'Admin'): Promise<void> {
  if (label === 'Jobs') {
    await page.getByRole('navigation', { name: 'Views' }).getByRole('button', { name: /^Jobs\b/ }).click();
    return;
  }
  await page.getByRole('navigation', { name: 'System' }).getByRole('button', { name: label, exact: true }).click();
}

/** Open the hermetic console (`?mock=1` against the Vite dev server) and wait for the shell. */
export async function openMockConsole(page: Page, query = ''): Promise<void> {
  await page.goto(`/?mock=1${query}`);
  await expect(page.locator('#aem-job-manager-root')).toBeVisible();
  if (query.includes('job=')) {
    // A deep link lands on the detail page: there is no Jobs heading or table slot to wait for.
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    return;
  }
  await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
  // The skeleton is a placeholder: never assert on rows before the real table replaced it.
  await expect(page.locator('.ajm-table-slot')).toHaveAttribute('data-skeleton', 'false');
}

/**
 * Fail fast when the instance is unreachable or the package is not installed. Live specs used to
 * `test.skip` on a missing instance, which turned a misconfigured CI/local run into a green one.
 */
let liveCheckedAt = 0;

export async function requireLiveInstance(request: APIRequestContext): Promise<void> {
  // `meta` counts against the server's per-user scan rate limit (60/min), and
  // every live spec calls this in `beforeEach` — re-checking per test trips
  // 429s that then fail unrelated tests. A short TTL keeps the fail-fast
  // guarantee at suite start without spending the budget on every test.
  if (Date.now() - liveCheckedAt < 15_000) return;
  // 429 is transient (the previous suite spent this minute's scan budget):
  // back off and retry a few times instead of failing an unrelated test.
  // Any other non-OK still fails fast below.
  let response = await request.get(`${API_PATH}/meta.model.json`);
  for (let attempt = 0; response.status() === 429 && attempt < 5; attempt += 1) {
    await new Promise((resolve) => { setTimeout(resolve, 6_000); });
    response = await request.get(`${API_PATH}/meta.model.json`);
  }
  if (!response.ok()) {
    throw new Error(
      `AEM is not reachable at ${API_PATH}/meta.model.json (HTTP ${response.status()}). `
      + 'Start the local SDK with the `all` package installed, or point AJM_E2E_BASE_URL at a running instance.',
    );
  }
  liveCheckedAt = Date.now();
}

/**
 * The first job id, or a clear failure — never a skip. Live specs that deep-link or act on a job
 * need one to exist; a silent skip hid an empty queue as "all green".
 */
export async function requireJob(request: APIRequestContext): Promise<string> {
  // Same transient-429 backoff as `requireLiveInstance` (`list` is also a scan operation).
  let response = await request.get(`${API_PATH}/list.model.json?limit=1`);
  for (let attempt = 0; response.status() === 429 && attempt < 5; attempt += 1) {
    await new Promise((resolve) => { setTimeout(resolve, 6_000); });
    response = await request.get(`${API_PATH}/list.model.json?limit=1`);
  }
  if (!response.ok()) {
    throw new Error(
      `Could not read ${API_PATH}/list.model.json (HTTP ${response.status()}); is the AEM instance up and authenticated?`,
    );
  }
  const body = (await response.json()) as { jobs?: Array<{ id?: string }> };
  const id = body.jobs?.[0]?.id;
  if (!id) {
    throw new Error('No Sling jobs exist on this instance; seed jobs before running live E2E tests.');
  }
  return id;
}

/** Wait until webfonts have loaded, so text metrics stop moving under axe and screenshots. */
export async function waitForFonts(page: Page): Promise<void> {
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
}

/**
 * Axe over the console root (the Granite shell around it is AEM's product UI, not this project's
 * markup). Acceptance: zero serious or critical violations — asserted by impact, so a new rule
 * with low impact does not turn the build red without a human decision.
 */
export async function scanA11y(page: Page): Promise<void> {
  await expect(page.locator('#aem-job-manager-root')).toBeVisible();
  // Webfonts change text metrics: scanning before they land measures a layout nobody sees.
  await waitForFonts(page);
  await waitForViewsSettled(page);
  // The arena is `reducedMotion: 'reduce'`, so entry fades and row animations are `animation: none`
  // — there is no half-faded opacity for axe to blend into a contrast false positive, which is why
  // this needs no sleep. (The one continuous rhythm, the liveness pulse, is not a colour change.)
  // axe bundles its own playwright-core; the runtime object is compatible, the types are not.
  const builder = new AxeBuilder({ page: page as never }).include('#aem-job-manager-root');
  // Portalled overlays (confirm/elevation dialogs, command palette, toasts) render on
  // `document.body`, outside the console root — include them when one is open.
  if (await page.locator('.ajm-portal').count() > 0) {
    builder.include('.ajm-portal');
  }
  const results = await builder
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'])
    // Gridcells are value-bearing structures, not controls: a status cell legitimately carries
    // sr-only description text (referenced by `aria-describedby`) beside its pill, and axe counts
    // that clipped text as "visible", so no label can contain it. `valueTextRoles` marks those
    // nodes incomplete instead of violations; buttons remain fully checked. The check options
    // replace the defaults wholesale, so the built-in roles and thresholds are repeated here.
    .options({
      rules: {
        'label-content-name-mismatch': {
          checks: {
            'label-content-name-mismatch': {
              options: {
                pixelThreshold: 0.1,
                occurrenceThreshold: 3,
                valueTextRoles: ['gridcell', 'switch', 'checkbox', 'radio', 'menuitemcheckbox', 'menuitemradio'],
              },
            },
          },
        },
      },
    } as never)
    .analyze();
  const blocking = results.violations.filter(
    (violation) => violation.impact === 'serious' || violation.impact === 'critical',
  );
  expect(
    blocking,
    blocking
      .map((v) => `${v.id} (${v.impact}): ${v.help}\n  ${v.nodes.map((n) => n.target.join(' ')).join('\n  ')}`)
      .join('\n'),
  ).toEqual([]);
}

/**
 * Wait until whichever view is on screen has finished its async load. The Jobs tab settles via
 * the table slot's flags; Audit, About and Job detail render their headings immediately and fill
 * in behind them (`Loading audit…`, `CHECKING` pills, `Loading job…`), so scanning or shooting
 * on the heading alone races the query. Absent indicators (the other tabs) pass immediately.
 */
export async function waitForViewsSettled(page: Page): Promise<void> {
  await expect(page.getByText('Loading audit…')).toBeHidden();
  await expect(page.getByText('Loading job…')).toBeHidden();
  await expect(page.locator('text=CHECKING')).toHaveCount(0);
}

/** Wait for the fonts and the list's own settle flag instead of sleeping for a guessed 300 ms. */
export async function settle(page: Page): Promise<void> {
  await waitForFonts(page);
  await waitForViewsSettled(page);
  const slot = page.locator('.ajm-table-slot');
  if (await slot.count() > 0) {
    await expect(slot).toHaveAttribute('data-skeleton', 'false');
    await expect(slot).toHaveAttribute('data-settle', 'false');
  }
}

/**
 * Screenshot with the caller's masks. `toHaveScreenshot` retries until two consecutive shots
 * match, so a late repaint is absorbed without a fixed delay.
 */
export async function snap(page: Page, name: string, mask: Locator[] = []): Promise<void> {
  await settle(page);
  await expect(page).toHaveScreenshot(name, { mask });
}

/**
 * A Granite CSRF token for the authenticated session (required on write requests).
 *
 * The token is bound to the session that fetched it. Under Basic auth Sling answers statelessly
 * and never binds one, so a token fetched through the bare `request` fixture is rejected 403 on
 * POST. Callers doing writes must pass a browser-context request (`page.request`), which carries
 * the real session the app itself uses.
 */
export async function csrfToken(request: APIRequestContext): Promise<string> {
  const response = await request.get('/libs/granite/csrf/token.json');
  if (!response.ok()) {
    throw new Error(`Could not fetch a CSRF token from /libs/granite/csrf/token.json (HTTP ${response.status()}).`);
  }
  const body = (await response.json()) as { token?: string };
  if (!body.token) {
    throw new Error('The CSRF token endpoint returned no `token` field.');
  }
  return body.token;
}

/**
 * GET a model JSON path (relative to the instance, e.g. `${API_PATH}/list.model.json?limit=1`) and
 * parse the body. Throws with the status and body on a non-2xx answer.
 */
export async function apiGet<T>(request: APIRequestContext, path: string): Promise<T> {
  const response = await request.get(path);
  if (!response.ok()) {
    throw new Error(`GET ${path} returned HTTP ${response.status()}: ${await response.text()}`);
  }
  return (await response.json()) as T;
}

/**
 * POST `data` as JSON to `path` with a CSRF token attached. The header is `CSRF-Token` — the
 * name the app itself sends (`src/api/client.ts`); Granite's filter rejects the POST without it.
 * Request-level helpers like `apiGet` return the parsed body; a non-2xx response throws with the
 * server's message.
 */
export async function apiPostJson<T>(
  request: APIRequestContext,
  path: string,
  data: unknown,
  headers: Record<string, string> = {},
): Promise<T> {
  const token = await csrfToken(request);
  const response = await request.post(path, {
    data,
    headers: { 'CSRF-Token': token, ...headers },
  });
  if (!response.ok()) {
    throw new Error(`POST ${path} returned HTTP ${response.status()}: ${await response.text()}`);
  }
  return (await response.json()) as T;
}
