import { expect } from '@playwright/test';
import { openMockConsole, openTab, scanA11y, test } from '../support';

/**
 * Hermetic axe: the same scans as the live `axe.spec.ts`, against `?mock=1` fixtures, so CI
 * gates accessibility on every PR without an AEM instance. Acceptance lives in `scanA11y`.
 */
test.describe('mock axe @a11y', () => {
  test('Jobs tab', async ({ page }) => {
    await openMockConsole(page);
    await scanA11y(page);
  });

  test('Audit tab', async ({ page }) => {
    await openMockConsole(page);
    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: /audit/i }).first()).toBeVisible();
    await scanA11y(page);
  });

  test('About tab', async ({ page }) => {
    await openMockConsole(page);
    await openTab(page, 'About');
    await expect(page.getByRole('heading', { name: /about/i }).first()).toBeVisible();
    await scanA11y(page);
  });

  test('Job detail', async ({ page }) => {
    // `mock.ts` job 1: ACTIVE Payments Import.
    await openMockConsole(page, '&job=job-0001-import');
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    await scanA11y(page);
  });

  test('Trigger job page', async ({ page }) => {
    await openMockConsole(page);
    await page.getByRole('navigation', { name: 'Views' }).getByRole('button', { name: 'Trigger job' }).click();
    await expect(page.getByRole('heading', { level: 1, name: 'Trigger job' })).toBeVisible();
    await scanA11y(page);
  });

  test('Parked failures segment', async ({ page }) => {
    await openMockConsole(page);
    await page.getByRole('navigation', { name: 'Views' }).getByRole('button', { name: /^Parked/ }).click();
    await expect(page.getByRole('table', { name: 'Parked failures' })).toBeVisible();
    await scanA11y(page);
  });

  test('command palette overlay', async ({ page }) => {
    await openMockConsole(page);
    await page.getByRole('button', { name: 'Search and commands' }).click();
    await expect(page.getByRole('dialog', { name: 'Command palette' })).toBeVisible();
    // The palette portals to `document.body`; scanA11y includes `.ajm-portal` when present.
    await scanA11y(page);
  });
});
