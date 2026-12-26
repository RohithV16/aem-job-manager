import { expect, type Page } from '@playwright/test';
import { openMockConsole, openTab, test } from '../support';

/**
 * Hermetic console specs: the Vite dev server with `?mock=1`, so `src/api/mock.ts` answers every
 * call and the suite needs no AEM instance. This is the project CI runs (`npm run e2e:mock`).
 *
 * Fixtures (12 custom jobs in the default Application scope across
 * ACTIVE/QUEUED/FAILED/SUCCEEDED/STOPPED plus 2 platform jobs, one audit trail,
 * writable admin) come from `src/api/mock.ts`; the numbers below are that fixture's facts.
 */
const MOCK_JOBS = 12;

async function openRailPage(page: Page, name: 'Audit' | 'About' | 'Admin'): Promise<void> {
  await openTab(page, name);
  await expect(page.locator('.ajm-page-heading h1')).toBeVisible();
}

test.describe('mock console shell', () => {
  test('renders the job table from the mock fixtures', async ({ page }) => {
    await openMockConsole(page);
    await expect(page.locator('h2[data-list-heading]')).toContainText(`${MOCK_JOBS} jobs`);

    const rows = page.locator('#ajm-jobs-table [role="row"][data-job-id]');
    // Virtualised: only the rows in view exist in the DOM, the total lives in the heading.
    expect(await rows.count(), 'the mock fixtures should fill more than a screenful').toBeGreaterThanOrEqual(5);
    await expect(page.locator('#ajm-jobs-table [role="row"][data-state="QUEUED"]').first()).toBeVisible();
    await expect(page.locator('#ajm-jobs-table [role="row"][data-state="FAILED"]').first()).toBeVisible();
  });

  // Uncaught client errors fail the test via the shared `pageErrors` fixture in support.ts.
  test('the shell survives a repaint with no client-side error', async ({ page }) => {
    await openMockConsole(page);
    await openRailPage(page, 'Audit');
    await openRailPage(page, 'About');
    await openTab(page, 'Jobs');
    await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
  });
});

test.describe('mock search and filters', () => {
  test('search narrows the list and an unmatched term shows the empty state', async ({ page }) => {
    await openMockConsole(page);
    const heading = page.locator('h2[data-list-heading]');
    const search = page.getByPlaceholder('Search id, topic, queue or result…');

    // "import" matches the three jobs on com/example/payments/import (id + topic + label).
    await search.fill('import');
    await expect(heading).toContainText('3 jobs');

    await search.fill('nothing-matches-this');
    await expect(heading).toContainText('0 jobs');
    const empty = page.locator('.ajm-table__empty');
    await expect(empty).toBeVisible();
    await expect(empty).toContainText('No jobs match');
    await expect(empty).toContainText('nothing-matches-this');

    // The empty state's own recovery control wins back the whole list. (The filters bar has a
    // second "Reset filters" link; scope to the empty state, whose control this is.)
    await empty.getByRole('button', { name: 'Reset filters' }).click();
    await expect(heading).toContainText(`${MOCK_JOBS} jobs`);
  });

  test('the status chip filters to the failed bucket', async ({ page }) => {
    await openMockConsole(page);
    await page.locator('.ajm-chipset').getByRole('button', { name: /^Failed\b/ }).click();
    await expect(page.locator('h2[data-list-heading]')).toContainText('3 failed jobs');
    await expect(page.locator('#ajm-jobs-table [role="row"][data-state="FAILED"]').first()).toBeVisible();
  });
});

test.describe('mock navigation', () => {
  test('a job deep link renders the detail page and Back restores the list', async ({ page }) => {
    // `mock.ts` ids are `job-<index>-<last topic segment>`; job 1 runs on .../payments/import.
    const jobId = 'job-0001-import';
    await page.goto(`/?mock=1&job=${encodeURIComponent(jobId)}`);

    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    await expect(page.locator('.ajm-jobdetail__id')).toHaveAttribute('title', `Copy job id ${jobId}`);

    await page.locator('.ajm-jobdetail [data-autofocus]').first().click();
    await expect(page.locator('.ajm-jobdetail')).toBeHidden();
    await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
  });

  test('the Audit and About tabs render their own pages', async ({ page }) => {
    await openMockConsole(page);
    await openRailPage(page, 'Audit');
    await expect(page.getByRole('heading', { name: 'Audit trail' })).toBeVisible();
    await expect(page.getByRole('table', { name: 'Audit trail records' })).toBeVisible();

    await openRailPage(page, 'About');
    await expect(page.getByRole('heading', { name: 'About this console' })).toBeVisible();
  });

  test('the theme toggle flips the shell between light and dark', async ({ page }) => {
    await openMockConsole(page);
    const shell = page.locator('.ajm-shell').first();
    await expect(shell).toHaveAttribute('data-theme', 'light');

    await page.locator('summary[aria-label="Preferences"]').click();
    await page.getByRole('button', { name: /^Theme: light, switch to dark$/ }).click();
    await expect(shell).toHaveAttribute('data-theme', 'dark');

    await page.getByRole('button', { name: /^Theme: dark, switch to light$/ }).click();
    await expect(shell).toHaveAttribute('data-theme', 'light');
  });

  test('the command palette opens and finds a job', async ({ page }) => {
    await openMockConsole(page);
    await page.getByRole('button', { name: 'Search and commands' }).click();

    const palette = page.getByRole('dialog', { name: 'Command palette' });
    await expect(palette).toBeVisible();
    await palette.getByRole('combobox', { name: 'Search commands and jobs' }).fill('Payments');
    await expect(palette.getByRole('option').filter({ hasText: 'Payments Import' }).first()).toBeVisible();

    await page.keyboard.press('Escape');
    await expect(palette).toBeHidden();
  });
});

test.describe('mock write flows', () => {
  test('stopping a queued job from its row confirms and reports the applied count', async ({ page }) => {
    await openMockConsole(page);
    // The row's own STOP icon is the only write affordance: there is no bulk selection.
    await page.locator('.ajm-chipset').getByRole('button', { name: /^Queued\b/ }).click();
    const row = page.locator('#ajm-jobs-table [role="row"][data-job-id][data-state="QUEUED"]').first();
    await expect(row).toBeVisible();
    await row.locator('[data-action="STOP"]').click();

    const dialog = page.getByRole('dialog');
    await expect(dialog).toBeVisible();
    await expect(dialog.getByRole('heading')).toContainText('Stop');
    await expect(dialog.getByRole('heading')).toContainText('Vendor Ingest');
    // The dry-run plan answers before the reason is typed.
    await expect(dialog).toContainText('1 job will be stopped');

    await dialog.getByPlaceholder('Why is this change being made?').fill('e2e: mock stop');
    await dialog.getByRole('button', { name: 'Stop', exact: true }).click();

    // The outcome is a plain-language toast, not a result region; it auto-dismisses after 5 s.
    const toast = page.locator('.ajm-toast');
    await expect(toast).toBeVisible();
    await expect(toast).toContainText('Job stopped');
  });

  // The mock instance is writable (`capabilities.writable: true`), so there is no "Enable
  // writes" trigger to open; the Admin page still reports that elevation is configured. The
  // dialog itself is covered by the Vitest ElevationDialog tests.
  test('elevation is advertised on the Admin page', async ({ page }) => {
    await openMockConsole(page);
    await expect(page.getByRole('button', { name: 'Enable writes' })).toHaveCount(0);
    await openRailPage(page, 'Admin');
    await expect(page.getByText(/Elevation is available/)).toBeVisible();
  });
});
