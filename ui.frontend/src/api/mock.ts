import type {
  ActionReason,
  ActionResponse,
  AuditPage,
  AuditRecord,
  Diagnostics,
  QueueBoard,
  Job,
  JobActionName,
  JobState,
  ListResponse,
  Summary,
  Meta,
  QuarantinePage,
  QuarantineRecord,
  RedriveResponse,
  SharedView,
  Stats,
} from './types';
import type { AuditParams, JobQueryParams } from './client';
// Variant parsing lives in `./mockVariant`, captured at bundle load — this
// chunk is imported lazily, after the router may already have rewritten the URL.
import { mockVariant } from './mockVariant';

const now = Date.now();
const iso = (offsetMs: number) => new Date(now - offsetMs).toISOString();

/**
 * Mock variants, selected by query string so Playwright can drive role and
 * read-only surfaces hermetically: `?mock=1&role=viewer`, `role=operator`,
 * or `readonly=1` (admin in read-only mode, elevation available). Absent
 * params keep the original writable-admin fixture every existing spec uses.
 * The elevation grant is module state: granting flips `writable` on until
 * revoke, mirroring the server's per-user window (a page reload resets it).
 */
let elevationGranted = false;


function variantUser(): { id: string; role: 'admin' | 'viewer' | 'operator' } {
  const { role } = mockVariant();
  return role === 'viewer'
    ? { id: 'viewer1', role }
    : role === 'operator'
      ? { id: 'operator2', role }
      : { id: 'admin', role };
}

function variantCapabilities() {
  const { role, readonly } = mockVariant();
  if (role === 'viewer') {
    return {
      role, canView: true, canStop: false, canRetry: false, canRemove: false, canRequeue: false,
      canViewAudit: false, readOnlyMode: true, writable: false,
    };
  }
  if (role === 'operator') {
    return {
      role, canView: true, canStop: true, canRetry: true, canRemove: false, canRequeue: true,
      canViewAudit: false, readOnlyMode: false, writable: true,
    };
  }
  const readOnlyMode = readonly && !elevationGranted;
  return {
    role: 'admin' as const, canView: true, canStop: true, canRetry: true, canRemove: true,
    canRequeue: true, canViewAudit: true,
    readOnlyMode, writable: !readOnlyMode,
  };
}

export async function mockGrantElevation(): Promise<{ changed: boolean; elevation: unknown; capabilities: ReturnType<typeof variantCapabilities> }> {
  elevationGranted = true;
  const user = variantUser();
  return {
    changed: true,
    elevation: {
      maxMinutes: 120, active: true, userId: user.id,
      reason: 'e2e grant', ticket: null, expiresAt: new Date(Date.now() + 120 * 60_000).toISOString(),
    },
    capabilities: variantCapabilities(),
  };
}

export async function mockRevokeElevation(): Promise<{ changed: boolean }> {
  elevationGranted = false;
  return { changed: true };
}

const topics = [
  { topic: 'com/example/payments/import', label: 'Payments Import' },
  { topic: 'com/example/catalog/sync', label: 'Catalog Sync' },
  { topic: 'com/example/reports/nightly', label: 'Nightly Reports' },
  { topic: 'com/example/vendor/ingest', label: 'Vendor Ingest' },
  { topic: 'org/apache/sling/event/notification', label: 'Platform Notification' },
];

