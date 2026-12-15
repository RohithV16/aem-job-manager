export type JobState = 'ACTIVE' | 'QUEUED' | 'SUCCEEDED' | 'FAILED' | 'STOPPED';
/** Raw Sling states that the normalised FAILED bucket folds together. */
export type RawState = 'GIVEN_UP' | 'DROPPED';
/** A status chip filter: a normalised bucket or one of its raw Sling states. */
export type StateFilter = JobState | RawState;
export type Role = 'none' | 'viewer' | 'operator' | 'admin';
/** The write actions the endpoint accepts. */
export type JobActionName = 'STOP' | 'RETRY' | 'REQUEUE' | 'REMOVE' | 'SCHEDULE';
/** Stable reason codes from the server's JobActionPolicy. */
export type ActionReason =
  | 'OK'
  | 'STATE_NOT_STOPPABLE'
  | 'OOTB_PROTECTED'
  | 'READ_ONLY'
  | 'ROLE_TOO_LOW'
  | 'TERMINAL'
  | 'RETRIES_EXHAUSTED'
  | 'UNKNOWN_STATE'
  | 'ACTION_DISABLED'
  /** F2.1: the job already succeeded and re-runs are not enabled. */
  | 'RERUN_NOT_ALLOWED'
  /** F2.2: the job's queue is suspended, so a clone would not run now. */
  | 'QUEUE_SUSPENDED'
  /** The job disappeared between the list load and the action. */
  | 'NOT_FOUND'
  /** The caller's topic scope does not include this job's topic. */
  | 'TOPIC_NOT_PERMITTED';

export interface Capabilities {
  role: Role;
  canView: boolean;
  canStop: boolean;
  canRetry: boolean;
  canRemove: boolean;
  canRequeue: boolean;
  canViewAudit: boolean;
  canPurgeAudit: boolean;
  readOnlyMode: boolean;
  /** Effective write mode: false in read-only mode unless a live elevation lifted it. */
  writable: boolean;
  /**
   * Topic scope (Phase 7). `null` means unrestricted — no rules configured, or the caller is an
   * administrator. An empty array means "scoped to nothing", which denies every write; absent (an
   * older server) is read the same way as `null`.
   */
  topicPrefixes?: string[] | null;
}

export interface Elevation {
  allowElevation: boolean;
  maxMinutes: number;
  active: boolean;
  /** Stable id of the grant; every write made under it records this id in the audit metadata. */
  id?: string | null;
  /** The grant holder. Elevation is per user, so this is always the caller. */
  userId?: string | null;
  /** @deprecated the server no longer sends this; kept so an older server still type-checks. */
  actor?: string | null;
  reason?: string | null;
  ticket?: string | null;
  /** The configured ticket rule (`elevationTicketPattern`), or null when it is not enforced. */
  ticketPattern?: string | null;
  expiresAt?: string | null;
}

export interface Topic {
  topic: string;
  label: string;
  vendorId?: string;
}

export interface Vendor {
  id: string;
  name: string;
  owner?: string;
  contact?: string;
  slaMinutes: number;
  topicPatterns: string[];
}

/**
 * A view saved for the whole instance (Gap #2), as the `/api/views` endpoint returns it.
 *
 * `filters` is the serialised filter object as a string, so the server never has to know what a
 * filter is and the console parses exactly one format (`coerceFilters` validates it). Personal
 * views stay in `localStorage`; only these are shared.
 */
export interface SharedView {
  id: string;
  name: string;
  filters: string;
  createdBy?: string | null;
  savedAt?: number | null;
}

export interface Phase {
  number: number;
  message: string;
  detail: string;
  status: 'COMPLETED' | 'IN_PROGRESS' | 'FAILED' | 'PENDING';
}

