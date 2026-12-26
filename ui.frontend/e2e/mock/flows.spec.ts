import { expect, type Page } from '@playwright/test';
import { openMockConsole, openTab, scanA11y, test } from '../support';

/**
 * Hermetic flow coverage beyond the shell smoke specs in `console.spec.ts`:
 * every write action, the Trigger dashboard, the job popup and its tabs,
 * pins, scope/topic/window/sort filters, shared views, keyboard entry
 * points, preferences, audit filters, the Parked segment, and the
 * missing-job edge. Fixture facts are `src/api/mock.ts` (14 jobs: 12 custom
 * fixtures — 2 ACTIVE, 1 QUEUED, 3 FAILED, 1 STOPPED, 5 SUCCEEDED — plus
 * 2 SUCCEEDED platform jobs; the default Application scope shows the 12
 * custom jobs, created 7 minutes apart, newest first; 3 parked records from
 * the FAILED custom jobs).
 */
async function confirmAction(page: Page, confirmName: string, expectedToast: string, reason = 'e2e: flow check'): Promise<void> {
  const dialog = page.getByRole('dialog').last();
  await expect(dialog).toBeVisible();
  await dialog.getByPlaceholder('Why is this change being made?').fill(reason);
  await dialog.getByRole('button', { name: confirmName, exact: true }).click();
  // Plain-language outcome toast ("Job retried", …), not a result region.
  await expect(page.locator('.ajm-toast').filter({ hasText: expectedToast })).toBeVisible();
}

test.describe('mock write actions beyond STOP', () => {
  test('retrying a failed job from its row confirms and reports the outcome', async ({ page }) => {
    await openMockConsole(page);
    await page.locator('.ajm-chipset').getByRole('button', { name: /^Failed\b/ }).click();
    const row = page.locator('#ajm-jobs-table [role="row"][data-job-id][data-state="FAILED"]').first();
    await row.locator('[data-action="RETRY"]').click();
    await expect(page.getByRole('dialog').last().getByRole('heading')).toContainText('Retry');
    await confirmAction(page, 'Retry', 'Job retried');
  });

  test('requeueing a succeeded job from its detail page confirms and reports', async ({ page }) => {
    await openMockConsole(page, '&job=job-0005-sync');
    await page.locator('.ajm-jobdetail [data-action="REQUEUE"]').click();
    await expect(page.getByRole('dialog').last().getByRole('heading')).toContainText('Requeue');
    await confirmAction(page, 'Requeue', 'Job requeued');
  });

  test('removing a succeeded job from its inline detail actions confirms and reports', async ({ page }) => {
    // Every applicable action is inline now (no More overflow menu); Remove is last.
    await openMockConsole(page, '&job=job-0005-sync');
    await page.locator('.ajm-jobdetail [data-action="REMOVE"]').click();
    await expect(page.getByRole('dialog').last().getByRole('heading')).toContainText('Remove');
    await confirmAction(page, 'Remove', 'Job removed');
    // A removed open job closes back to the list, and the refetched list no longer shows it.
    await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
    await expect(page.locator('#ajm-jobs-table [role="row"][data-job-id="job-0005-sync"]')).toHaveCount(0);
  });

  test('cancelling a stop confirmation with Escape applies nothing', async ({ page }) => {
    await openMockConsole(page);
    await page.locator('.ajm-chipset').getByRole('button', { name: /^Queued\b/ }).click();
    const row = page.locator('#ajm-jobs-table [role="row"][data-job-id][data-state="QUEUED"]').first();
    await row.locator('[data-action="STOP"]').click();
    await expect(page.getByRole('dialog').last()).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(page.getByRole('dialog').last()).toBeHidden();
    await expect(page.locator('.ajm-toast')).toHaveCount(0);
  });
});