function makeJob(index: number, state: JobState, topic: string, label: string): Job {
  const active = state === 'ACTIVE';
  const queued = state === 'QUEUED';
  const terminal = !active && !queued;
  // Mirrors JobActionPolicy for a writable admin console, so the mock exercises the same shape of
  // payload the server sends (allowedActions + blockedReasons).
  const retryCount = state === 'FAILED' ? 1 : 0;
  const numberOfRetries = 3;
  const allowedActions: JobActionName[] = [];
  const blockedReasons: Partial<Record<JobActionName, ActionReason>> = {};
  if (active || queued) allowedActions.push('STOP');
  else blockedReasons.STOP = 'STATE_NOT_STOPPABLE';
  if ((state === 'FAILED' || state === 'STOPPED') && retryCount < numberOfRetries) allowedActions.push('RETRY');
  else if (state === 'FAILED' || state === 'STOPPED') blockedReasons.RETRY = 'RETRIES_EXHAUSTED';
  else blockedReasons.RETRY = 'STATE_NOT_STOPPABLE';
  if (terminal) allowedActions.push('REQUEUE', 'REMOVE');
  else {
    blockedReasons.REQUEUE = 'TERMINAL';
    blockedReasons.REMOVE = 'TERMINAL';
  }
  const created = now - (index + 1) * 7 * 60_000;
  const started = active || terminal ? created + 12_000 : undefined;
  const finished = terminal ? started! + (index + 2) * 43_000 : undefined;
  const steps = 4;
  const step = state === 'SUCCEEDED' ? 4 : active ? 2 : state === 'FAILED' ? 1 : 0;
  return {
    id: `job-${String(index + 1).padStart(4, '0')}-${topic.split('/').pop()}`,
    topic,
    topicLabel: label,
    state,
    // A demo failure is a consumer exception (ERROR); the bucket alone would hide that.
    slingState: state === 'FAILED' ? 'ERROR' : state,
    created: iso(now - created),
    started: started ? iso(now - started) : undefined,
    finished: finished ? iso(now - finished) : undefined,
    durationMs: started ? (finished ?? now) - started : undefined,
    duration: finished ? `${Math.round((finished - started!) / 1000)} s` : active ? `${Math.round((now - started!) / 1000)} s` : undefined,
    progressStep: step,
    progressSteps: steps,
    progressPercent: state === 'SUCCEEDED' ? 100 : Math.round((step / steps) * 100),
    progressEta: active ? iso(-90_000) : undefined,
    queue: topic.includes('payments') ? 'payments' : 'default',
    resultMessage: state === 'FAILED'
      ? 'Vendor response contained 2 invalid records; see the execution log.'
      : state === 'SUCCEEDED'
        ? 'Completed successfully.'
        : undefined,
    createdInstance: `author-${(index % 2) + 1}`,
    targetInstance: active ? `author-${(index % 2) + 1}` : null,
    retryCount,
    numberOfRetries,
    terminal,
    allowedActions,
    blockedReasons,
    phases: [
      { number: 1, message: 'Phase 1: Payload received', detail: 'Payload received', status: 'COMPLETED' },
      { number: 2, message: 'Phase 2: Schema validation', detail: 'Schema validation', status: step >= 2 ? 'COMPLETED' : state === 'FAILED' ? 'FAILED' : active ? 'IN_PROGRESS' : 'PENDING' },
      { number: 3, message: 'Phase 3: Records applied', detail: 'Records applied', status: step >= 3 ? 'COMPLETED' : 'PENDING' },
      { number: 4, message: 'Phase 4: Replication', detail: 'Replication', status: step >= 4 ? 'COMPLETED' : 'PENDING' },
    ],
    progressLog: [
      `[${new Date(started ?? created).toISOString()}] Phase 1: Payload received`,
      `[${new Date((started ?? created) + 4_000).toISOString()}] Phase 2: Schema validation started`,
      `[${new Date((started ?? created) + 9_000).toISOString()}] Batch 1: 250 records validated`,
      ...(state === 'FAILED' ? [`[${new Date((started ?? created) + 12_000).toISOString()}] ERROR: 2 records rejected by the vendor`] : []),
    ],
    properties: {
      payloadPath: `/content/dam/example/${topic.split('/').pop()}.zip`,
      requestedBy: 'scheduler',
      runId: `run-${index + 1}-${created}`,
    },
  };
}

