import type { APIRequestContext, Page } from '@playwright/test';

/** The dashboard page ships at this path (content page under /apps). */
export const CONSOLE_PATH = '/apps/aem-job-manager/content/dashboard.html';
export const API_PATH = '/apps/aem-job-manager/content/dashboard/jcr:content/api';

export async function gotoConsole(page: Page, query = ''): Promise<void> {
  await page.goto(`${CONSOLE_PATH}${query}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#aem-job-manager-root').waitFor({ state: 'visible' });
}

export async function openTab(page: Page, label: 'Jobs' | 'Audit' | 'About'): Promise<void> {
  await page.locator('nav[aria-label="Sections"] button', { hasText: label }).click();
}

/** The first job id on this instance, or null when the queue has never run. */
export async function firstJobId(request: APIRequestContext): Promise<string | null> {
  const response = await request.get(`${API_PATH}/list.model.json?limit=1`);
  if (!response.ok()) return null;
  const body = (await response.json()) as { jobs?: Array<{ id?: string }> };
  return body.jobs?.[0]?.id ?? null;
}