test.describe('mock job popup, tabs and pins', () => {
  test('the row Open control opens the popup; tabs switch panels; Escape closes it', async ({ page }) => {
    await openMockConsole(page);
    const row = page.locator('#ajm-jobs-table [role="row"][data-job-id="job-0001-import"]');
    await row.getByRole('button', { name: /^Open Payments Import/ }).click();

    const popup = page.getByRole('dialog', { name: 'Job detail' });
    await expect(popup).toBeVisible();
    await expect(popup.getByRole('tab', { name: /Phases/ })).toBeVisible();

    await popup.getByRole('tab', { name: /Logs/ }).click();
    await expect(popup.locator('[role="tabpanel"]')).toContainText('Payload received');

    await popup.getByRole('tab', { name: /Properties/ }).click();
    await expect(popup.locator('[role="tabpanel"]')).toContainText('payloadPath');

    await page.keyboard.press('Escape');
    await expect(popup).toBeHidden();
    await expect(page.getByRole('heading', { level: 1, name: 'Jobs', exact: true })).toBeVisible();
  });

  test('refused actions are not offered: no Retry on an ACTIVE job, STOP stays inline', async ({ page }) => {
    // job-0001-import is ACTIVE: STOP applies, RETRY is refused by policy and
    // therefore not rendered at all (there is no overflow menu any more).
    await openMockConsole(page, '&job=job-0001-import');
    const detail = page.locator('.ajm-jobdetail');
    await expect(detail.locator('[data-action="STOP"]')).toBeVisible();
    await expect(detail.locator('[data-action="RETRY"]')).toHaveCount(0);
    await expect(detail.locator('[data-action="REMOVE"]')).toHaveCount(0);
    await expect(page.locator('.ajm-jobdetail__more')).toHaveCount(0);
  });

  test('pinning from detail adds a rail pin and unpinning removes it', async ({ page }) => {
    await openMockConsole(page, '&job=job-0001-import');
    await page.getByRole('button', { name: 'Pin Payments Import', exact: true }).click();
    const pinned = page.getByRole('navigation', { name: 'Pinned jobs' });
    await expect(pinned.getByText('Payments Import')).toBeVisible();

    // The rail's own Unpin (X) shares the accessible name; scope to the detail page's button.
    await page.locator('.ajm-jobdetail').getByRole('button', { name: 'Unpin Payments Import', exact: true }).click();
    await expect(pinned).toBeHidden();
  });

  test('an unknown job id shows the missing-job state, not a blank page', async ({ page }) => {
    await page.goto('/?mock=1&job=no-such-job');
    await expect(page.getByText('This job is no longer available')).toBeVisible();
    await expect(page.getByText(/Nothing in the job history matches/)).toBeVisible();
  });
});

test.describe('mock trigger dashboard', () => {
  async function openTrigger(page: Page): Promise<void> {
    await openMockConsole(page);
    await page.getByRole('navigation', { name: 'Views' }).getByRole('button', { name: 'Trigger job' }).click();
    await expect(page.getByRole('heading', { level: 1, name: 'Trigger job' })).toBeVisible();
  }

  test('submit stays disabled until a topic and a long-enough reason are given', async ({ page }) => {
    await openTrigger(page);
    const submit = page.getByRole('button', { name: 'Trigger job now' });
    await expect(submit).toBeDisabled();

    await page.locator('.ajm-trigger select').first().selectOption('com/example/payments/import');
    await expect(submit).toBeDisabled();
    // The mock's minimum reason length is 3, so 2 characters must stay disabled.
    await page.locator('#ajm-trigger-reason').fill('e2');
    await expect(submit).toBeDisabled();
    await page.locator('#ajm-trigger-reason').fill('e2e');
    await expect(submit).toBeEnabled();
  });

  test('triggering with a typed parameter reports success', async ({ page }) => {
    await openTrigger(page);
    await page.locator('.ajm-trigger select').first().selectOption('com/example/payments/import');

    await page.getByRole('button', { name: /Add parameter/ }).click();
    // Selecting the topic auto-prefills template rows, so the new row is the LAST one.
    const newRow = page.locator('.ajm-trigger__row').last();
    await newRow.getByLabel(/Parameter name/).fill('source');
    await page.getByLabel(/Parameter value source/).fill('e2e-suite');

    await page.locator('#ajm-trigger-reason').fill('e2e trigger flow');
    await page.getByRole('button', { name: 'Trigger job now' }).click();

    await expect(page.locator('.ajm-toast')).toContainText('Job triggered');
    // Mock mode creates the stub id `mock-triggered-job`, which `mockDetail`
    // serves as a QUEUED Payments Import job — post-submit navigation lands on it.
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    await expect(page.locator('.ajm-jobdetail')).toContainText('Payments Import');
  });

  test('Trigger new job with same params from detail lands on the Trigger page', async ({ page }) => {
    await openMockConsole(page, '&job=job-0004-import');
    await page.locator('.ajm-jobdetail [data-action="TRIGGER_SIMILAR"]').click();
    await expect(page.getByRole('heading', { level: 1, name: 'Trigger job' })).toBeVisible();
  });
});