const jobs: Job[] = [
  makeJob(0, 'ACTIVE', topics[0].topic, topics[0].label),
  makeJob(1, 'ACTIVE', topics[1].topic, topics[1].label),
  makeJob(2, 'QUEUED', topics[3].topic, topics[3].label),
  makeJob(3, 'FAILED', topics[0].topic, topics[0].label),
  makeJob(4, 'SUCCEEDED', topics[1].topic, topics[1].label),
  makeJob(5, 'SUCCEEDED', topics[2].topic, topics[2].label),
  makeJob(6, 'STOPPED', topics[3].topic, topics[3].label),
  makeJob(7, 'FAILED', topics[2].topic, topics[2].label),
  makeJob(8, 'SUCCEEDED', topics[0].topic, topics[0].label),
  makeJob(9, 'SUCCEEDED', topics[1].topic, topics[1].label),
  makeJob(10, 'SUCCEEDED', topics[2].topic, topics[2].label),
  makeJob(11, 'FAILED', topics[3].topic, topics[3].label),
  // Two built-in platform jobs keep the Platform jobs scope populated in demo media and E2E.
  makeJob(12, 'SUCCEEDED', topics[4].topic, topics[4].label),
  makeJob(13, 'SUCCEEDED', topics[4].topic, topics[4].label),
];
/** Jobs removed through `mockAction` leave every subsequent list/detail/template read. */
const removedJobIds = new Set<string>();

export async function mockMeta(): Promise<Meta> {
  const capabilities = variantCapabilities();
  return {
    title: 'Jobs',
    version: '1.0.0-mock',
    instanceId: 'local-mock',
    generatedAt: new Date().toISOString(),
    csrfTokenUrl: '/libs/granite/csrf/token.json',
    user: variantUser(),
    capabilities,
    topics,
    defaults: { scope: 'custom', limit: 100 },
    limits: {
      maxLimit: 500, maxExportRows: 5000,
      minReasonLength: 3, auditRetentionDays: 90,
    },
    features: {
      stop: capabilities.canStop, retry: capabilities.canRetry,
      remove: capabilities.canRemove, requeue: capabilities.canRequeue,
      audit: capabilities.canViewAudit, quarantine: capabilities.role === 'admin',
    },
    readOnlyMode: capabilities.readOnlyMode,
    elevation: { maxMinutes: 120, active: elevationGranted,
      userId: elevationGranted ? variantUser().id : null,
      reason: null, ticket: null,
      expiresAt: elevationGranted ? new Date(Date.now() + 120 * 60_000).toISOString() : null },
    runModes: 'author,dev',
    environment: {
      label: '', configured: false, unresolved: false,
      detail: 'No environment label is configured; the instance is identified by its Sling id only.',
    },
    topology: {
      profile: 'sdk', tier: 'author', mutableApps: true, selfServiceConfig: true,
      installPermitted: true, packageManager: true, cloud: false, sdk: true,
      author: true, publish: false, probeFailed: false,
      detail: 'run modes author,dev,sdk',
      links: {
        osgiConsole: { enabled: true, href: '/system/console' },
        configMgr: { enabled: true, href: '/system/console/configMgr' },
        crxDe: { enabled: true, href: '/crx/de/index.jsp' },
        packageManager: { enabled: true, href: '/crx/packmgr/index.jsp' },
      },
    },
    relay: { enabled: true, slack: false, teams: false, email: true, emailDefault: true, notifyFailures: true, notifyOperations: true, notifySuccesses: false, successCron: '0 0 8 * * ?', successCronValid: true },
  };
}

/** One job against one query, minus the state filter when `params.states` is undefined. */
function inWindow(job: Job, params: JobQueryParams): boolean {
  if (params.states?.length) {
    // GIVEN_UP / DROPPED narrow the FAILED bucket by raw Sling state, matching the server.
    const raw = params.states.filter((state) => state === 'GIVEN_UP' || state === 'DROPPED');
    const buckets = params.states.filter((state) => state !== 'GIVEN_UP' && state !== 'DROPPED');
    if (buckets.length && !buckets.includes(job.state)) return false;
    if (raw.length && !raw.some((state) => state === job.slingState)) return false;
  }
  if (params.topics?.length && !params.topics.includes(job.topic)) return false;
  if (params.scope === 'ootb' && job.topic.startsWith('com/')) return false;
  if (params.scope === 'custom' && !job.topic.startsWith('com/')) return false;
  if (params.q) {
    const needle = params.q.toLowerCase();
    const haystack = `${job.id} ${job.topic} ${job.topicLabel} ${job.queue ?? ''} ${job.resultMessage ?? ''}`.toLowerCase();
    if (!haystack.includes(needle)) return false;
  }
  if (params.queue && job.queue !== params.queue) return false;
  const rangeMs = { '1h': 3_600_000, '6h': 21_600_000, '24h': 86_400_000, '7d': 604_800_000 }[params.range ?? ''];
  const createdMs = Date.parse(job.created ?? '');
  if (rangeMs && createdMs < now - rangeMs) return false;
  if (params.from && createdMs < Date.parse(params.from)) return false;
  if (params.to && createdMs > Date.parse(params.to)) return false;
  return true;
}