export interface Job {
  id: string;
  topic: string;
  topicLabel: string;
  vendorId?: string;
  state: JobState;
  /** The real Sling state (`ERROR`, `GIVEN_UP`, `DROPPED`, ...) behind the bucket. */
  slingState: string;
  created?: string;
  started?: string;
  finished?: string;
  durationMs?: number;
  duration?: string;
  progressStep: number;
  progressSteps: number;
  progressPercent?: number;
  progressEta?: string;
  queue?: string;
  resultMessage?: string;
  retryCount: number;
  numberOfRetries: number;
  terminal: boolean;
  stoppable: boolean;
  retryable: boolean;
  removable: boolean;
  requeueable: boolean;
  phases: Phase[];
  progressLog?: string[];
  properties?: Record<string, string>;
  /**
   * The server's action-policy verdict per action. Render from this, never from the legacy
   * booleans: the endpoint refuses exactly what is missing here.
   */
  allowedActions?: JobActionName[];
  /** Only the blocked actions, with the reason code that explains each one. */
  blockedReasons?: Partial<Record<JobActionName, ActionReason>>;
  /** F2.1 lineage: the job this clone came from. */
  requeuedFrom?: string | null;
  requeuedAt?: string | null;
  requeuedBy?: string | null;
  rootJobId?: string | null;
  /** F2.1 reverse link: the clone this job produced, when one exists. */
  requeuedAs?: string | null;
  /** F2.2: Sling's own placement facts. */
  createdInstance?: string | null;
  targetInstance?: string | null;
  /**
   * T8.2: the executing instance is not in the heartbeat registry. An observation, never an action —
   * Sling reassigns the job; the console only says so. Absent on an older server.
   */
  orphaned?: boolean;
  queueState?: QueueState | null;
  /** F5.6 ownership annotation (never a gate). */
  site?: string | null;
  owner?: string | null;
  slaBreached?: boolean;
}

/** F2.2: why a job is not processing now. Never phrased as "broken". */
export interface QueueState {
  name: string;
  suspended: boolean;
  topics: string[];
  pending: number;
  active: number;
  noHandler: boolean;
  createdInstance?: string | null;
  targetInstance?: string | null;
  maxParallel: number;
  maxRetries: number;
  retryDelayMs: number;
  explanation?: string | null;
}

export interface Summary {
  total: number;
  active: number;
  queued: number;
  succeeded: number;
  failed: number;
  stopped: number;
}

export interface Pagination {
  returned: number;
  available: number;
  hasMore: boolean;
  /** @deprecated integer offsets are refused by the server; use nextCursorToken. */
  nextCursor?: number | null;
  truncated: boolean;
  generatedAt: string;
  /** F2.3 opaque keyset cursor for the next page. */
  nextCursorToken?: string | null;
  /** The supplied cursor belonged to another filter/sort and was not applied. */
  cursorExpired?: boolean;
  /** Jobs pulled from Sling before in-memory filtering, separate from `available`. */
  windowSize?: number;
}

/** F2.4: one clustered failure. */
export interface Issue {
  fingerprint: string;
  topic: string;
  topicLabel: string;
  count: number;
  retained: number;
  truncated: boolean;
  firstSeen?: string | null;
  lastSeen?: string | null;
  sampleJobId: string;
  sampleQueue?: string | null;
  sampleMessage?: string | null;
}

export interface ScheduledJob {
  id: string;
  topic: string;
  topicLabel: string;
  nextExecution?: string | null;
  suspended: boolean;
  scheduleCount: number;
  properties: Record<string, string>;
  propertiesOmitted: boolean;
}

export interface ScheduledResponse {
  items: ScheduledJob[];
  total: number;
  generatedAt: string;
  readOnlyMode: boolean;
  writable: boolean;
  canCancel: boolean;
  horizonDays: number;
  note: string;
  /** Schedules on platform topics, withheld as outside this console's scope. */
  filteredOut?: number;
  scopedToConsole?: boolean;
  /** The caller's capability matrix, so the view names the effective role and write mode. */
  capabilities?: Capabilities;
}

export interface QuarantineRecord {
  id: string;
  jobId: string;
  fingerprint: string;
  topic: string;
  topicLabel?: string | null;
  queue?: string | null;
  state: string;
  slingState?: string | null;
  resultMessage?: string | null;
  properties: Record<string, string>;
  propertiesOmitted: boolean;
  stack?: string | null;
  logTail?: string | null;
  stackTruncated?: boolean;
  logTruncated?: boolean;
  capturedAt?: string | null;
  createdInstance?: string | null;
  targetInstance?: string | null;
  sizeBytes: number;
  redriveJobId?: string | null;
  redrivenAt?: string | null;
}

