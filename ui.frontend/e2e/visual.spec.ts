import { expect, type Locator, type Page } from '@playwright/test';
import { gotoConsole, openTab, requireJob, requireLiveInstance, snap, test } from './support';

/**
 * F8.5: visual snapshots with a committed baseline.
 *
 * Update deliberately: `npm run e2e:update`, then review the changed PNGs. Baselines are
 * platform-suffixed by Playwright
 * (-darwin / -linux), so a CI baseline is generated on the CI OS, not copied from a workstation.
 *
 * Everything time- or instance-dependent is masked, and animations are frozen by the config.
 * Icons are deliberately NOT masked: masking every `<svg>` hid the regressions this suite exists
 * to catch (a moved or missing icon is exactly the pixel change worth failing on).
 */
function unstable(page: Page): Locator[] {
  return [
    // Relative timestamps ("2h ago") and the liveness countdown tick between runs; there is no
    // `<time>` element in the app, these classes are where the moving text actually lives.
    page.locator('.ajm-table__time'),
    page.locator('.ajm-liveness'),
    page.locator('.ajm-jobdetail__id'),
    page.locator('[data-request-id]'),
    // The audit ledger is instance history: every write, refusal, read and CSV export appends a
    // record, including the export the `normal` project runs just before this one. Masking the
    // rows keeps the heading, filters and column header — the layout — while letting the process
    // that runs `npm run e2e` (normal, then visual) pass without a ledger snapshot diff.
    page.locator('.ajm-table--audit .ajm-table__scroll'),
  ];
}

async function shot(page: Page, name: string): Promise<void> {
  await snap(page, name, unstable(page));
}

test.describe('visual regression @visual', () => {
  test.beforeEach(async ({ request }) => {
    await requireLiveInstance(request);
  });

  test('jobs tab', async ({ page }) => {
    await gotoConsole(page);
    await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
    await shot(page, 'jobs.png');
  });

  test('audit tab', async ({ page }) => {
    await gotoConsole(page);
    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: /audit/i }).first()).toBeVisible();
    await shot(page, 'audit.png');
  });

  test('about tab', async ({ page }) => {
    await gotoConsole(page);
    await openTab(page, 'About');
    await expect(page.getByRole('heading', { name: /about/i }).first()).toBeVisible();
    await shot(page, 'about.png');
  });

  test('job detail', async ({ page, request }) => {
    const jobId = await requireJob(request);
    await gotoConsole(page, `?job=${encodeURIComponent(jobId)}`);
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    await shot(page, 'detail.png');
  });
});
