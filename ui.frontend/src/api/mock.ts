import type {
  ActionResponse,
  AuditPage,
  AuditRecord,
  Job,
  JobState,
  ListResponse,
  Meta,
  Stats,
  Vendor,
} from './types';
import type { AuditParams, JobQueryParams } from './client';

const now = Date.now();
const iso = (offsetMs: number) => new Date(now - offsetMs).toISOString();

const capabilities = {
  role: 'admin' as const,
  canView: true,
  canStop: true,
  canRetry: true,
  canRemove: true,
  canRequeue: true,
  canViewAudit: true,
  canPurgeAudit: true,
  canViewVendors: true,
  canManageVendors: true,
  readOnlyMode: false,
};

const topics = [
  { topic: 'com/example/payments/import', label: 'Payments Import', vendorId: 'acme-payments' },
  { topic: 'com/example/catalog/sync', label: 'Catalog Sync', vendorId: 'northwind' },
  { topic: 'com/example/reports/nightly', label: 'Nightly Reports' },
  { topic: 'com/example/vendor/ingest', label: 'Vendor Ingest', vendorId: 'northwind' },
  { topic: 'org/apache/sling/event/notification', label: 'Platform Notification' },
];

const vendors: Vendor[] = [
  {
    id: 'acme-payments',
    name: 'Acme Payments',
    enabled: true,
    displayOrder: 10,
    owner: 'Payments integration',
    contact: 'payments-integration@example.com',
    slaMinutes: 60,
    oagEnabled: true,
    oagBaseUrl: 'https://oag.example.com',
    oagHealthPath: '/health',
    oagAuthType: 'BEARER',
    credentialsConfigured: true,
    topicPatterns: ['com/example/payments/*'],
  },
  {
    id: 'northwind',
    name: 'Northwind Data',
    enabled: true,
    displayOrder: 20,
    owner: 'Data platform',
    contact: 'data-platform@example.com',
    slaMinutes: 180,
    oagEnabled: false,
    credentialsConfigured: false,
    topicPatterns: ['com/example/catalog/*', 'com/example/vendor/*'],
  },
];

function makeJob(index: number, state: JobState, topic: string, label: string, vendorId?: string): Job {
  const active = state === 'ACTIVE';
  const queued = state === 'QUEUED';
  const terminal = !active && !queued;
  const created = now - (index + 1) * 7 * 60_000;
  const started = active || terminal ? created + 12_000 : undefined;
  const finished = terminal ? started! + (index + 2) * 43_000 : undefined;
  const steps = 4;
  const step = state === 'SUCCEEDED' ? 4 : active ? 2 : state === 'FAILED' ? 1 : 0;
  return {
    id: `job-${String(index + 1).padStart(4, '0')}-${topic.split('/').pop()}`,
    topic,
    topicLabel: label,
    vendorId,
    state,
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
    retryCount: state === 'FAILED' ? 1 : 0,
    numberOfRetries: 3,
    terminal,
    stoppable: !terminal,
    retryable: state === 'FAILED' || state === 'STOPPED',
    removable: terminal,
    requeueable: terminal,
    phases: [
      { number: 1, message: 'Phase 1: Payload received', detail: 'Payload received', status: 'COMPLETED' },
      { number: 2, message: 'Phase 2: Schema validation', detail: 'Schema validation', status: step >= 2 ? 'COMPLETED' : active ? 'IN_PROGRESS' : 'PENDING' },
      { number: 3, message: 'Phase 3: Records applied', detail: 'Records applied', status: step >= 3 ? 'COMPLETED' : 'PENDING' },
      { number: 4, message: 'Phase 4: Replication', detail: 'Replication', status: step >= 4 ? 'COMPLETED' : state === 'FAILED' ? 'FAILED' : 'PENDING' },
    ],
    progressLog: [
      `[${new Date(started ?? created).toISOString()}] Phase 1: Payload received`,
      `[${new Date((started ?? created) + 4_000).toISOString()}] Phase 2: Schema validation started`,
      `[${new Date((started ?? created) + 9_000).toISOString()}] Batch 1: 250 records validated`,
      ...(state === 'FAILED' ? [`[${new Date((started ?? created) + 12_000).toISOString()}] ERROR: 2 records rejected by the vendor`] : []),
    ],
    properties: {
      payloadPath: `/content/dam/example/${topic.split('/').pop()}.zip`,
      vendor: vendorId ?? 'internal',
      requestedBy: 'scheduler',
      runId: `run-${index + 1}-${created}`,
    },
  };
}

