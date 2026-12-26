import { expect, type Locator, type Page } from '@playwright/test';
import { openMockConsole, openTab, snap, test } from '../support';

/**
 * Hermetic visual regression: the live `visual.spec.ts` screens against `?mock=1` fixtures, so
 * layout regressions fail in CI without an AEM instance. Baselines are named `*-mock.png` and
 * platform-suffixed by Playwright (`-mock-darwin` / `-mock-linux`) — never copy across platforms.
 *
 * Fixture timestamps are relative to `Date.now()` at module load, so every rendered clock string
 * moves between runs: relative times, the liveness countdown, audit timestamps and the detail
 * page's date/duration values are masked. The rest of the mock audit trail is fixed data, so
 * unlike the live suite the audit rows themselves need no mask. Icons stay unmasked on purpose
 * (see live spec).
 */
function unstable(page: Page): Locator[] {
  return [
    page.locator('.ajm-table__time'),
    page.locator('.ajm-liveness'),
    page.locator('.ajm-jobdetail__id'),
    page.locator('.ajm-table--audit tr td:first-child'),
    // Audit defaults to the last seven UTC days, so the date inputs change every calendar day.
    page.locator('.ajm-audit-filters input[type="date"]'),
    page.locator('.ajm-kv div:has(> dt:text-is("Created")) dd'),
    page.locator('.ajm-kv div:has(> dt:text-is("Started")) dd'),
    page.locator('.ajm-kv div:has(> dt:text-is("Finished")) dd'),
    page.locator('.ajm-kv div:has(> dt:text-is("Duration")) dd'),
    // Parked captured-at clocks are relative to the fixture load time, like the table times.
    page.locator('.ajm-table--parked [role="cell"]:nth-child(2)'),
  ];
}

async function shot(page: Page, name: string): Promise<void> {
  await snap(page, name, unstable(page));
}

test.describe('mock visual regression @visual', () => {
  test('jobs tab', async ({ page }) => {
    await openMockConsole(page);
    await shot(page, 'jobs.png');
  });

  test('audit tab', async ({ page }) => {
    await openMockConsole(page);
    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: /audit/i }).first()).toBeVisible();
    await shot(page, 'audit.png');
  });

  test('about tab', async ({ page }) => {
    await openMockConsole(page);
    await openTab(page, 'About');
    await expect(page.getByRole('heading', { name: /about/i }).first()).toBeVisible();
    await shot(page, 'about.png');
  });

  test('job detail', async ({ page }) => {
    await openMockConsole(page, '&job=job-0001-import');
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    await shot(page, 'detail.png');
  });

  test('trigger job', async ({ page }) => {
    await openMockConsole(page);
    await page.getByRole('navigation', { name: 'Views' }).getByRole('button', { name: 'Trigger job' }).click();
    await expect(page.getByRole('heading', { level: 1, name: 'Trigger job' })).toBeVisible();
    await shot(page, 'trigger.png');
  });

  test('parked failures', async ({ page }) => {
    await openMockConsole(page);
    await page.getByRole('navigation', { name: 'Views' }).getByRole('button', { name: /^Parked/ }).click();
    await expect(page.getByRole('table', { name: 'Parked failures' })).toBeVisible();
    await shot(page, 'parked.png');
  });
});