/** The mock honours the Sort control (created/started/finished/duration/state/topic) so filter specs can assert order. */
function sortJobs(list: Job[], params: JobQueryParams): Job[] {
  const dir = params.order === 'asc' ? 1 : -1;
  const key = (job: Job): number | string | null => {
    switch (params.sort) {
      case 'duration': return job.durationMs ?? 0;
      case 'state': return job.state ?? '';
      case 'topic': return job.topic ?? '';
      case 'started': return job.started ? Date.parse(job.started) : null;
      case 'finished': return job.finished ? Date.parse(job.finished) : null;
      default: return Date.parse(job.created ?? '');
    }
  };
  return [...list].sort((a, b) => {
    const ka = key(a); const kb = key(b);
    // Same as the server: ascending is the base order with nulls first, so descending puts them last.
    let cmp: number;
    if (ka === null && kb === null) cmp = 0;
    else if (ka === null) cmp = -1;
    else if (kb === null) cmp = 1;
    else cmp = typeof ka === 'string' ? ka.localeCompare(String(kb)) : ka - Number(kb);
    if (cmp !== 0) return cmp * dir;
    // Same tie-break as the server: equal keys order by job id, in the requested direction.
    const ia = String(a.id); const ib = String(b.id);
    const idCmp = ia < ib ? -1 : ia > ib ? 1 : 0;
    return dir === 1 ? idCmp : -idCmp;
  });
}

function countsOf(subset: Job[]): Summary {
  return {
    total: subset.length,
    active: subset.filter((job) => job.state === 'ACTIVE').length,
    queued: subset.filter((job) => job.state === 'QUEUED').length,
    succeeded: subset.filter((job) => job.state === 'SUCCEEDED').length,
    failed: subset.filter((job) => job.state === 'FAILED').length,
    stopped: subset.filter((job) => job.state === 'STOPPED').length,
  };
}

/**
 * The server's action matrix is empty whenever the console is not writable
 * (every action blocked `READ_ONLY`); the fixtures hardcode a writable
 * admin's matrix, so a non-writable variant must strip it here or the UI
 * would offer writes the server would refuse.
 */
function applyVariantPolicy(job: Job): Job {
  const capabilities = variantCapabilities();
  if (!capabilities.writable) {
    return {
      ...job,
      allowedActions: [],
      blockedReasons: { STOP: 'READ_ONLY', RETRY: 'READ_ONLY', REQUEUE: 'READ_ONLY', REMOVE: 'READ_ONLY' },
    };
  }
  if (capabilities.role !== 'admin') {
    return {
      ...job,
      allowedActions: job.allowedActions.filter((action) => action !== 'REMOVE'),
      blockedReasons: { ...job.blockedReasons, REMOVE: 'ROLE_TOO_LOW' },
    };
  }
  return job;
}

