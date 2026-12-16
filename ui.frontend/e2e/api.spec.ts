import { expect } from '@playwright/test';
import {
  API_PATH,
  apiGet,
  apiPostJson,
  csrfToken,
  gotoConsole,
  requireJob,
  requireLiveInstance,
  test,
} from './support';

/**
 * Live HTTP contracts: what the browser specs cannot prove — the Sling model exporters and the
 * Granite CSRF handshake answer correctly on a real instance. Request fixture only, no rendering.
 * The one POST here is a dry run (`dryRun: true`): it evaluates the action matrix without
 * mutating a job, so this suite is safe to run against a shared SDK.
 */
test.describe('AEM Job Manager API @api', () => {
  test.beforeEach(async ({ request }) => {
    await requireLiveInstance(request);
  });

  test('meta.model.json describes the instance and its capabilities', async ({ request }) => {
    const meta = await apiGet<{
      user?: { id?: string; role?: string };
      capabilities?: { canView?: boolean; writable?: boolean };
      limits?: { maxLimit?: number; minReasonLength?: number };
    }>(request, `${API_PATH}/meta.model.json`);
    expect(meta.user?.id, 'meta must name the authenticated user').toBeTruthy();
    expect(meta.capabilities?.canView).toBe(true);
    expect(typeof meta.capabilities?.writable).toBe('boolean');
    expect(meta.limits?.maxLimit).toBeGreaterThan(0);
  });

  test('list.model.json returns a paginated job window', async ({ request }) => {
    const list = await apiGet<{
      jobs?: unknown[];
      pagination?: { returned?: number; available?: number };
      summary?: { total?: number };
    }>(request, `${API_PATH}/list.model.json?limit=1`);
    expect(Array.isArray(list.jobs)).toBe(true);
    expect(list.pagination?.returned).toBeLessThanOrEqual(1);
    expect(list.pagination?.available).toBeGreaterThanOrEqual(list.pagination?.returned ?? 0);
    expect(list.summary?.total).toBe(list.pagination?.available);
  });

  test('list.csv answers with a CSV attachment', async ({ request }) => {
    const response = await request.get(`${API_PATH}/list.csv`);
    expect(response.status()).toBe(200);
    expect(response.headers()['content-type']).toContain('text/csv');
    expect(await response.text()).toContain('id,topic,topicLabel');
  });

  test('stats, audit and queue endpoints answer with their top-level shape', async ({ request }) => {
    const stats = await apiGet<{ overall?: Record<string, unknown> }>(request, `${API_PATH}/stats.model.json`);
    expect(stats.overall, 'stats.model.json must carry the overall counters').toBeTruthy();

    const audit = await apiGet<{ records?: unknown[]; total?: number }>(request, `${API_PATH}/audit.model.json?limit=1`);
    expect(Array.isArray(audit.records)).toBe(true);
    expect(audit.total).toBeGreaterThanOrEqual(audit.records?.length ?? 0);

    const queue = await apiGet<{ queues?: unknown[] }>(request, `${API_PATH}/queue.model.json`);
    expect(Array.isArray(queue.queues)).toBe(true);
  });

  test('a Granite CSRF token is issued to the session', async ({ request }) => {
    expect(await csrfToken(request)).toBeTruthy();
  });

  // The POST goes through the browser context (`page.request`) after navigating to the console:
  // a Granite CSRF token is bound to its session, and neither the bare `request` fixture nor an
  // un-navigated browser context ever establishes one under Basic auth (403).
  test('the action dry run evaluates the matrix without mutating the job', async ({ page, request }) => {
    const jobId = await requireJob(request);
    await gotoConsole(page);
    const plan = await apiPostJson<{
      action?: string;
      dryRun?: boolean;
      allowed?: number;
      blocked?: number;
      items?: Array<{ jobId?: string; allowed?: boolean }>;
    }>(page.request, `${API_PATH}/action`, { action: 'STOP', jobIds: [jobId], reason: '', dryRun: true });
    expect(plan.dryRun).toBe(true);
    expect((plan.allowed ?? 0) + (plan.blocked ?? 0)).toBe(1);
    expect(plan.items?.[0]?.jobId).toBe(jobId);
  });
});
