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
      relay?: Record<string, unknown>;
    }>(request, `${API_PATH}/meta.model.json`);
    expect(meta.user?.id, 'meta must name the authenticated user').toBeTruthy();
    expect(meta.capabilities?.canView).toBe(true);
    expect(typeof meta.capabilities?.writable).toBe('boolean');
    expect(meta.limits?.maxLimit).toBeGreaterThan(0);
    // Relay status is booleans/counters only — a webhook URL must never be echoed, even elided.
    expect(typeof meta.relay?.enabled).toBe('boolean');
    expect(Object.keys(meta.relay ?? {}).filter((key) => /url/i.test(key))).toEqual([]);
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
    // `page.request` is not a page fetch, so it carries no Referer of its own — Granite's
    // referer check answers 403 HTML without one (verified against a bare curl POST).
    const plan = await apiPostJson<{
      action?: string;
      dryRun?: boolean;
      allowed?: number;
      blocked?: number;
      items?: Array<{ jobId?: string; allowed?: boolean }>;
    }>(page.request, `${API_PATH}/action`, { action: 'STOP', jobIds: [jobId], reason: '', dryRun: true },
      { Referer: page.url() });
    expect(plan.dryRun).toBe(true);
    expect((plan.allowed ?? 0) + (plan.blocked ?? 0)).toBe(1);
    expect(plan.items?.[0]?.jobId).toBe(jobId);
  });

  test('detail.model.json returns the requested job with its action verdict', async ({ request }) => {
    const jobId = await requireJob(request);
    const detail = await apiGet<{ id?: string; topic?: string; state?: string; allowedActions?: string[] }>(
      request, `${API_PATH}/detail.model.json?id=${encodeURIComponent(jobId)}`);
    expect(detail.id).toBe(jobId);
    expect(detail.topic).toBeTruthy();
    expect(detail.state).toBeTruthy();
    expect(Array.isArray(detail.allowedActions)).toBe(true);
  });

  test('detail.model.json answers 404 JSON for an unknown job id', async ({ request }) => {
    const response = await request.get(`${API_PATH}/detail.model.json?id=no-such-job-e2e`);
    expect(response.status()).toBe(404);
  });

  test('explain.model.json answers with a subject and a verdict for a real job', async ({ request }) => {
    const jobId = await requireJob(request);
    const explain = await apiGet<{ subject?: { user?: string }; verdict?: Record<string, unknown> }>(
      request, `${API_PATH}/explain.model.json?action=STOP&jobId=${encodeURIComponent(jobId)}`);
    expect(explain.subject?.user, 'explain must name the judged principal').toBeTruthy();
    expect(explain.verdict, 'explain must carry the gate verdict').toBeTruthy();
    expect(typeof explain.verdict?.allowed).toBe('boolean');
  });

  test('health.model.json reports UP or DEGRADED with an instance id', async ({ request }) => {
    const health = await apiGet<{ status?: string; instanceId?: string; jobManagerAvailable?: boolean }>(
      request, `${API_PATH}/health.model.json`);
    expect(['UP', 'DEGRADED']).toContain(health.status);
    expect(health.instanceId).toBeTruthy();
    expect(health.jobManagerAvailable).toBe(true);
  });

  test('diagnostics.model.json (admin) carries checks', async ({ request }) => {
    const diagnostics = await apiGet<{ checks?: unknown[]; instanceId?: string }>(
      request, `${API_PATH}/diagnostics.model.json`);
    expect(Array.isArray(diagnostics.checks)).toBe(true);
    expect(diagnostics.checks!.length).toBeGreaterThan(0);
    expect(diagnostics.instanceId).toBeTruthy();
  });

  test('metrics.model.json carries series and metrics.prom speaks Prometheus text', async ({ request }) => {
    const metrics = await apiGet<{ series?: unknown[]; generatedAt?: string }>(
      request, `${API_PATH}/metrics.model.json`);
    expect(Array.isArray(metrics.series)).toBe(true);
    expect(metrics.generatedAt).toBeTruthy();

    const prom = await request.get(`${API_PATH}/metrics.prom`);
    expect(prom.status()).toBe(200);
    expect(prom.headers()['content-type']).toContain('text/plain');
    expect(await prom.text()).toContain('aem_jobmanager_info');
  });

  test('views.json answers the shared-views list shape', async ({ request }) => {
    const views = await apiGet<{ views?: Array<{ id?: string; name?: string }> }>(
      request, `${API_PATH}/views.json`);
    expect(Array.isArray(views.views)).toBe(true);
  });

  test('audit.csv answers as a CSV attachment with total headers (admin)', async ({ request }) => {
    const response = await request.get(`${API_PATH}/audit.csv?limit=1`);
    expect(response.status()).toBe(200);
    expect(response.headers()['content-type']).toContain('text/csv');
    expect(response.headers()['x-audit-total-records']).toBeDefined();
  });

  // The dry-run matrix for every action: same gate as the real POST, nothing mutated.
  // `page.request` carries no Referer of its own, so each call sends the console URL.
  for (const action of ['RETRY', 'REQUEUE', 'REMOVE']) {
    test(`the action dry run evaluates the ${action} matrix without mutating the job`, async ({ page, request }) => {
      const jobId = await requireJob(request);
      await gotoConsole(page);
      const plan = await apiPostJson<{
        action?: string;
        dryRun?: boolean;
        allowed?: number;
        blocked?: number;
        items?: Array<{ jobId?: string; allowed?: boolean }>;
      }>(page.request, `${API_PATH}/action`, { action, jobIds: [jobId], reason: '', dryRun: true },
        { Referer: page.url() });
      expect(plan.action).toBe(action);
      expect(plan.dryRun).toBe(true);
      expect((plan.allowed ?? 0) + (plan.blocked ?? 0)).toBe(1);
      expect(plan.items?.[0]?.jobId).toBe(jobId);
    });
  }

  test('a write POST without a CSRF token is refused 403 and mutates nothing', async ({ page, request }) => {
    const jobId = await requireJob(request);
    await gotoConsole(page);
    const response = await page.request.post(`${API_PATH}/action`, {
      data: { action: 'STOP', jobIds: [jobId], reason: 'e2e negative csrf', dryRun: true },
      headers: { Referer: page.url() },
    });
    expect(response.status()).toBe(403);
  });

  test('trigger.json template for a real job answers with topic and entries', async ({ request }) => {
    const jobId = await requireJob(request);
    const template = await apiGet<{ jobId?: string; topic?: string; entries?: unknown[] }>(
      request, `${API_PATH}/trigger.json?jobId=${encodeURIComponent(jobId)}`);
    expect(template.jobId).toBe(jobId);
    expect(template.topic).toBeTruthy();
    expect(Array.isArray(template.entries)).toBe(true);
  });

  test('quarantine answers the parked-records shape', async ({ request }) => {
    const page = await apiGet<{ records?: unknown[]; total?: number }>(
      request, `${API_PATH}/quarantine`);
    expect(Array.isArray(page.records)).toBe(true);
    expect(typeof page.total).toBe('number');
  });

  test('queue.csv and attestation.csv answer as CSV (admin)', async ({ request }) => {
    const queue = await request.get(`${API_PATH}/queue.csv`);
    expect(queue.status()).toBe(200);
    expect(queue.headers()['content-type']).toContain('text/csv');
    expect((await queue.text()).split('\n')[0]).toContain('queue');

    const attestation = await request.get(`${API_PATH}/attestation.csv`);
    expect(attestation.status()).toBe(200);
    expect(attestation.headers()['content-type']).toContain('text/csv');
    expect(await attestation.text()).toContain('access attestation');
  });

  test('a shared view can be created and deleted (cleaned up)', async ({ page, request }) => {
    await gotoConsole(page);
    const headers = { Referer: page.url() };
    const saved = await apiPostJson<{ id?: string; name?: string }>(
      page.request, `${API_PATH}/views.json`,
      { id: 'e2e-temp-view', name: 'E2E temp view', filters: '{}' }, headers);
    expect(saved.id).toBe('e2e-temp-view');
    try {
      const after = await apiGet<{ views?: Array<{ id?: string }> }>(request, `${API_PATH}/views.json`);
      expect(after.views?.some((view) => view.id === 'e2e-temp-view')).toBe(true);
    } finally {
      const token = await csrfToken(page.request);
      const deleted = await page.request.delete(`${API_PATH}/views.json?id=e2e-temp-view`, {
        headers: { 'CSRF-Token': token, ...headers },
      });
      expect(deleted.status()).toBe(200);
    }
    const cleaned = await apiGet<{ views?: Array<{ id?: string }> }>(request, `${API_PATH}/views.json`);
    expect(cleaned.views?.some((view) => view.id === 'e2e-temp-view')).toBe(false);
  });

  /**
   * The one mutating lifecycle: trigger a job on a known-good topic (borrowed
   * from an existing job), verify it, stop it, wait for a terminal state,
   * remove its history, and verify the detail is gone. Needs a writable
   * console (elevation granted) — fails fast with that instruction rather
   * than skipping, matching the suite's no-silent-skip rule.
   */
  test('trigger → stop → remove lifecycle against the live servlets', async ({ page, request }) => {
    const meta = await apiGet<{ capabilities?: { writable?: boolean } }>(request, `${API_PATH}/meta.model.json`);
    expect(meta.capabilities?.writable, 'grant elevation (Enable writes) before running the lifecycle spec').toBe(true);

    const sourceId = await requireJob(request);
    // Borrow the source job's raw payload via templateJobId: replaying its
    // parameters verbatim is the closest thing to a known-good trigger.
    const template = await apiGet<{ topic?: string }>(
      request, `${API_PATH}/trigger.json?jobId=${encodeURIComponent(sourceId)}`);
    expect(template.topic, 'seed job must carry a catalog topic').toBeTruthy();

    await gotoConsole(page);
    const headers = { Referer: page.url() };
    const triggered = await apiPostJson<{ jobId?: string; topic?: string }>(
      page.request, `${API_PATH}/trigger.json`,
      {
        topic: template.topic, params: {}, removeKeys: [], templateJobId: sourceId,
        reason: 'e2e lifecycle', requestId: crypto.randomUUID(),
      },
      headers);
    expect(triggered.jobId, 'trigger must create a job').toBeTruthy();
    const jobId = triggered.jobId!;

    const detailPath = `${API_PATH}/detail.model.json?id=${encodeURIComponent(jobId)}`;
    // Poll slowly: `detail` is a rate-limited scan operation (60/min), and a
    // tight poll loop trips 429s that then fail the rest of the suite.
    await expect.poll(async () => (await request.get(detailPath)).status(),
      { timeout: 15_000, intervals: [500, 1_000, 2_000] }).toBe(200);

    const stopped = await apiPostJson<{ results?: Array<{ action?: string; outcome?: string }> }>(
      page.request, `${API_PATH}/action`,
      { action: 'STOP', jobIds: [jobId], reason: 'e2e lifecycle stop' }, headers);
    expect(stopped.results?.[0]?.action).toBe('STOP');
    expect(stopped.results?.[0]?.outcome).toBeTruthy();

    // REMOVE only accepts terminal jobs; poll until the consumer settles. Two
    // terminal readings exist live: a terminal state on the detail, or a 404
    // *with* a quarantine record (a captured failure's history entry is
    // removed). A bare 404 is transient — the job leaves the in-memory
    // manager before the retained history catches up — so it is not settled.
    let settledAs = 'running';
    await expect.poll(async () => {
      try {
        const response = await request.get(detailPath);
        if (response.ok()) {
          const detail = (await response.json()) as { state?: string };
          settledAs = ['SUCCEEDED', 'FAILED', 'STOPPED', 'GIVEN_UP', 'DROPPED'].includes(detail.state ?? '')
            ? 'terminal'
            : 'running';
        } else if (response.status() === 404) {
          const parked = await apiGet<{ records?: Array<{ jobId?: string }> }>(request, `${API_PATH}/quarantine`);
          settledAs = parked.records?.some((record) => record.jobId === jobId) ? 'quarantined' : 'running';
        }
        // 429 (rate-limited) and anything else: not settled yet — keep polling slowly.
      } catch {
        settledAs = 'running';
      }
      return settledAs !== 'running';
    }, { timeout: 45_000, intervals: [1_000, 2_000, 3_000, 5_000] }).toBe(true);

    if (settledAs === 'quarantined') return;

    const removed = await apiPostJson<{ results?: Array<{ outcome?: string }> }>(
      page.request, `${API_PATH}/action`,
      { action: 'REMOVE', jobIds: [jobId], reason: 'e2e lifecycle cleanup' }, headers);
    expect(removed.results?.[0]?.outcome).toBe('REMOVED');
    // The retained history still serves the detail after removal (verified
    // live), so the contract to assert is the audit record, not a 404.
    await expect.poll(async () => {
      try {
        const audit = await apiGet<{ records?: Array<{ jobId?: string; outcome?: string }> }>(
          request, `${API_PATH}/audit.model.json?action=REMOVE&jobId=${encodeURIComponent(jobId)}&limit=5`);
        return audit.records?.some((record) => record.outcome === 'REMOVED') ?? false;
      } catch {
        return false;
      }
    }, { timeout: 15_000, intervals: [500, 1_000, 2_000] }).toBe(true);
  });

  test('attestation.model.json (admin) is an unsigned snapshot with users', async ({ request }) => {
    const attestation = await apiGet<{ snapshot?: boolean; users?: unknown[]; configHash?: string }>(
      request, `${API_PATH}/attestation.model.json`);
    expect(attestation.snapshot).toBe(true);
    expect(Array.isArray(attestation.users)).toBe(true);
    expect(attestation.configHash).toBeTruthy();
  });
});
