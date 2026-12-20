import { expect } from '@playwright/test';
import { API_PATH, apiGet, apiPostJson, CONSOLE_PATH, gotoConsole, openTab, requireJob, requireLiveInstance, test } from './support';

/**
 * F8.4: the console's core flows, against the installed package.
 * A broken clientlib path fails the first assertion (no React root).
 *
 * Nothing here skips: a live spec that silently skipped on a missing instance or an empty queue
 * reported green while testing nothing. `requireLiveInstance`/`requireJob` throw instead.
 */
test.describe('AEM Job Manager console @smoke', () => {
  test.beforeEach(async ({ request }) => {
    await requireLiveInstance(request);
  });

  test('the dashboard loads the React shell and the jobs table', async ({ page }) => {
    await gotoConsole(page);
    await expect(page.locator('#aem-job-manager-root')).toBeVisible();
    await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
    // The table may legitimately be empty; either a row or the empty state must render. The
    // empty state is a sibling of the table (no `#ajm-jobs-table` id), marked `data-empty`.
    const rows = page.locator('#ajm-jobs-table [role="row"][data-job-id]');
    const empty = page.locator('.ajm-table--empty[data-empty="true"]');
    await expect(rows.first().or(empty).first()).toBeVisible();
  });

  // Uncaught client errors fail the test via the shared `pageErrors` fixture in support.ts.
  test('all three tabs render without a client-side error', async ({ page }) => {
    await gotoConsole(page);
    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: /audit/i }).first()).toBeVisible();
    await openTab(page, 'About');
    await expect(page.getByRole('heading', { name: /about/i }).first()).toBeVisible();
    await openTab(page, 'Jobs');
    await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
  });

  test('a deep link opens a job and Back restores the list', async ({ page, request }) => {
    const jobId = await requireJob(request);
    await gotoConsole(page, `?job=${encodeURIComponent(jobId)}`);
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    // The visible label truncates a long id; the title carries it in full.
    await expect(page.locator('.ajm-jobdetail__id')).toHaveAttribute('title', `Copy job id ${jobId}`);
    await page.locator('.ajm-jobdetail [data-autofocus]').first().click();
    await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
  });

  test('the CSV export answers with an attachment', async ({ page }) => {
    await gotoConsole(page);
    const href = `${CONSOLE_PATH.replace('.html', '')}/jcr:content/api/list.csv`;
    const response = await page.request.get(href);
    expect(response.status()).toBe(200);
    expect(response.headers()['content-type']).toContain('text/csv');
    expect(await response.text()).toContain('id,topic,topicLabel');
  });

  /**
   * The shipped default is `readOnlyMode=true`, so a row write is not offered at all. The spec
   * asserts whichever configuration is actually running: read-only must *say* it is read-only and
   * hide the action, writable must open the confirm dialog. Neither branch is a skip, and the
   * branch is chosen by what is *visible*, never by a count that silently reads 0.
   */
  // Anchoring on a pre-existing ACTIVE/QUEUED row is racy: consumers drain
  // queues in seconds (verified live), so by the time this test runs any
  // seeded job has finished. Instead: on a writable instance the spec seeds
  // its own job (template replay of an existing one) and asserts immediately;
  // on a read-only instance no live job is needed at all — the banner plus
  // action-free rows are the assertion.
  test('a stoppable job row offers only what the instance allows', async ({ page, request }) => {
    const meta = await apiGet<{ capabilities?: { writable?: boolean } }>(request, `${API_PATH}/meta.model.json`);
    // The same sentence renders in the topbar and the filters bar; scope to one container so
    // the locator stays strict-mode safe on a read-only instance.
    const readOnly = page.locator('.ajm-filters').getByText('Writes are off (read-only mode)');

    if (!meta.capabilities?.writable) {
      await gotoConsole(page);
      await expect(readOnly, 'a read-only instance must say writes are off').toBeVisible();
      const row = page.locator('#ajm-jobs-table [role="row"][data-job-id]').first();
      await expect(row, 'no jobs on this instance — seed one before running this spec').toBeVisible();
      await expect(row.locator('[data-action]')).toHaveCount(0);
      return;
    }

    // Writable: seed a fresh job from an existing job's template, then act at once.
    const sourceId = await requireJob(request);
    const template = await apiGet<{ topic?: string }>(
      request, `${API_PATH}/trigger.json?jobId=${encodeURIComponent(sourceId)}`);
    expect(template.topic, 'seed job must carry a catalog topic').toBeTruthy();
    await gotoConsole(page);
    await apiPostJson<{ jobId?: string }>(
      page.request, `${API_PATH}/trigger.json`,
      {
        topic: template.topic, params: {}, removeKeys: [], templateJobId: sourceId,
        reason: 'e2e row affordance seed', requestId: crypto.randomUUID(),
      },
      { Referer: page.url() });

    await gotoConsole(page);
    // Reload the list now (auto-refresh may be off), then wait for the seeded row:
    // it arrives QUEUED and STOP is offered in both QUEUED and ACTIVE.
    await page.getByRole('button', { name: 'Refresh', exact: true }).click();
    const stop = page.locator('#ajm-jobs-table [data-action="STOP"]').first();
    await expect(stop, 'the freshly seeded job should offer STOP').toBeVisible();
    await stop.click();
    await expect(page.getByRole('dialog')).toBeVisible();
    // Cancel out: this spec proves the affordance, it must not mutate the live instance.
    await page.keyboard.press('Escape');
    await expect(page.getByRole('dialog')).toBeHidden();
  });
});