const jobs: Job[] = [
  makeJob(0, 'ACTIVE', topics[0].topic, topics[0].label, topics[0].vendorId),
  makeJob(1, 'ACTIVE', topics[1].topic, topics[1].label, topics[1].vendorId),
  makeJob(2, 'QUEUED', topics[3].topic, topics[3].label, topics[3].vendorId),
  makeJob(3, 'FAILED', topics[0].topic, topics[0].label, topics[0].vendorId),
  makeJob(4, 'SUCCEEDED', topics[1].topic, topics[1].label, topics[1].vendorId),
  makeJob(5, 'SUCCEEDED', topics[2].topic, topics[2].label),
  makeJob(6, 'STOPPED', topics[3].topic, topics[3].label, topics[3].vendorId),
  makeJob(7, 'FAILED', topics[2].topic, topics[2].label),
  makeJob(8, 'SUCCEEDED', topics[0].topic, topics[0].label, topics[0].vendorId),
  makeJob(9, 'SUCCEEDED', topics[1].topic, topics[1].label, topics[1].vendorId),
  makeJob(10, 'SUCCEEDED', topics[2].topic, topics[2].label),
  makeJob(11, 'FAILED', topics[3].topic, topics[3].label, topics[3].vendorId),
];

export async function mockMeta(): Promise<Meta> {
  return {
    title: 'Jobs',
    version: '1.0.0-mock',
    instanceId: 'local-mock',
    generatedAt: new Date().toISOString(),
    csrfTokenUrl: '/libs/granite/csrf/token.json',
    user: { id: 'admin', role: 'admin' },
    capabilities,
    topics,
    vendors,
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxBulkActions: 25, maxExportRows: 5000 },
    features: { stop: true, retry: true, remove: true, requeue: true, audit: true, metrics: true, vendorHealth: true },
    readOnlyMode: false,
    runModes: 'author,dev',
  };
}

export async function mockJobs(params: JobQueryParams): Promise<ListResponse> {
  const filtered = jobs.filter((job) => {
    if (params.states?.length && !params.states.includes(job.state)) return false;
    if (params.topics?.length && !params.topics.includes(job.topic)) return false;
    if (params.vendor && job.vendorId !== params.vendor) return false;
    if (params.scope === 'ootb' && job.topic.startsWith('com/')) return false;
    if (params.scope === 'custom' && !job.topic.startsWith('com/')) return false;
    if (params.q) {
      const needle = params.q.toLowerCase();
      const haystack = `${job.id} ${job.topic} ${job.topicLabel} ${job.queue ?? ''} ${job.resultMessage ?? ''}`.toLowerCase();
      if (!haystack.includes(needle)) return false;
    }
    return true;
  });
  const limit = params.limit ?? 100;
  const cursor = params.cursor ?? 0;
  const page = filtered.slice(cursor, cursor + limit);
  const summary = {
    total: filtered.length,
    active: filtered.filter((job) => job.state === 'ACTIVE').length,
    queued: filtered.filter((job) => job.state === 'QUEUED').length,
    succeeded: filtered.filter((job) => job.state === 'SUCCEEDED').length,
    failed: filtered.filter((job) => job.state === 'FAILED').length,
    stopped: filtered.filter((job) => job.state === 'STOPPED').length,
  };
  return {
    jobs: page,
    summary,
    topicGroups: {
      custom: Object.fromEntries(topics.filter((topic) => topic.topic.startsWith('com/')).map((topic) => [topic.topic, topic.label])),
      ootb: Object.fromEntries(topics.filter((topic) => !topic.topic.startsWith('com/')).map((topic) => [topic.topic, topic.label])),
      all_system: Object.fromEntries(topics.map((topic) => [topic.topic, topic.label])),
    },
    topics,
    vendors,
    topicStatistics: [
      { topic: topics[0].topic, label: topics[0].label, finished: 184, failed: 7, averageProcessingTime: 48_000 },
      { topic: topics[1].topic, label: topics[1].label, finished: 92, failed: 2, averageProcessingTime: 31_000 },
    ],
    pagination: {
      returned: page.length,
      available: filtered.length,
      hasMore: cursor + page.length < filtered.length,
      nextCursor: cursor + page.length < filtered.length ? cursor + page.length : undefined,
      truncated: false,
      generatedAt: new Date().toISOString(),
    },
    warnings: [],
    partial: false,
    validStates: ['ACTIVE', 'QUEUED', 'FAILED', 'STOPPED', 'SUCCEEDED'],
    capabilities,
    generatedAt: new Date().toISOString(),
  };
}