export async function mockJobs(params: JobQueryParams): Promise<ListResponse> {
  const listed = jobs.filter((job) => !removedJobIds.has(job.id));
  const filtered = sortJobs(listed.filter((job) => inWindow(job, params)), params);
  const limit = params.limit ?? 100;
  // The mock honours the cursor as a plain offset token, so infinite scrolling can be exercised
  // without a server. The real API's token is opaque; the client only round-trips it.
  const requested = Number.parseInt(params.cursor ?? '0', 10);
  const cursor = Number.isFinite(requested) && requested > 0 ? requested : 0;
  const page = filtered.slice(cursor, cursor + limit);
  const hasMore = cursor + page.length < filtered.length;
  const summary = countsOf(filtered);
  // The server sends the window's facet counts *before* the state filter; the Status chips display
  // these, so the mock has to produce them too or the counts disappear in every mock-mode session.
  const stateCounts = countsOf(listed.filter((job) => inWindow(job, { ...params, states: undefined })));
  return {
    jobs: page.map(applyVariantPolicy),
    summary,
    stateCounts,
    topicGroups: {
      custom: Object.fromEntries(topics.filter((topic) => topic.topic.startsWith('com/')).map((topic) => [topic.topic, topic.label])),
      ootb: Object.fromEntries(topics.filter((topic) => !topic.topic.startsWith('com/')).map((topic) => [topic.topic, topic.label])),
      all_system: Object.fromEntries(topics.map((topic) => [topic.topic, topic.label])),
    },
    topics,
    topicStatistics: [
      { topic: topics[0].topic, label: topics[0].label, finished: 184, failed: 7, averageProcessingTime: 48_000 },
      { topic: topics[1].topic, label: topics[1].label, finished: 92, failed: 2, averageProcessingTime: 31_000 },
    ],
    pagination: {
      returned: page.length,
      available: filtered.length,
      hasMore,
      nextCursorToken: hasMore ? String(cursor + page.length) : undefined,
      cursorExpired: false,
      truncated: false,
      generatedAt: new Date().toISOString(),
    },
    warnings: [],
    partial: false,
    validStates: ['ACTIVE', 'QUEUED', 'FAILED', 'STOPPED', 'SUCCEEDED', 'GIVEN_UP', 'DROPPED'],
    capabilities: variantCapabilities(),
    generatedAt: new Date().toISOString(),
  };
}

export async function mockDetail(id: string): Promise<Job> {
  // The Trigger stub (`client.triggerJob` in mock mode) creates this id; teach
  // it a detail so post-submit navigation lands on a real job record.
  if (id === 'mock-triggered-job') {
    return {
      ...makeJob(12, 'QUEUED', topics[0].topic, topics[0].label),
      id,
      properties: { source: 'e2e-suite', requestedBy: 'mock-trigger' },
    };
  }
  const job = jobs.find((candidate) => candidate.id === id);
  if (!job || removedJobIds.has(id)) {
    // Coded like the server's 404 JSON so the client can surface ApiError(404, NOT_FOUND).
    throw Object.assign(new Error('Job not found'), { status: 404, code: 'NOT_FOUND' });
  }
  return applyVariantPolicy(job);
}

/**
 * Trigger-template fixtures: one template per job (its properties, plus a
 * synthetic redacted credential and a numeric parameter so the redacted-row
 * and typed-parameter paths can be driven in mock mode).
 */
function templateForJob(job: Job) {
  return {
    jobId: job.id,
    topic: job.topic,
    omitted: false,
    entries: [
      ...Object.entries(job.properties ?? {}).map(([key, value]) => ({
        key, value, valueType: 'string' as const, redacted: false, truncated: false,
      })),
      { key: 'delayMs', value: '5000', valueType: 'number' as const, redacted: false, truncated: false },
      { key: 'apiToken', value: '[REDACTED]', valueType: 'string' as const, redacted: true, truncated: false },
    ],
  };
}

export async function mockTriggerTemplate(jobId: string) {
  const job = jobs.find((candidate) => candidate.id === jobId && !removedJobIds.has(candidate.id))
    ?? (jobId === 'mock-triggered-job' ? await mockDetail(jobId) : undefined);
  if (!job) {
    throw Object.assign(new Error('No such job in mock mode.'), { code: 'NOT_FOUND', status: 404 });
  }
  return templateForJob(job);
}

export async function mockTriggerTemplateByTopic(topic: string) {
  const job = [...jobs].reverse()
    .find((candidate) => candidate.topic === topic && candidate.state === 'SUCCEEDED'
      && !removedJobIds.has(candidate.id));
  if (!job) {
    throw Object.assign(new Error('No successful job in mock mode.'), { code: 'NO_SUCCESSFUL_JOB', status: 404 });
  }
  return templateForJob(job);
}

