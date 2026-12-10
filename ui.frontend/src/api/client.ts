import type {
  ActionResponse,
  AuditPage,
  Health,
  Job,
  JobState,
  ListResponse,
  Meta,
  Stats,
  Vendor,
} from './types';

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

export interface JobQueryParams {
  scope?: string;
  topics?: string[];
  states?: string[];
  vendor?: string;
  queue?: string;
  q?: string;
  from?: string;
  to?: string;
  limit?: number;
  cursor?: number;
  sort?: string;
  order?: string;
  includeDetails?: boolean;
}

export interface AuditParams {
  from?: string;
  to?: string;
  action?: string;
  actor?: string;
  jobId?: string;
  outcome?: string;
  limit?: number;
}

const root = document.getElementById('aem-job-manager-root');
export const apiBase = root?.dataset.apiBase ?? '/bin/aem-job-manager';
const pagePath = root?.dataset.pagePath ?? '';
export const exportBase = pagePath
  ? `${pagePath.split('/jcr:content')[0]}/jcr:content/api`
  : '/apps/aem-job-manager/content/dashboard/jcr:content/api';
const mockMode = new URLSearchParams(window.location.search).has('mock');

let csrf: { value: string; at: number } | null = null;
const etagCache = new Map<string, { etag: string; data: unknown }>();

export function isMockMode(): boolean {
  return mockMode;
}

async function csrfToken(): Promise<string> {
  if (csrf && Date.now() - csrf.at < 10 * 60_000) {
    return csrf.value;
  }
  const response = await fetch('/libs/granite/csrf/token.json', { credentials: 'same-origin' });
  if (!response.ok) {
    throw new ApiError(response.status, 'CSRF_UNAVAILABLE', 'Could not obtain a CSRF token.');
  }
  const payload = (await response.json()) as { token?: string };
  if (!payload.token) {
    throw new ApiError(500, 'CSRF_UNAVAILABLE', 'AEM returned an empty CSRF token.');
  }
  csrf = { value: payload.token, at: Date.now() };
  return payload.token;
}

async function request<T>(path: string, init: RequestInit = {}, retry = true, base = apiBase): Promise<T> {
  const method = (init.method ?? 'GET').toUpperCase();
  const headers = new Headers(init.headers);
  headers.set('Accept', 'application/json');
  if (init.body) {
    headers.set('Content-Type', 'application/json');
  }
  if (method !== 'GET') {
    headers.set('CSRF-Token', await csrfToken());
  }
  const response = await fetch(`${base}${path}`, {
    credentials: 'same-origin',
    ...init,
    headers,
  });
  if (response.status === 403 && method !== 'GET' && retry) {
    csrf = null;
    return request<T>(path, init, false, base);
  }
  const text = await response.text();
  let payload: unknown;
  try {
    payload = text ? JSON.parse(text) : undefined;
  } catch {
    payload = undefined;
  }
  if (!response.ok) {
    const error = (payload as { error?: { code?: string; message?: string } } | undefined)?.error;
    throw new ApiError(response.status, error?.code ?? `HTTP_${response.status}`,
      error?.message ?? (response.statusText || 'The request failed.'));
  }
  return payload as T;
}

async function cachedRequest<T>(path: string, base = apiBase): Promise<T> {
  const url = `${base}${path}`;
  const cached = etagCache.get(url);
  const headers = new Headers({ Accept: 'application/json' });
  if (cached) {
    headers.set('If-None-Match', cached.etag);
  }
  const response = await fetch(url, { credentials: 'same-origin', headers });
  if (response.status === 304 && cached) {
    return cached.data as T;
  }
  const text = await response.text();
  const data = text ? (JSON.parse(text) as T) : (undefined as T);
  if (!response.ok) {
    throw new ApiError(response.status, `HTTP_${response.status}`, 'The jobs query failed.');
  }
  const etag = response.headers.get('ETag');
  if (etag) {
    etagCache.set(url, { etag, data });
  }
  return data;
}