test.describe('mock filters, sorting and shared views', () => {
  test('scope Platform jobs lists platform fixtures; All jobs restores the list', async ({ page }) => {
    await openMockConsole(page);
    const heading = page.locator('h2[data-list-heading]');
    const filters = page.locator('section[aria-label="Filters"]');

    // The two platform fixtures use the OOTB org/apache/sling topic.
    await filters.getByLabel(/Scope/).selectOption('ootb');
    await expect(heading).toContainText('2 jobs');
    await expect(page.locator('#ajm-jobs-table [role="row"][data-job-id="job-0013-notification"]')).toBeVisible();

    await filters.getByLabel(/Scope/).selectOption('all');
    await expect(heading).toContainText('14 jobs');
  });

  test('the topic picker filters to one topic', async ({ page }) => {
    await openMockConsole(page);
    await page.locator('section[aria-label="Filters"]').getByRole('button', { name: /Topics/ }).click();
    await page.getByRole('option', { name: /Payments Import/ }).click();
    await page.keyboard.press('Escape');
    // Payments Import fixtures: job-0001 (ACTIVE), job-0004 (FAILED), job-0009 (SUCCEEDED).
    await expect(page.locator('h2[data-list-heading]')).toContainText('3 jobs');
  });

  test('the window filter keeps only jobs inside the last hour', async ({ page }) => {
    await openMockConsole(page);
    // Fixtures are created 7 minutes apart from module load: indexes 0–7 fall inside 1h.
    await page.locator('section[aria-label="Filters"]').getByLabel(/Window/).selectOption('1h');
    await expect(page.locator('h2[data-list-heading]')).toContainText('8 jobs');
  });

  test('sorting oldest first puts the oldest fixture on top', async ({ page }) => {
    await openMockConsole(page);
    await page.locator('section[aria-label="Filters"]').getByLabel(/Sort/).selectOption('created:asc');
    // job-0012-ingest is the oldest fixture (created 84 minutes before load).
    await expect(page.locator('#ajm-jobs-table [role="row"][data-job-id]').first())
      .toHaveAttribute('data-job-id', 'job-0012-ingest');
  });

  test('a shared view applies its filters; saving/deleting works from Admin', async ({ page }) => {
    await openMockConsole(page);
    const views = page.locator('section[aria-label="Views"]');
    // An administrator with writes enabled can manage from the topbar Views menu too.
    await page.locator('summary[aria-label="Views"]').click();
    await expect(views.getByRole('button', { name: /Save view/ })).toHaveCount(1);

    await views.locator('[data-view="commerce-failures"]').click();
    await expect(page.locator('h2[data-list-heading]')).toContainText('3 failed jobs');

    await openTab(page, 'Admin');
    const savedViews = page.locator('section[aria-label="Saved views"]');
    await savedViews.getByRole('button', { name: /Save view/ }).click();
    await savedViews.getByPlaceholder('Name this view').fill('E2E failures');
    await savedViews.getByRole('button', { name: 'Save', exact: true }).click();
    await expect(savedViews.locator('[data-view-kind="shared"]').filter({ hasText: 'E2E failures' })).toBeVisible();

    await savedViews.getByRole('button', { name: 'Delete view E2E failures' }).click();
    // A team-wide delete asks first; confirm in the portalled dialog.
    await expect(page.getByRole('dialog', { name: /Delete shared view “E2E failures”/ })).toBeVisible();
    await page.getByRole('button', { name: 'Delete view', exact: true }).click();
    await expect(savedViews.locator('[data-view-kind="shared"]').filter({ hasText: 'E2E failures' })).toBeHidden();
  });
});