export async function mockStats(_params: Pick<JobQueryParams, 'scope' | 'topics'>): Promise<Stats> {
  return {
    overall: {
      active: 2,
      queued: 1,
      finished: 248,
      failed: 9,
      cancelled: 2,
      processed: 259,
      averageProcessingTime: 41_500,
      averageWaitingTime: 1_800,
    },
    topics: [
      { topic: topics[0].topic, label: topics[0].label, finished: 184, failed: 7, averageProcessingTime: 48_000 },
      { topic: topics[1].topic, label: topics[1].label, finished: 92, failed: 2, averageProcessingTime: 31_000 },
    ],
    health: { available: true, instanceId: 'local-mock', uptimeMs: 86_400_000 },
    capabilities: variantCapabilities(),
    generatedAt: new Date().toISOString(),
  };
}

const auditRecords: AuditRecord[] = [
  {
    id: 'audit-1',
    created: now - 4 * 60_000,
    action: 'STOP',
    user: 'admin',
    role: 'admin',
    jobId: jobs[0].id,
    topic: jobs[0].topic,
    outcome: 'STOPPED',
    message: 'Stopped during a vendor incident.',
    remoteIp: '192.0.2.4', // NOSONAR typescript:S1313 — fixture data in the RFC 5737 documentation range
    durationMs: 42,
    metadata: { reason: 'Vendor incident', requestId: 'req-e2e-1' },
  },
  {
    id: 'audit-2',
    created: now - 18 * 60_000,
    action: 'RETRY',
    user: 'operator',
    role: 'operator',
    jobId: jobs[3].id,
    topic: jobs[3].topic,
    outcome: 'RETRIED',
    message: 'The job was queued for another attempt.',
    remoteIp: '192.0.2.7', // NOSONAR typescript:S1313 — fixture data in the RFC 5737 documentation range
    durationMs: 61,
    metadata: { newJobId: 'job-0099-retry' },
  },
  {
    id: 'audit-3',
    created: now - 60 * 60_000,
    action: 'VIEW',
    user: 'viewer',
    role: 'viewer',
    jobId: jobs[4].id,
    topic: jobs[4].topic,
    outcome: 'OK',
    message: 'Opened job detail.',
    remoteIp: '192.0.2.9', // NOSONAR typescript:S1313 — fixture data in the RFC 5737 documentation range
    durationMs: 8,
    metadata: {},
  },
];

export async function mockAudit(params: AuditParams): Promise<AuditPage> {
  let records = auditRecords;
  if (params.action) records = records.filter((record) => record.action === params.action);
  if (params.outcome) records = records.filter((record) => record.outcome === params.outcome);
  if (params.user) records = records.filter((record) => record.user.includes(params.user!));
  if (params.jobId) records = records.filter((record) => record.jobId === params.jobId);
  if (params.requestId) records = records.filter((record) => record.metadata.requestId === params.requestId);
  return { records: records.slice(0, params.limit ?? 500), total: records.length, truncated: false };
}

export async function mockAction(action: string, jobIds: string[], reason: string): Promise<ActionResponse> {
  if (action === 'REMOVE') jobIds.forEach((jobId) => removedJobIds.add(jobId));
  const results = jobIds.map((jobId) => {
    return {
      jobId,
      action,
      outcome: action === 'STOP' ? 'STOPPED' : action === 'RETRY' ? 'RETRIED' : action === 'REMOVE' ? 'REMOVED' : 'REQUEUED',
      message: `${action} accepted.${reason ? ` Reason: ${reason}` : ''}`,
      newJobId: action === 'RETRY' || action === 'REQUEUE' ? `${jobId}-copy` : undefined,
      verified: true,
      auditRecorded: true,
    };
  });
  return { results, success: true, message: `${results.length} job${results.length === 1 ? '' : 's'} updated.` };
}