export function jobQueryString(params: JobQueryParams): string {
  const search = new URLSearchParams();
  if (params.scope) search.set('scope', params.scope);
  if (params.vendor) search.set('vendor', params.vendor);
  if (params.queue) search.set('queue', params.queue);
  if (params.q) search.set('q', params.q);
  if (params.from) search.set('from', params.from);
  if (params.to) search.set('to', params.to);
  if (params.limit) search.set('limit', String(params.limit));
  if (params.cursor) search.set('cursor', String(params.cursor));
  if (params.sort) search.set('sort', params.sort);
  if (params.order) search.set('order', params.order);
  if (params.includeDetails) search.set('includeDetails', 'true');
  params.topics?.forEach((topic) => search.append('topic', topic));
  params.states?.forEach((state) => search.append('state', state));
  return search.toString();
}

export async function fetchMeta(): Promise<Meta> {
  if (mockMode) {
    return (await import('./mock')).mockMeta();
  }
  return request<Meta>('/meta');
}

export async function fetchJobs(params: JobQueryParams, _signal?: AbortSignal): Promise<ListResponse> {
  if (mockMode) {
    return (await import('./mock')).mockJobs(params);
  }
  const query = jobQueryString(params);
  return cachedRequest<ListResponse>(`/list.model.json${query ? `?${query}` : ''}`, exportBase);
}

export async function fetchJob(id: string, signal?: AbortSignal): Promise<Job> {
  if (mockMode) {
    return (await import('./mock')).mockDetail(id);
  }
  return request<Job>(`/detail.model.json?id=${encodeURIComponent(id)}`, { signal }, true, exportBase);
}

export async function fetchStats(params: Pick<JobQueryParams, 'scope' | 'topics' | 'vendor'>): Promise<Stats> {
  if (mockMode) {
    return (await import('./mock')).mockStats(params);
  }
  const search = new URLSearchParams();
  if (params.scope) search.set('scope', params.scope);
  if (params.vendor) search.set('vendor', params.vendor);
  params.topics?.forEach((topic) => search.append('topic', topic));
  return request<Stats>(`/stats?${search.toString()}`);
}

export async function fetchAudit(params: AuditParams): Promise<AuditPage> {
  if (mockMode) {
    return (await import('./mock')).mockAudit(params);
  }
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== '') {
      search.set(key, String(value));
    }
  });
  return request<AuditPage>(`/audit?${search.toString()}`);
}

export function auditCsvUrl(params: AuditParams): string {
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== '') {
      search.set(key, String(value));
    }
  });
  search.set('format', 'csv');
  return `${apiBase}/audit?${search.toString()}`;
}

export async function fetchVendors(): Promise<{ vendors: Vendor[]; healthEnabled: boolean }> {
  if (mockMode) {
    return (await import('./mock')).mockVendors();
  }
  return request<{ vendors: Vendor[]; healthEnabled: boolean }>('/vendors');
}

export async function fetchVendorHealth(id: string): Promise<Record<string, unknown>> {
  if (mockMode) {
    return (await import('./mock')).mockHealth(id);
  }
  return request<Record<string, unknown>>(`/vendors?health=${encodeURIComponent(id)}`);
}

export async function postAction(action: string, jobIds: string[], reason: string): Promise<ActionResponse> {
  if (mockMode) {
    return (await import('./mock')).mockAction(action, jobIds, reason);
  }
  return request<ActionResponse>('/action', {
    method: 'POST',
    body: JSON.stringify({ action, jobIds, reason }),
  });
}

export async function purgeAudit(days: number): Promise<{ removedBuckets: number; olderThanDays: number }> {
  if (mockMode) {
    return { removedBuckets: 0, olderThanDays: days };
  }
  return request('/audit', { method: 'POST', body: JSON.stringify({ days }) });
}

export async function fetchHealth(): Promise<Health> {
  if (mockMode) {
    const meta = await (await import('./mock')).mockMeta();
    return {
      status: 'UP',
      version: meta.version,
      instanceId: meta.instanceId,
      jobManagerAvailable: true,
      uptimeMs: 86_400_000,
    };
  }
  return request<Health>('/health');
}

export const JOB_STATES: JobState[] = ['ACTIVE', 'QUEUED', 'SUCCEEDED', 'FAILED', 'STOPPED'];