test.describe('mock keyboard entry points and preferences', () => {
  test('slash focuses search and Control+K opens the palette', async ({ page }) => {
    await openMockConsole(page);
    await page.keyboard.press('/');
    await expect(page.getByPlaceholder('Search id, topic, queue or result…')).toBeFocused();

    await page.keyboard.press('Control+k');
    const palette = page.getByRole('dialog', { name: 'Command palette' });
    await expect(palette).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(palette).toBeHidden();
  });

  test('time zone and auto-refresh preferences accept and keep their values', async ({ page }) => {
    await openMockConsole(page);
    await page.locator('summary[aria-label="Preferences"]').click();

    const zone = page.getByLabel('Time zone for displayed times');
    await zone.selectOption('utc');
    await expect(zone).toHaveValue('utc');

    const refresh = page.getByLabel('Auto-refresh');
    await refresh.selectOption('10');
    await expect(refresh).toHaveValue('10');
  });

  test('the dark theme still passes axe', async ({ page }) => {
    await openMockConsole(page);
    await page.locator('summary[aria-label="Preferences"]').click();
    await page.getByRole('button', { name: /^Theme: light, switch to dark$/ }).click();
    await expect(page.locator('.ajm-shell').first()).toHaveAttribute('data-theme', 'dark');
    await scanA11y(page);
  });
});

test.describe('mock audit filters', () => {
  test('action, outcome and user filters narrow the records; Export CSV points at audit.csv', async ({ page }) => {
    await openMockConsole(page);
    await openTab(page, 'Audit');
    const rows = page.locator('.ajm-table--audit tbody tr');
    await expect(rows).toHaveCount(3);

    const filters = page.locator('section[aria-label="Audit filters"]');
    // Select values stay the wire enums; row rendering uses the human vocabulary.
    await filters.getByLabel(/Action/).selectOption('STOP');
    await expect(rows).toHaveCount(1);
    await expect(rows.first()).toContainText('Stopped');

    await filters.getByLabel(/Action/).selectOption('ALL');
    await filters.getByLabel(/Outcome/).selectOption('RETRIED');
    await expect(rows).toHaveCount(1);
    await expect(rows.first()).toContainText('Retried');

    await filters.getByLabel(/Outcome/).selectOption('ALL');
    await filters.getByPlaceholder('user id').fill('operator');
    await expect(rows).toHaveCount(1);
    await expect(rows.first()).toContainText('operator');

    const href = await page.getByRole('link', { name: /Export CSV/ }).getAttribute('href');
    expect(href).toContain('audit.csv');
  });
});

test.describe('mock parked failures', () => {
  test('the Parked segment lists captured failures and redrive confirms', async ({ page }) => {
    await openMockConsole(page);
    await page.getByRole('navigation', { name: 'Views' }).getByRole('button', { name: /^Parked/ }).click();

    const table = page.getByRole('table', { name: 'Parked failures' });
    await expect(table).toBeVisible();
    await expect(table.locator('[role="row"]')).toHaveCount(4); // header + 3 FAILED fixtures

    await table.getByRole('button', { name: 'Redrive' }).first().click();
    const dialog = page.getByRole('dialog').last();
    await expect(dialog.getByRole('heading')).toContainText('Redrive');
    await dialog.getByPlaceholder('Why is this change being made?').fill('e2e: redrive check');
    await dialog.getByRole('button', { name: 'Redrive', exact: true }).click();

    await expect(dialog).toBeHidden();
    await expect(table).toContainText('redriven');
  });
});
