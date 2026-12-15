import { expect, test, type Locator, type Page } from '@playwright/test';
import { firstJobId, gotoConsole, openTab } from './support';

/**
 * F8.5: visual snapshots with a committed baseline.
 *
 * Update deliberately: `npm run e2e:update` (or `npx playwright test --update-snapshots`), then
 * review the changed PNGs. Baselines are platform-suffixed by Playwright (-darwin / -linux), so a
 * CI baseline is generated on the CI OS, not copied from a workstation.
 *
 * Everything time- or instance-dependent is masked, and animations are frozen by the config.
 */
function unstable(page: Page): Locator[] {
  return [
    // `.ajm-status` and `.ajm-header__meta` were removed with the previous UI generation; a mask
    // that matches nothing hides a real regression instead of a flaky pixel.
    page.locator('time'),
    page.locator('.ajm-jobdetail__id'),
    page.locator('[data-request-id]'),
    page.locator('svg'),
  ];
}

async function snap(page: Page, name: string): Promise<void> {
  await page.waitForTimeout(300); // let the entry animation settle; animations are disabled in config
  await expect(page).toHaveScreenshot(name, { mask: unstable(page) });
}

test.describe('visual regression (F8.5)', () => {
  test('jobs tab', async ({ page }) => {
    await gotoConsole(page);
    await expect(page.getByRole('heading', { name: 'Jobs', exact: true })).toBeVisible();
    await snap(page, 'jobs.png');
  });

  test('audit tab', async ({ page }) => {
    await gotoConsole(page);
    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: /audit/i }).first()).toBeVisible();
    await snap(page, 'audit.png');
  });

  test('about tab', async ({ page }) => {
    await gotoConsole(page);
    await openTab(page, 'About');
    await expect(page.getByRole('heading', { name: /about/i }).first()).toBeVisible();
    await snap(page, 'about.png');
  });

  test('job detail', async ({ page, request }) => {
    const jobId = await firstJobId(request);
    test.skip(!jobId, 'no job exists on this instance to open');
    await gotoConsole(page, `?job=${encodeURIComponent(jobId!)}`);
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    await snap(page, 'detail.png');
  });
});
