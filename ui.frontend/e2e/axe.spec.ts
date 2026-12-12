import AxeBuilder from '@axe-core/playwright';
import { expect, test, type Page } from '@playwright/test';
import { firstJobId, gotoConsole, openTab } from './support';

/**
 * F8.5: axe on the three tabs and the detail page, scoped to the console root (the Granite shell
 * around it is AEM's product UI, not this project's markup). Acceptance: zero serious or critical
 * violations. `serious`/`critical` are asserted by impact, so a new rule with low impact does not
 * turn the build red without a human decision.
 */
async function scan(page: Page): Promise<void> {
  // Let entry fades finish: axe blends opacity into the computed colour, and a half-faded accent
  // link reads as a contrast failure that no user ever sees at rest.
  await page.waitForTimeout(450);
  // axe bundles its own playwright-core; the runtime object is compatible, the types are not.
  const results = await new AxeBuilder({ page: page as never })
    .include('#aem-job-manager-root')
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'])
    .analyze();
  const blocking = results.violations.filter(
    (violation) => violation.impact === 'serious' || violation.impact === 'critical',
  );
  expect(
    blocking,
    blocking
      .map((v) => `${v.id} (${v.impact}): ${v.help}\n  ${v.nodes.map((n) => n.target.join(' ')).join('\n  ')}`)
      .join('\n'),
  ).toEqual([]);
}

test.describe('axe (F8.5)', () => {
  test('Jobs tab', async ({ page }) => {
    await gotoConsole(page);
    await expect(page.getByRole('heading', { name: 'Jobs', exact: true })).toBeVisible();
    await scan(page);
  });

  test('Audit tab', async ({ page }) => {
    await gotoConsole(page);
    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: /audit/i }).first()).toBeVisible();
    await scan(page);
  });

  test('About tab', async ({ page }) => {
    await gotoConsole(page);
    await openTab(page, 'About');
    await expect(page.getByRole('heading', { name: /about/i }).first()).toBeVisible();
    await scan(page);
  });

  test('Job detail', async ({ page, request }) => {
    const jobId = await firstJobId(request);
    test.skip(!jobId, 'no job exists on this instance to open');
    await gotoConsole(page, `?job=${encodeURIComponent(jobId!)}`);
    await expect(page.locator('.ajm-jobdetail')).toBeVisible();
    await scan(page);
  });
});