export interface QuarantinePage {
  records: QuarantineRecord[];
  total: number;
  truncated: boolean;
  fingerprints: string[];
  generatedAt: string;
  /**
   * C1: the server's effective redrive verdict — writable console *and* a role that may requeue.
   * Render the Redrive control from this field alone.
   */
  canRedrive?: boolean;
  /** Failures on platform topics, withheld as outside this console's scope. */
  filteredOut?: number;
}

export interface RedriveResponse {
  quarantineId: string;
  jobId?: string | null;
  topic: string;
  outcome: string;
  message: string;
}

export interface ListResponse {
  jobs: Job[];
  summary: Summary;
  /**
   * Counts per state over the same window before the state filter, so a KPI chip can say how many
   * jobs selecting it would show. `summary` counts only the rows this response returned.
   */
  stateCounts?: Summary;
  topicGroups: Record<string, Record<string, string>>;
  topics: Topic[];
  vendors: Vendor[];
  topicStatistics: Array<Record<string, unknown>>;
  pagination: Pagination;
  warnings: string[];
  partial: boolean;
  /** Seven values: the five normalised buckets plus the raw states FAILED folds together. */
  validStates: StateFilter[];
  capabilities: Capabilities;
  generatedAt: string;
  /** F2.4: present when group=fingerprint. */
  issues?: Issue[];
  group?: string | null;
  /**
   * A configuration fact: the request succeeded, and the answer is empty or limited on purpose.
   * `NO_TOPICS_CONFIGURED` means the application-jobs scope has nothing to scan — show the notice
   * and the way out, never an empty table that reads as "no jobs".
   */
  notice?: { code: string; message: string } | null;
}

export interface Stats {
  overall: Record<string, number | string>;
  topics: Array<Record<string, unknown>>;
  history: Array<{ t: number; active: number; queued: number; failed: number; finished: number; processed: number }>;
  health: { available?: boolean; instanceId?: string; uptimeMs?: number };
  capabilities: Capabilities;
  generatedAt: string;
}

export interface AuditRecord {
  id: string;
  created: number;
  action: string;
  actor: string;
  role: string;
  jobId?: string;
  topic?: string;
  outcome: string;
  message?: string;
  remoteIp?: string;
  userAgent?: string;
  durationMs: number;
  metadata: Record<string, string>;
  /** F7.5: the credential's principal and the repository user the resolver ran as. */
  authenticatedAs?: string;
  effectiveUser?: string;
}

export interface AuditPage {
  records: AuditRecord[];
  total: number;
  truncated: boolean;
  generatedAt?: string;
}

/** F5.2: one instance-admin affordance; only `enabled` may decide whether it is rendered. */
export interface TopologyLink {
  enabled: boolean;
  href?: string;
  reason?: string | null;
}

/** F5.2: what kind of instance the console is running on, and what it may offer. */
export interface Topology {
  profile: 'aemaacs' | 'sdk' | 'ams' | 'unknown' | string;
  tier: 'author' | 'publish' | 'unknown' | string;
  mutableApps: boolean;
  selfServiceConfig: boolean;
  installPermitted: boolean;
  packageManager: boolean;
  cloud: boolean;
  sdk: boolean;
  author: boolean;
  publish: boolean;
  probeFailed: boolean;
  detail: string;
  links: Record<string, TopologyLink>;
}

/** F5.3: an unresolved placeholder is a configuration error, never an environment label. */
export interface EnvironmentIdentity {
  id: string;
  region: string;
  label: string;
  configured: boolean;
  unresolved: boolean;
  detail: string;
}

/** F5.1: one readiness row. FAIL is actionable, SKIP means the probe could not judge. */
export interface ReadinessCheck {
  id: string;
  label: string;
  status: 'PASS' | 'WARN' | 'FAIL' | 'SKIP';
  detail: string;
  fix?: string | null;
}

export interface ReadinessReport {
  status: 'PASS' | 'WARN' | 'FAIL';
  fail: number;
  warn: number;
  /** L5: rows the probe could not judge; absent on an older server. */
  skip?: number;
  generatedAt: string;
  checks: ReadinessCheck[];
}

