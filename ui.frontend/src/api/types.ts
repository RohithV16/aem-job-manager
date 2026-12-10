export type JobState = 'ACTIVE' | 'QUEUED' | 'SUCCEEDED' | 'FAILED' | 'STOPPED';
export type Role = 'none' | 'viewer' | 'operator' | 'admin';

export interface Capabilities {
  role: Role;
  canView: boolean;
  canStop: boolean;
  canRetry: boolean;
  canRemove: boolean;
  canRequeue: boolean;
  canViewAudit: boolean;
  canPurgeAudit: boolean;
  canViewVendors: boolean;
  canManageVendors: boolean;
  readOnlyMode: boolean;
}

export interface Topic {
  topic: string;
  label: string;
  vendorId?: string;
}

export interface Vendor {
  id: string;
  name: string;
  enabled: boolean;
  displayOrder: number;
  owner?: string;
  contact?: string;
  slaMinutes: number;
  oagEnabled: boolean;
  oagBaseUrl?: string;
  oagHealthPath?: string;
  oagAuthType?: string;
  credentialsConfigured: boolean;
  topicPatterns: string[];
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
  nextCursor?: number;
  truncated: boolean;
  generatedAt: string;
}

export interface ListResponse {
  jobs: Job[];
  summary: Summary;
  topicGroups: Record<string, Record<string, string>>;
  topics: Topic[];
  vendors: Vendor[];
  topicStatistics: Array<Record<string, unknown>>;
  pagination: Pagination;
  warnings: string[];
  partial: boolean;
  validStates: JobState[];
  capabilities: Capabilities;
  generatedAt: string;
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
}

export interface AuditPage {
  records: AuditRecord[];
  total: number;
  truncated: boolean;
}

export interface Meta {
  title: string;
  version: string;
  instanceId: string;
  generatedAt: string;
  csrfTokenUrl: string;
  user: { id: string; role: Role };
  capabilities: Capabilities;
  topics: Topic[];
  vendors: Vendor[];
  defaults: { scope: string; limit: number };
  limits: { maxLimit: number; maxBulkActions: number; maxExportRows: number };
  features: Record<string, boolean>;
  readOnlyMode: boolean;
  runModes: string;
}

export interface ActionOutcome {
  jobId: string;
  action: string;
  outcome: string;
  message: string;
  newJobId?: string;
  verified: boolean;
  auditRecorded: boolean;
}

export interface ActionResponse {
  results: ActionOutcome[];
  success: boolean;
  message: string;
}

export interface Health {
  status: 'UP' | 'DEGRADED';
  version: string;
  instanceId: string;
  jobManagerAvailable: boolean;
  uptimeMs: number;
}