/** Mock: one healthy queue and one stalled queue, so the board shows both states. */
export async function mockQueue(): Promise<QueueBoard> {
  return {
    generatedAt: new Date().toISOString(),
    sloMs: 300_000,
    sloState: 'BREACH',
    sampleLimitPerTopic: 50,
    truncated: false,
    queues: [
      {
        name: 'aem-job-manager-default', depth: 3, active: 2,
        topics: ['com/acme/import'], suspended: false,
        arrivalPerMin: 12, completionPerMin: 0,
        waitP50Ms: 372_000, waitP95Ms: 641_000, oldestWaitMs: 641_000,
        serviceAvgMs: 1_900, drainEtaSeconds: null, drainEtaCapped: false, stalled: true,
        stallDetail: '3 job(s) waiting and no completion since the previous sample (60 s ago).',
        maxParallel: 4,
        slo: { targetMs: 300_000, state: 'BREACH', samples: 3, breaches: 3, burnRate5m: null, burnRate60m: null, samples5m: 3, samples60m: 3 },
        sampled: true,
      },
      {
        name: 'aem-job-manager-reports', depth: 0, active: 0,
        topics: ['com/acme/report'], suspended: false,
        arrivalPerMin: null, completionPerMin: null,
        waitP50Ms: null, waitP95Ms: null, oldestWaitMs: null,
        serviceAvgMs: 0, drainEtaSeconds: null, drainEtaCapped: false, stalled: false, stallDetail: null,
        maxParallel: 2,
        slo: { targetMs: 300_000, state: 'NO_DATA', samples: 0, breaches: 0, burnRate5m: null, burnRate60m: null, samples5m: 0, samples60m: 0 },
        sampled: false,
      },
    ],
    notes: [],
    stale: false,
    ageMs: 0,
    staleAfterMs: 180_000,
    sampleDurationMs: 12,
    what: 'Wait is created -> processing start for the jobs waiting now.',
  };
}

/** Mock: a passing report, admin-only. */
export async function mockDiagnostics(): Promise<Diagnostics> {
  return {
    generatedAt: new Date().toISOString(),
    instanceId: 'mock-instance',
    version: '1.0.0',
    user: { id: 'admin', role: 'admin', derivation: ['the built-in admin user always resolves to the administrator role'] },
    serviceUser: {
      allResolved: true,
      split: [
        { role: 'read', subservice: 'aem-job-manager-read', resolved: true, user: 'aem-job-manager-read' },
        { role: 'write', subservice: 'aem-job-manager-write', resolved: true, user: 'aem-job-manager-write' },
        { role: 'audit', subservice: 'aem-job-manager-audit', resolved: true, user: 'aem-job-manager-audit' },
        { role: 'retention', subservice: 'aem-job-manager-retention', resolved: true, user: 'aem-job-manager-retention' },
      ],
      probes: [],
    },
    csrf: { tokenUrl: '/libs/granite/csrf/token.json', enforcedBy: 'Sling POST servlet', probe: 'not exercised (GET must not consume a token)' },
    jobManager: { available: true, bounds: { maxQueryLimit: 1000, maxLimit: 500 } },
    topics: { catalogSize: 6, handlersKnown: true, hiddenTopics: 0 },
    audit: { path: '/var/aem-job-manager/audit', probe: { status: 'PASS', residue: null, detail: 'The service user holds jcr:addChildNodes and jcr:modifyProperties on the audit path.', sandboxed: false }, writeHealth: { outcome: 'PASS', at: Date.now(), consecutiveFailures: 0 } },
    sinks: [{ id: 'logger', enabled: false }],
    retention: { cron: '0 30 3 * * ?', cronValid: true, schedulePresent: true, topic: 'io/github/rohithv16/aem/jobmanager/audit-retention' },
    quarantine: {
      retentionDays: 14, maxMegabytes: 64, maxBytes: 64 * 1024 * 1024,
      sizeBytes: 0, percentUsed: 0,
    },
    settings: { readOnlyMode: true, quarantineRetentionDays: 14, quarantineMaxMegabytes: 64 },
    settingsKeys: ['readOnlyMode', 'quarantineRetentionDays', 'quarantineMaxMegabytes'],
    redaction: { applied: true, rule: 'JobMapper.redactText on every emitted string.' },
    queryHints: ['A list request scans at most 1000 jobs per topic.'],
    checks: [
      { id: 'role', label: 'Role resolution', status: 'PASS', detail: "Resolved role 'admin'." },
      { id: 'auditProbe', label: 'Audit writability', status: 'PASS', detail: 'The audit service user can add records under the audit path.' },
    ],
  };
}