export interface Meta {
  title: string;
  version: string;
  instanceId: string;
  generatedAt: string;
  csrfTokenUrl: string;
  user: { id: string; role: Role; displayName?: string; email?: string; groups?: string[] };
  capabilities: Capabilities;
  topics: Topic[];
  vendors: Vendor[];
  defaults: { scope: string; limit: number };
  limits: {
    maxLimit: number;
    maxBulkActions: number;
    maxExportRows: number;
    /** The server's reason rule, so the dialog does not hardcode 3 (M9). */
    minReasonLength: number;
    /** The retention the purge applies; the dialog shows this number (H7). */
    auditRetentionDays: number;
  };
  features: Record<string, boolean>;
  readOnlyMode: boolean;
  elevation?: Elevation;
  runModes: string;
  /** F5.2/F5.3 — absent on an older server, so every read must be optional. */
  topology?: Topology;
  environment?: EnvironmentIdentity;
  /** F7.5: who the request is authenticated as, and who it is effective as (absent on old servers). */
  impersonation?: {
    effectiveUser?: string | null;
    authenticatedAs?: string | null;
    impersonator?: string | null;
    impersonating?: boolean;
    imsBound?: boolean;
    imsOrg?: string | null;
    imsEmail?: string | null;
  };
  /** F7.5: the IMS org/domain binding report the server computed for this request. */
  ims?: {
    enforced: boolean;
    allowedOrg?: string | null;
    claimPresent?: boolean;
    org?: string | null;
    email?: string | null;
    bypassAllowed?: boolean;
  };
  /** F8.11: which outbound transports are on; URLs are never returned. */
  relay?: { enabled: boolean; slack: boolean; teams: boolean; email: boolean; emailDefault?: boolean };
}

export interface ActionOutcome {
  jobId: string;
  action: string;
  outcome: string;
  message: string;
  newJobId?: string;
  verified: boolean;
  auditRecorded: boolean;
  /** The policy reason behind the outcome: `OK` when it ran, otherwise why it was refused. */
  reason?: ActionReason;
  /** The state the job was in when the action was evaluated, in the normalised bucket. */
  previousState?: string | null;
  /** The raw Sling state observed after the action; null when it could not be observed. */
  observedState?: string | null;
  /** True only for STOP_REQUESTED: accepted, but the job has not transitioned yet. */
  pending?: boolean;
}

/** Per-batch tally; `applied + skipped + failed === results.length`. */
export interface ActionSummary {
  applied: number;
  skipped: number;
  failed: number;
}

/**
 * T10.2: a background recovery batch (`POST /api/bulk`).
 *
 * `processed` counts the jobs the chunks have reported on; `applied + skipped + failed` partition
 * it. A batch abandoned by a pod recycle stays `RUNNING` with its last honest counts — nothing
 * resumes it, so start a new batch for the remainder.
 */
export interface BulkStatus {
  id: string;
  action: string;
  status: 'QUEUED' | 'RUNNING' | 'DONE' | 'CANCELLED' | 'FAILED' | 'ABANDONED';
  total: number;
  processed: number;
  applied: number;
  skipped: number;
  failed: number;
  createdBy: string;
  createdAt: number;
  finishedAt?: number | null;
  message?: string | null;
}

export interface ActionResponse {
  results: ActionOutcome[];
  success: boolean;
  message: string;
  summary?: ActionSummary;
  /** True when this response was served from the stored result of an earlier identical request. */
  replayed?: boolean;
}

/** One line of a dry-run plan. */
export interface ActionPlanItem {
  jobId: string;
  action: string;
  allowed: boolean;
  reason: ActionReason;
  previousState?: string | null;
  slingState?: string | null;
}

/** The answer to `dryRun: true`: what the batch would do, written by the server's one matrix. */
export interface ActionPlan {
  action: string;
  dryRun: boolean;
  items: ActionPlanItem[];
  allowed: number;
  blocked: number;
}

export interface HealthMonitor {
  /** Which field monitors key on — `status` is the one the HTTP response advertises. */
  key: string;
  degradedValues: string[];
  reason: string;
}