export async function mockDetail(id: string): Promise<Job> {
  const job = jobs.find((candidate) => candidate.id === id);
  if (!job) {
    throw new Error('Job not found');
  }
  return job;
}

export async function mockStats(_params: Pick<JobQueryParams, 'scope' | 'topics' | 'vendor'>): Promise<Stats> {
  const history = Array.from({ length: 24 }, (_, index) => ({
    t: now - (23 - index) * 60_000,
    active: 1 + (index % 4),
    queued: index % 6,
    failed: index % 5 === 0 ? 2 : 0,
    finished: 120 + index * 3,
    processed: 160 + index * 4,
  }));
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
    history,
    health: { available: true, instanceId: 'local-mock', uptimeMs: 86_400_000 },
    capabilities,
    generatedAt: new Date().toISOString(),
  };
}

const auditRecords: AuditRecord[] = [
  {
    id: 'audit-1',
    created: now - 4 * 60_000,
    action: 'STOP',
    actor: 'admin',
    role: 'admin',
    jobId: jobs[0].id,
    topic: jobs[0].topic,
    outcome: 'STOPPED',
    message: 'Stopped during a vendor incident.',
    remoteIp: '10.0.0.4',
    durationMs: 42,
    metadata: { reason: 'Vendor incident' },
  },
  {
    id: 'audit-2',
    created: now - 18 * 60_000,
    action: 'RETRY',
    actor: 'operator',
    role: 'operator',
    jobId: jobs[3].id,
    topic: jobs[3].topic,
    outcome: 'RETRIED',
    message: 'The job was queued for another attempt.',
    remoteIp: '10.0.0.7',
    durationMs: 61,
    metadata: { newJobId: 'job-0099-retry' },
  },
  {
    id: 'audit-3',
    created: now - 60 * 60_000,
    action: 'VIEW',
    actor: 'viewer',
    role: 'viewer',
    jobId: jobs[4].id,
    topic: jobs[4].topic,
    outcome: 'OK',
    message: 'Opened job detail.',
    remoteIp: '10.0.0.9',
    durationMs: 8,
    metadata: {},
  },
];

export async function mockAudit(params: AuditParams): Promise<AuditPage> {
  let records = auditRecords;
  if (params.action) records = records.filter((record) => record.action === params.action);
  if (params.outcome) records = records.filter((record) => record.outcome === params.outcome);
  if (params.actor) records = records.filter((record) => record.actor.includes(params.actor!));
  return { records: records.slice(0, params.limit ?? 500), total: records.length, truncated: false };
}

export async function mockVendors(): Promise<{ vendors: Vendor[]; healthEnabled: boolean }> {
  return { vendors, healthEnabled: true };
}

export async function mockHealth(id: string): Promise<Record<string, unknown>> {
  const vendor = vendors.find((candidate) => candidate.id === id);
  if (!vendor) {
    throw new Error('Unknown vendor');
  }
  if (!vendor.oagEnabled) {
    return { vendorId: id, status: 'DISABLED', message: 'OAG health checks are not configured.' };
  }
  return {
    vendorId: id,
    status: 'UP',
    httpStatus: 200,
    latencyMs: 84,
    message: 'Gateway reachable.',
    checkedAt: new Date().toISOString(),
  };
}

export async function mockAction(action: string, jobIds: string[], reason: string): Promise<ActionResponse> {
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