/** ── shared views ────────────────────────────────────────────────── */

/**
 * The mock console keeps its shared views in memory so `?mock=1` exercises the same three calls the
 * real endpoint serves. The filter payload is the serialised filter object, exactly as the server
 * stores it, so the client parses one format in both modes.
 */
const sharedViews: SharedView[] = [
  {
    id: 'commerce-failures',
    name: 'Commerce failures',
    filters: JSON.stringify({
      scope: 'custom',
      states: ['FAILED'],
      range: '6h',
      q: '',
    }),
    createdBy: 'operator',
    savedAt: now - 3_600_000,
  },
];

export async function mockSharedViews(): Promise<SharedView[]> {
  return sharedViews.map((view) => ({ ...view }));
}

export async function mockSaveSharedView(view: {
  id: string;
  name: string;
  filters: string;
}): Promise<SharedView> {
  const existing = sharedViews.find((candidate) => candidate.id === view.id);
  const saved: SharedView = {
    id: view.id,
    name: view.name,
    filters: view.filters,
    // The creator keeps the view: an update never transfers it.
    createdBy: existing?.createdBy ?? 'admin',
    savedAt: Date.now(),
  };
  const index = sharedViews.findIndex((candidate) => candidate.id === view.id);
  if (index >= 0) {
    sharedViews[index] = saved;
  } else {
    sharedViews.unshift(saved);
  }
  return { ...saved };
}

export async function mockDeleteSharedView(id: string): Promise<{ id: string; deleted: boolean }> {
  const index = sharedViews.findIndex((candidate) => candidate.id === id);
  if (index >= 0) {
    sharedViews.splice(index, 1);
  }
  return { id, deleted: index >= 0 };
}

/* ── quarantine (Parked) ──────────────────────────────────────────────────── */

/** One parked record per FAILED fixture, so the Parked segment and redrive flow can be driven in mock mode. */
const quarantineRecords: QuarantineRecord[] = jobs
  .filter((job) => job.state === 'FAILED')
  .map((job, index) => ({
    id: `quarantine-${index + 1}`,
    jobId: job.id,
    fingerprint: `fp-${index + 1}`,
    topic: job.topic,
    topicLabel: job.topicLabel,
    queue: job.queue,
    state: job.state,
    slingState: job.slingState,
    resultMessage: job.resultMessage ?? 'Failed.',
    properties: { ...job.properties },
    propertiesOmitted: false,
    capturedAt: job.finished ?? job.created,
    createdInstance: job.createdInstance,
    sizeBytes: 1024 + index * 256,
    redriveJobId: null,
  }));

export async function mockQuarantine(fingerprint?: string): Promise<QuarantinePage> {
  const records = fingerprint
    ? quarantineRecords.filter((record) => record.fingerprint === fingerprint)
    : quarantineRecords;
  return {
    records: records.map((record) => ({ ...record })),
    total: records.length,
    truncated: false,
    fingerprints: [...new Set(records.map((record) => record.fingerprint))],
    generatedAt: new Date().toISOString(),
    canRedrive: true,
    filteredOut: 0,
  };
}

export async function mockQuarantineRecord(id: string): Promise<QuarantineRecord> {
  const record = quarantineRecords.find((candidate) => candidate.id === id);
  if (!record) {
    throw new Error('No quarantine record in mock mode.');
  }
  return { ...record };
}

export async function mockRedrive(id: string, _reason: string): Promise<RedriveResponse> {
  const record = quarantineRecords.find((candidate) => candidate.id === id);
  if (!record) {
    throw new Error('No quarantine record in mock mode.');
  }
  record.redriveJobId = `${record.jobId}-redriven`;
  record.redrivenAt = new Date().toISOString();
  return {
    quarantineId: record.id,
    jobId: record.redriveJobId,
    topic: record.topic,
    outcome: 'REQUEUED',
    message: `Redriven as ${record.redriveJobId}. (mock)`,
  };
}