export interface Health {
  status: 'UP' | 'DEGRADED';
  version: string;
  instanceId: string;
  jobManagerAvailable: boolean;
  uptimeMs: number;
  /** How to monitor this instance without parsing the console report. */
  monitor?: HealthMonitor;
  /** F5.1/F5.2/F5.3: the doctor's rows, the instance kind and the environment stamp. */
  readiness?: ReadinessReport;
  topology?: Topology;
  environment?: EnvironmentIdentity;
  tier?: string;
  /** F6.3: the console's own tagged checks, the same report the Sling health checks emit. */
  console?: ConsoleHealth;
}

/** One row of the console's own health report (F6.3). */
export interface ConsoleHealthRow {
  id: string;
  label: string;
  status: 'PASS' | 'WARN' | 'FAIL' | 'UNKNOWN' | 'SKIP';
  detail: string;
  fix?: string | null;
  /** 'console' rows can turn the console check CRITICAL; 'platform' rows are AEM-side. */
  scope: 'console' | 'platform';
}

export interface ConsoleHealth {
  status: 'PASS' | 'WARN' | 'FAIL' | 'UNKNOWN' | 'SKIP';
  fail: number;
  warn: number;
  unknown: number;
  generatedAt: string;
  rows: ConsoleHealthRow[];
  tags: string[];
}

/** F6.4: one queue on the health board. */
export interface QueueSlo {
  targetMs: number;
  /** NO_DATA is not a pass: it means nothing was waiting to measure. */
  state: 'PASS' | 'BREACH' | 'NO_DATA' | 'UNKNOWN';
  samples: number;
  breaches: number;
  /** P6-08: null below the minimum sample count — one job is not a share. */
  burnRate5m: number | null;
  burnRate60m: number | null;
  samples5m?: number;
  samples60m?: number;
}

export interface QueueRow {
  name: string;
  depth: number;
  active: number;
  topics: string[];
  suspended: boolean;
  arrivalPerMin?: number | null;
  completionPerMin?: number | null;
  waitP50Ms?: number | null;
  waitP95Ms?: number | null;
  oldestWaitMs?: number | null;
  serviceAvgMs: number;
  drainEtaSeconds?: number | null;
  /** P6-20: true when the ETA hit the 30-day clamp; render "> 30 d". */
  drainEtaCapped?: boolean;
  stalled: boolean;
  stallDetail?: string | null;
  maxParallel?: number | null;
  slo: QueueSlo;
  sampled: boolean;
}

export interface QueueBoard {
  generatedAt: string;
  sloMs: number;
  sloState: 'PASS' | 'BREACH' | 'NO_DATA' | 'UNKNOWN';
  sampleLimitPerTopic: number;
  truncated: boolean;
  queues: QueueRow[];
  notes: string[];
  what?: string;
  /** P6-03: the board is a sampler snapshot; stale means older than staleAfterMs. */
  stale?: boolean;
  ageMs?: number | null;
  staleAfterMs?: number;
  sampleDurationMs?: number;
}

/** F6.5: the administrator-only self-diagnosis report. */
export interface DiagnosticsCheck {
  id: string;
  label: string;
  status: 'PASS' | 'WARN' | 'FAIL' | 'UNKNOWN' | 'SKIP';
  detail: string;
  fix?: string | null;
}

export interface Diagnostics {
  generatedAt: string;
  instanceId: string;
  version: string;
  user: {
    id: string;
    role: string;
    derivation: string[];
    groups?: Record<string, Array<{ group: string; member: boolean }>>;
    capabilities?: Capabilities;
  };
  serviceUser: { subservice: string; mappingPid: string; resolved: boolean; resolvedUser?: string | null };
  csrf: { tokenUrl: string; enforcedBy: string; probe: string };
  jobManager: { available: boolean; bounds?: Record<string, number> };
  topics: { catalogSize: number; handlersKnown: boolean; hiddenTopics?: number };
  snapshot: { lastWrite?: number | null; ageSeconds?: number | null; metricsEnabled: boolean };
  audit: { path: string; probe: { status: string; residue: boolean | null; detail: string; sandboxed: boolean; method?: string } };
  sinks: Array<Record<string, unknown>>;
  health?: Record<string, unknown>;
  queue?: Record<string, unknown>;
  settings: Record<string, unknown>;
  settingsKeys: string[];
  redaction: { applied: boolean; rule: string };
  queryHints: string[];
  checks: DiagnosticsCheck[];
}
