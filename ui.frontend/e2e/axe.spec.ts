import { expect } from '@playwright/test';
import { gotoConsole, openTab, requireJob, requireLiveInstance, scanA11y, test } from './support';

/**
 * F8.5: axe on the three tabs and the detail page against a live instance. The hermetic copy in
 * `mock/axe.spec.ts` is what CI gates on; this one proves the same markup inside the AEM shell.
 */

test.describe('axe @a11y', () => {
  test.beforeEach(async ({ request }) => {
    await requireLiveInstance(request);
  });

  test('Jobs tab', async ({ page }) => {
    await gotoConsole(page);
    await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
    // The skeleton is a placeholder, not content: scan the table that replaced it.
    await expect(page.locator('.ajm-table-slot')).toHaveAttribute('data-skeleton', 'false');
    await scanA11y(page);
  });

  test('Audit tab', async ({ page }) => {
    await gotoConsole(page);
    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: /audit/i }).first()).toBeVisible();
    await scanA11y(page);
  });

  test('About tab', async ({ page }) => {
    await gotoConsole(page);
    await openTab(page, 'About');
    await expect(page.getByRole('heading', { name: /about/i }).first()).toBeVisible();
    await scanA11y(page);
  });

  test('Job detail', async ({ page, request }) => {
    const jobId = await requireJob(request);
    await gotoConsole(page, `?job=${encodeURIComponent(jobId)}`);
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    await scanA11y(page);
  });
});
