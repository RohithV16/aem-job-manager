import { expect, test } from '@playwright/test';
import { CONSOLE_PATH, firstJobId, gotoConsole, openTab } from './support';

/**
 * F8.4: the console's core flows, against the installed package.
 * A broken clientlib path fails the first assertion (no React root).
 */
test.describe('AEM Job Manager console', () => {
  test('the dashboard loads the React shell and the jobs table', async ({ page }) => {
    await gotoConsole(page);
    await expect(page.locator('#aem-job-manager-root')).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Jobs', exact: true })).toBeVisible();
    // The table may legitimately be empty; either a row or the empty state must render.
    const rows = page.locator('#ajm-jobs-table [role="row"]');
    const empty = page.getByText(/no jobs match|nothing to show|no jobs/i);
    await expect(rows.first().or(empty).first()).toBeVisible();
  });

  test('all three tabs render without a client-side error', async ({ page }) => {
    const errors: string[] = [];
    page.on('pageerror', (error) => errors.push(error.message));
    await gotoConsole(page);
    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: /audit/i }).first()).toBeVisible();
    await openTab(page, 'About');
    await expect(page.getByRole('heading', { name: /about/i }).first()).toBeVisible();
    await openTab(page, 'Jobs');
    await expect(page.getByRole('heading', { name: 'Jobs', exact: true })).toBeVisible();
    expect(errors).toEqual([]);
  });

  test('a deep link opens a job and Back restores the list', async ({ page, request }) => {
    const jobId = await firstJobId(request);
    test.skip(!jobId, 'no job exists on this instance to deep-link');
    await gotoConsole(page, `?job=${encodeURIComponent(jobId!)}`);
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    // The visible label truncates a long id; the title carries it in full.
    await expect(page.locator('.ajm-jobdetail__id')).toHaveAttribute('title', `Copy job id ${jobId}`);
    await page.locator('.ajm-jobdetail [data-autofocus]').first().click();
    await expect(page.getByRole('heading', { name: 'Jobs', exact: true })).toBeVisible();
  });

  test('the CSV export answers with an attachment', async ({ page }) => {
    await gotoConsole(page);
    const href = `${CONSOLE_PATH.replace('.html', '')}/jcr:content/api/list.csv`;
    const response = await page.request.get(href);
    expect(response.status()).toBe(200);
    expect(response.headers()['content-type']).toContain('text/csv');
    expect(await response.text()).toContain('id,topic,topicLabel');
  });

  test('read-only mode refuses a bulk write without a dialog confirm', async ({ page, request }) => {
    const jobId = await firstJobId(request);
    test.skip(!jobId, 'no job exists on this instance to act on');
    await gotoConsole(page, '?state=QUEUED');
    const checkbox = page.locator('#ajm-jobs-table [role="checkbox"]').first();
    test.skip((await checkbox.count()) === 0, 'no queued job row to select');
    await checkbox.click();
    const stop = page.locator('[data-bulk-action="STOP"]');
    if ((await stop.count()) === 0) {
      test.skip(true, 'STOP is not offered in this configuration');
    }
    await stop.click();
    // Shipped default is readOnlyMode=true: the API refuses and the UI reports it, never a 500.
    await expect(page.locator('[data-action-result], .ajm-inline-error, .ajm-toast').first())
      .toBeVisible();
  });
});
