import { expect, type Page } from '@playwright/test';
import { openMockConsole, openTab, scanA11y, test } from '../support';

/**
 * Role variants and end-to-end journeys the shell specs cannot reach with
 * the default writable-admin fixture. Variants are query-driven
 * (`src/api/mock.ts`): `&role=viewer`, `&role=operator`, `&readonly=1`.
 */

async function openTrigger(page: Page): Promise<void> {
  await openMockConsole(page);
  await page.getByRole('navigation', { name: 'Views' }).getByRole('button', { name: 'Trigger job' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Trigger job' })).toBeVisible();
}

test.describe('mock role variants', () => {
  test('a viewer reads jobs but gets no write actions, no Audit/Admin tabs, and cannot save views', async ({ page }) => {
    await openMockConsole(page, '&role=viewer');
    await expect(page.locator('#ajm-jobs-table [role="row"][data-job-id]').first()).toBeVisible();

    const row = page.locator('#ajm-jobs-table [role="row"][data-job-id]').first();
    await expect(row.locator('[data-action]')).toHaveCount(0);
    await expect(page.locator('section[aria-label="Filters"]')).toContainText('Writes are off (read-only mode)');

    await expect(page.getByRole('button', { name: 'Audit', exact: true })).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Admin', exact: true })).toHaveCount(0);

    // View management lives on Admin only; a viewer has no Admin tab and the
    // topbar Views menu offers no Save affordance at all.
    await page.locator('summary[aria-label="Views"]').click();
    await expect(page.getByRole('button', { name: /Save view/ })).toHaveCount(0);
  });

  test('an operator can apply a shared view but has no view-management surface and no Audit tab', async ({ page }) => {
    await openMockConsole(page, '&role=operator');
    await expect(page.getByRole('button', { name: 'Audit', exact: true })).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Admin', exact: true })).toHaveCount(0);

    await page.locator('summary[aria-label="Views"]').click();
    const views = page.locator('section[aria-label="Views"]');
    // Applying is offered; Delete/Save are not (management is Admin-only now,
    // and this caller cannot open Admin). The fixture view belongs to
    // `operator`; this caller is `operator2`.
    await expect(views.locator('[data-view="commerce-failures"]')).toBeVisible();
    await expect(views.getByRole('button', { name: 'Delete view Commerce failures' })).toHaveCount(0);
    await views.locator('[data-view="commerce-failures"]').click();
    await expect(page.locator('h2[data-list-heading]')).toContainText('3 failed jobs');
  });

  test('elevation: read-only admin grants writes, acts, then revokes back to read-only', async ({ page }) => {
    await openMockConsole(page, '&readonly=1');
    const stopButtons = page.locator('[data-action="STOP"]');
    await expect(stopButtons).toHaveCount(0);

    await page.getByRole('button', { name: 'Enable writes', exact: true }).click();
    const dialog = page.getByRole('dialog').last();
    await expect(dialog).toBeVisible();
    await dialog.getByPlaceholder('Change window, incident id, why writes are needed').fill('e2e elevation window');
    await dialog.getByPlaceholder('CHG-1234').fill('CHG-42');
    await dialog.getByRole('button', { name: 'Enable writes', exact: true }).click();

    await expect(page.locator('.ajm-toast')).toContainText('Writes enabled');
    await expect(page.getByRole('button', { name: 'Disable', exact: true })).toBeVisible();

    await page.locator('.ajm-chipset').getByRole('button', { name: 'Queued', exact: true }).click();
    await expect(page.locator('#ajm-jobs-table [data-action="STOP"]').first()).toBeVisible();

    await page.getByRole('button', { name: 'Disable', exact: true }).click();
    await expect(page.locator('.ajm-toast').filter({ hasText: 'Writes disabled' })).toBeVisible();
    await expect(page.locator('[data-action="STOP"]')).toHaveCount(0);
  });
});

test.describe('mock trigger templates', () => {
  test('loading a template by job id prefills rows and keeps the redacted row protected until Replace', async ({ page }) => {
    await openTrigger(page);
    await page.getByPlaceholder('Paste a job id').fill('job-0004-import');
    await page.getByRole('button', { name: 'Load parameters' }).click();

    await expect(page.locator('.ajm-trigger__loaded')).toContainText('job-0004-import');
    await expect(page.getByText('[REDACTED — kept from the template]')).toBeVisible();

    await page.getByRole('button', { name: 'Replace parameter apiToken' }).click();
    const value = page.getByLabel(/Parameter value apiToken/);
    await value.fill('secret-from-e2e');
    await expect(value).toHaveValue('secret-from-e2e');
  });

  test('changing topic with dirty parameters offers the prefill prompt; Keep mine preserves them', async ({ page }) => {
    await openTrigger(page);
    await page.getByRole('button', { name: /Add parameter/ }).click();
    await page.getByLabel(/Parameter name/).fill('mine');
    await page.getByLabel(/Parameter value/).first().fill('keep-me');

    await page.locator('.ajm-trigger select').first().selectOption('com/example/payments/import');
    await expect(page.getByText('Load parameters from the last successful job on this topic?')).toBeVisible();

    await page.getByRole('button', { name: 'Keep mine' }).click();
    await expect(page.getByText('Kept your parameters.')).toBeVisible();
    await expect(page.getByLabel(/Parameter value/)).toHaveValue('keep-me');
  });

  test('a topic with no successful job shows the manual-entry hint', async ({ page }) => {
    await openTrigger(page);
    // Vendor Ingest fixtures are QUEUED/STOPPED/FAILED — none SUCCEEDED.
    await page.locator('.ajm-trigger select').first().selectOption('com/example/vendor/ingest');
    await expect(page.getByText('No successful job on this topic yet — enter parameters manually.')).toBeVisible();
  });
});

test.describe('mock remaining edges', () => {
  test('the orphaned fixture job carries the orphan warning on its detail page', async ({ page }) => {
    await openMockConsole(page, '&job=job-0002-sync');
    await expect(page.locator('[data-orphaned="true"]')).toBeVisible();
  });

  test('an open confirm dialog passes axe (portalled overlay scan)', async ({ page }) => {
    await openMockConsole(page);
    await page.locator('.ajm-chipset').getByRole('button', { name: 'Queued', exact: true }).click();
    const row = page.locator('#ajm-jobs-table [role="row"][data-job-id][data-state="QUEUED"]').first();
    await row.locator('[data-action="STOP"]').click();
    await expect(page.getByRole('dialog').last()).toBeVisible();
    await scanA11y(page);
  });

  test('palette Enter opens the matched job', async ({ page }) => {
    await openMockConsole(page);
    await page.keyboard.press('Control+k');
    const palette = page.getByRole('dialog', { name: 'Command palette' });
    await palette.getByRole('combobox', { name: 'Search commands and jobs' }).fill('job-0004-import');
    await expect(palette.getByRole('option').first()).toBeVisible();
    await page.keyboard.press('Enter');
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
  });

  test('topic picker arrows move focus and Escape returns it to the trigger', async ({ page }) => {
    await openMockConsole(page);
    const trigger = page.locator('section[aria-label="Filters"]').getByRole('button', { name: /Topics/ });
    await trigger.click();
    await page.keyboard.press('ArrowDown');
    await expect(page.getByRole('listbox').getByRole('option').first()).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(trigger).toBeFocused();
  });

  test('audit My actions preset, job-id filter, and request-id filter narrow records', async ({ page }) => {
    await openMockConsole(page);
    await openTab(page, 'Audit');
    const rows = page.locator('.ajm-table--audit tbody tr');
    const filters = page.locator('section[aria-label="Audit filters"]');

    await filters.getByPlaceholder('exact job id').fill('job-0004-import');
    await expect(rows).toHaveCount(1);
    await filters.getByPlaceholder('exact job id').fill('');

    await filters.getByPlaceholder('exact request id').fill('req-e2e-1');
    await expect(rows).toHaveCount(1);
    await filters.getByPlaceholder('exact request id').fill('');

    await filters.getByRole('button', { name: 'My actions' }).click();
    await expect(rows).toHaveCount(1);
    await expect(rows.first()).toContainText('admin');
  });

  test('the job popup stays inside a phone-width viewport', async ({ page }) => {
    await page.setViewportSize({ width: 360, height: 780 });
    await openMockConsole(page);
    const row = page.locator('#ajm-jobs-table [role="row"][data-job-id="job-0001-import"]');
    await row.getByRole('button', { name: /^Open Payments Import/ }).click();
    const popup = page.getByRole('dialog', { name: 'Job detail' });
    await expect(popup).toBeVisible();
    const box = await popup.boundingBox();
    expect(box).not.toBeNull();
    expect(box!.x).toBeGreaterThanOrEqual(0);
    expect(box!.x + box!.width).toBeLessThanOrEqual(360);
    await page.keyboard.press('Escape');
    await expect(popup).toBeHidden();
  });
});
