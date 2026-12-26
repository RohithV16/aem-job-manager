import type {
  ActionPlan,
  ActionResponse,
  Capabilities,
  AuditPage,
  Diagnostics,
  Health,
  Job,
  JobState,
  ListResponse,
  Meta,
  QuarantinePage,
  QuarantineRecord,
  QueueBoard,
  RedriveResponse,
  SharedView,
  Stats,
} from './types';
import { rangeStart, type Range } from '../lib/urlState';
import './mockVariant'; // capture the mock-variant query params before the router rewrites them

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
  queue?: string;
  q?: string;

  /**
   * An absolute window start. When absent, `range` is resolved at request time.
   */
  from?: string;
  to?: string;

  /**
   * A relative window ('1h' … '7d'), resolved to `from` when the request is built. Kept relative —
   * not a timestamp — so a poll on a tab left open recomputes the window instead of pinning it to
   * the moment the filter was set.
   */
  range?: string;
  limit?: number;
  /** Opaque keyset cursor from the previous page. */
  cursor?: string;
  sort?: string;
  order?: string;
  includeDetails?: boolean;
  /** Failure clustering. */
  group?: string;
  fingerprint?: string;
}

export interface AuditParams {
  from?: string;
  to?: string;
  action?: string;
  actor?: string;
  jobId?: string;
  outcome?: string;
  /** Exact request-correlation id; the server has always parsed it, the UI now exposes it (#3a). */
  requestId?: string;
  limit?: number;
}

const FALLBACK_API_BASE = '/apps/aem-job-manager/content/dashboard/jcr:content/api';
const FALLBACK_CSRF_URL = '/libs/granite/csrf/token.json';
let csrfUrl = FALLBACK_CSRF_URL;

  /** Only a same-origin http(s) URL may ever be used to fetch a CSRF token. */
export function setCsrfTokenUrl(raw: string | undefined | null): void {
  let next = FALLBACK_CSRF_URL;
  if (raw && typeof window !== 'undefined') {
    try {
      const parsed = new URL(raw, window.location.origin);
      next = (parsed.protocol === 'http:' || parsed.protocol === 'https:')
        && parsed.origin === window.location.origin
        ? parsed.pathname + parsed.search
        : FALLBACK_CSRF_URL;
    } catch {
      next = FALLBACK_CSRF_URL;
    }
  }
  if (next !== csrfUrl) {
    csrfUrl = next;
    csrf = null;
    csrfInFlight = null;
  }
}

export function resolveCsrfTokenUrl(): string {
  return csrfUrl;
}

/**
 * The page path the server stamps on the root element. The clientlib is loaded from `<head>`,
 * before the root div exists, so the module must not capture the value at import time: a lazy
 * resolver reads it on the first request (or when a test creates the root after importing).
 */
function readApiBase(): string {
  if (typeof document === 'undefined') return '';
  const root = document.getElementById('aem-job-manager-root');
  const pagePath = root?.dataset.pagePath ?? '';
  if (!pagePath) return '';
  // Every endpoint lives under the page's api resource tree: reads are Sling Models exporters
  // (.model.json), writes are resource-type bound servlets. There is no /bin servlet path anymore.
  return `${pagePath.split('/jcr:content')[0]}/jcr:content/api`;
}

let resolvedBase: string | null = readApiBase() || null;

export function resolveApiBase(): string {
  resolvedBase ??= readApiBase() || null;
  return resolvedBase ?? FALLBACK_API_BASE;
}

/** `?mock` is a development affordance. In a production bundle the branch disappears. */
export function isMockMode(
  search: string = typeof window === 'undefined' ? '' : window.location.search,
  dev: boolean = import.meta.env.DEV,
): boolean {
  return dev && new URLSearchParams(search).has('mock');
}

const mockMode = import.meta.env.DEV && isMockMode(window.location.search, true);

export const REQUEST_TIMEOUT_MS = 25_000;

interface TimeoutContext {
  signal: AbortSignal;
  timedOut: Promise<never>;
  aborted: Promise<never>;
  cleanup: () => void;
}

/**
 * Bound one request: abort it and reject after REQUEST_TIMEOUT_MS, keeping a caller's own
 * AbortSignal working. The explicit race means a fetch that ignores the signal (a mock, a browser
 * quirk) still cannot hold a poll lock forever.
 */
function timeoutContext(caller?: AbortSignal): TimeoutContext {
  const controller = new AbortController();
  let timer: ReturnType<typeof setTimeout> | undefined;
  let onAbort: (() => void) | undefined;
  let rejectAborted: ((reason?: unknown) => void) | undefined;
  const aborted = new Promise<never>((_, reject) => {
    rejectAborted = reject;
  });
  const timedOut = new Promise<never>((_, reject) => {
    timer = setTimeout(() => {
      controller.abort();
      reject(new ApiError(0, 'REQUEST_TIMEOUT', 'The request timed out.'));
    }, REQUEST_TIMEOUT_MS);
  });
  if (caller) {
    const abortFromCaller = () => {
      controller.abort(caller.reason);
      const reason = caller.reason instanceof Error
        ? caller.reason
        : Object.assign(new Error('The request was aborted.'), { name: 'AbortError' });
      rejectAborted?.(reason);
    };
    if (caller.aborted) {
      abortFromCaller();
    } else {
      onAbort = abortFromCaller;
      caller.addEventListener('abort', onAbort, { once: true });
    }
  }
  return {
    signal: controller.signal,
    timedOut,
    aborted,
    cleanup: () => {
      if (timer !== undefined) clearTimeout(timer);
      if (caller && onAbort) caller.removeEventListener('abort', onAbort);
    },
  };
}

/**
 * Bound one request: abort it and reject after REQUEST_TIMEOUT_MS, keeping a caller's own
 * AbortSignal working. Shared by the low-level request wrapper and poll callers that wrap a
 * higher-level fetch function.
 */
export function withRequestTimeout<T>(
  task: (signal: AbortSignal) => Promise<T>,
  caller?: AbortSignal,
): Promise<T> {
  const timeout = timeoutContext(caller);
  return Promise.race([task(timeout.signal), timeout.timedOut, timeout.aborted])
    .finally(timeout.cleanup);
}

const sessionExpiredListeners = new Set<() => void>();

/** Subscribe to "the AEM session expired" from any request path. Returns an unsubscribe function. */
export function onSessionExpired(listener: () => void): () => void {
  sessionExpiredListeners.add(listener);
  return () => {
    sessionExpiredListeners.delete(listener);
  };
}

function sessionExpiredError(): ApiError {
  const error = new ApiError(401, 'SESSION_EXPIRED',
    'Your AEM session has expired. Reload the page and sign in again.');
  sessionExpiredListeners.forEach((listener) => listener());
  return error;
}

let csrf: { value: string; at: number } | null = null;
let csrfInFlight: Promise<string> | null = null;

/**
 * Fetch the shared CSRF token with an internal timeout only. Caller AbortSignals must never cancel
 * this shared fetch: one aborted poll or dialog would otherwise break every concurrent write.
 */
async function fetchCsrfToken(): Promise<string> {
  const timeout = timeoutContext();
  try {
    const response = await Promise.race([
      fetch(csrfUrl, {
        credentials: 'same-origin',
        signal: timeout.signal,
      }),
      timeout.timedOut,
      timeout.aborted,
    ]);
    // The timeout and caller abort stay alive until the body has been read and parsed: a proxy
    // that sends headers and then stalls the body would otherwise wedge the request forever.
    const text = await Promise.race([response.text(), timeout.timedOut, timeout.aborted]);
    const type = response.headers.get('content-type') ?? '';
    // The token endpoint can expire, redirect or answer with the HTML login page just like any other
    // request: classify it the same way so the shell learns the session is gone instead of treating
    // the failure as a missing CSRF token.
    if (response.status === 401 || response.redirected || (response.ok && !type.includes('json'))) {
      throw sessionExpiredError();
    }
    let payload: { token?: string } = {};
    if (text) {
      try {
        payload = JSON.parse(text) as { token?: string };
      } catch {
        throw new ApiError(response.status, 'CSRF_UNAVAILABLE', 'Could not obtain a CSRF token.');
      }
    }
    if (!response.ok) {
      throw new ApiError(response.status, 'CSRF_UNAVAILABLE', 'Could not obtain a CSRF token.');
    }
    if (!payload.token) {
      throw new ApiError(500, 'CSRF_UNAVAILABLE', 'AEM returned an empty CSRF token.');
    }
    csrf = { value: payload.token, at: Date.now() };
    return payload.token;
  } finally {
    timeout.cleanup();
  }
}

async function csrfToken(caller?: AbortSignal): Promise<string> {
  if (caller?.aborted) throw new DOMException('aborted', 'AbortError');
  const shared = csrf && Date.now() - csrf.at < 10 * 60_000
    ? Promise.resolve(csrf.value)
    : (csrfInFlight ??= fetchCsrfToken().finally(() => {
      csrfInFlight = null;
    }));
  if (!caller) return shared;
    // The caller can abort its own wait without cancelling the shared fetch for other writers.
  return new Promise<string>((resolve, reject) => {
    const onAbort = () => reject(new DOMException('aborted', 'AbortError'));
    caller.addEventListener('abort', onAbort, { once: true });
    shared.then(
      (value) => { caller.removeEventListener('abort', onAbort); resolve(value); },
      (error) => { caller.removeEventListener('abort', onAbort); reject(error); },
    );
    });
  }

  /** True for the server's per-user scan/write rate-limit response. */
export function isRateLimitError(error: unknown): boolean {
  return error instanceof ApiError && error.status === 429;
}

async function request<T>(path: string, init: RequestInit = {}, retry = true, base = resolveApiBase()): Promise<T> {
  const method = (init.method ?? 'GET').toUpperCase();
  const headers = new Headers(init.headers);
  headers.set('Accept', 'application/json');
  if (init.body) {
    headers.set('Content-Type', 'application/json');
  }
  if (method !== 'GET') {
    headers.set('CSRF-Token', await csrfToken(init.signal ?? undefined));
  }
  const timeout = timeoutContext(init.signal ?? undefined);
  try {
    const response = await Promise.race([
      fetch(`${base}${path}`, {
        credentials: 'same-origin',
        ...init,
        signal: timeout.signal,
        headers,
      }),
      timeout.timedOut,
      timeout.aborted,
    ]);
    // The body read is covered by the same timeout/abort context as the headers. Reading it after
    // cleanup let a stalled response hold a caller (and its poll lock) forever.
    const text = await Promise.race([response.text(), timeout.timedOut, timeout.aborted]);
    const type = response.headers.get('content-type') ?? '';
    let payload: unknown;
    let parseFailed = false;
    if (text) {
      try {
        payload = JSON.parse(text);
      } catch {
        parseFailed = true;
      }
    }
    const error = (payload as { error?: { code?: string; message?: string } } | undefined)?.error;
    const errorMessage = error?.message ?? '';
    // Retry only an explicit CSRF rejection. A JSON 403 for ROLE_TOO_LOW/READ_ONLY/TOPIC_NOT_PERMITTED
    // is an authorization decision, and a non-JSON 403 may come from a proxy: neither may replay a
    // non-idempotent mutation.
    const csrfRejected = response.status === 403 && method !== 'GET'
      && (error?.code === 'CSRF_INVALID' || error?.code === 'CSRF_UNAVAILABLE'
        || /csrf/i.test(errorMessage));
    if (csrfRejected && retry) {
      csrf = null;
      return request<T>(path, init, false, base);
    }
    // An expired AEM session is a 200 HTML login page, not a JSON error: the console used to accept it
    // as an empty body and simply stop updating. A 204 or other empty/JSON response is not a login page.
    const htmlLoginPage = response.ok && response.status !== 204
      && /text\/html/i.test(type) && /<html|login/i.test(text);
    if (response.status === 401 || response.redirected || htmlLoginPage) {
      throw sessionExpiredError();
    }
    if (parseFailed) {
      if (!response.ok) {
        throw new ApiError(response.status, `HTTP_${response.status}`,
          response.statusText || 'The request failed.');
      }
      throw new ApiError(response.status, 'MALFORMED_RESPONSE',
        'The server answered with something that is not JSON.');
    }
    if (!response.ok) {
      throw new ApiError(response.status, error?.code ?? `HTTP_${response.status}`,
        error?.message ?? (response.statusText || 'The request failed.'));
    }
    return payload as T;
  } finally {
    timeout.cleanup();
  }
}

export function jobQueryString(params: JobQueryParams): string {
  const search = new URLSearchParams();
  if (params.scope) search.set('scope', params.scope);
  if (params.queue) search.set('queue', params.queue);
  if (params.q) search.set('q', params.q);
  if (params.from) search.set('from', params.from);
  if (params.to) search.set('to', params.to);
  if (params.limit) search.set('limit', String(params.limit));
  if (params.cursor) search.set('cursor', params.cursor);
  if (params.sort) search.set('sort', params.sort);
  if (params.order) search.set('order', params.order);
  if (params.includeDetails) search.set('includeDetails', 'true');
  if (params.group) search.set('group', params.group);
  if (params.fingerprint) search.set('fingerprint', params.fingerprint);
  params.topics?.forEach((topic) => search.append('topic', topic));
  params.states?.forEach((state) => search.append('state', state));
  return search.toString();
}

export async function fetchMeta(): Promise<Meta> {
  if (mockMode) {
    return (await import('./mock')).mockMeta();
  }
  const meta = await request<Meta>('/meta.model.json');
  setCsrfTokenUrl(meta.csrfTokenUrl);
  return meta;
}

/**
 * Applies the relative `range` to a concrete `from`, at the moment a request is built.
 *
 * <p>Call it once per logical load (a poll tick, a page fetch) rather than per page, so every page
 * of that load shares one window: a millisecond of drift between pages could put a boundary job on
 * two pages or on none.</p>
 */
export function resolveJobWindow(params: JobQueryParams): JobQueryParams {
  if (params.from || !params.range) {
    return params;
  }
  return { ...params, from: rangeStart(params.range as Range) };
}

export async function fetchJobs(params: JobQueryParams, signal?: AbortSignal): Promise<ListResponse> {
  // The rolling window is resolved here, once per request: the query key holds `range`, not the
  // instant it was first read, so an auto-refresh keeps meaning "the last 24 hours".
  const resolved = resolveJobWindow(params);
  if (mockMode) {
    return (await import('./mock')).mockJobs(resolved);
  }
  const query = jobQueryString(resolved);
  const querySuffix = query ? `?${query}` : '';
  return request<ListResponse>(`/list.model.json${querySuffix}`, { signal }, true, resolveApiBase());
}

export async function fetchJob(id: string, signal?: AbortSignal): Promise<Job> {
  if (mockMode) {
    return mockCall(async () => (await import('./mock')).mockDetail(id), 'Job not found');
  }
  return request<Job>(`/detail.model.json?id=${encodeURIComponent(id)}`, { signal }, true, resolveApiBase());
}

export async function fetchStats(params: Pick<JobQueryParams, 'scope' | 'topics'>): Promise<Stats> {
  if (mockMode) {
    return (await import('./mock')).mockStats(params);
  }
  const search = new URLSearchParams();
  if (params.scope) search.set('scope', params.scope);
  params.topics?.forEach((topic) => search.append('topic', topic));
  return request<Stats>(`/stats.model.json?${search.toString()}`);
}

export async function fetchAudit(params: AuditParams, signal?: AbortSignal): Promise<AuditPage> {
  if (mockMode) {
    return (await import('./mock')).mockAudit(params);
  }
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== '') {
      search.set(key, String(value));
    }
  });
  return request<AuditPage>(`/audit.model.json?${search.toString()}`, { signal });
}

/**
 * The jobs list as CSV (#2): the same params the JSON list sends, resolved through the same
 * window logic, at the export cap. The server truncates at `maxExportRows` (headers carry the
 * counts, but a download cannot read them) — the caller checks `pagination.available` first
 * and warns before downloading a partial file.
 */
export function listCsvUrl(params: JobQueryParams): string {
  const query = jobQueryString(resolveJobWindow(params));
  const querySuffix = query ? `?${query}` : '';
  return `${resolveApiBase()}/list.csv${querySuffix}`;
}

export function auditCsvUrl(params: AuditParams): string {
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== '') {
      search.set(key, String(value));
    }
  });
  return `${resolveApiBase()}/audit.csv?${search.toString()}`;
}

/** The administrator-only access-attestation export. */
export function attestationCsvUrl(): string {
  return `${resolveApiBase()}/attestation.csv`;
}

/** Downloads a same-origin CSV through fetch so session and error responses stay visible. */
export async function downloadCsv(url: string, filename: string): Promise<void> {
  const timeout = timeoutContext();
  try {
    const response = await Promise.race([
      fetch(url, { credentials: 'same-origin', signal: timeout.signal }),
      timeout.timedOut,
      timeout.aborted,
    ]);
    const type = response.headers.get('content-type') ?? '';
    if (response.status === 401 || response.redirected) {
      throw sessionExpiredError();
    }
    if (!response.ok) {
      let detail = response.statusText || `The export failed (HTTP ${response.status}).`;
      try {
        const body = await Promise.race([
          response.json(),
          timeout.timedOut,
          timeout.aborted,
        ]) as { error?: { message?: string } };
        if (body?.error?.message) detail = body.error.message;
      } catch {
        // A timeout while reading the error body is still a timeout, not an HTTP message.
        if (timeout.signal.aborted) {
          throw new ApiError(0, 'REQUEST_TIMEOUT', 'The request timed out.');
        }
        // Non-JSON error body: keep the HTTP message.
      }
      throw new Error(detail);
    }
    if (!type.includes('csv')) {
      // A 200 HTML login page is an expired session, not a failed export.
      let html = '';
      try {
        html = await Promise.race([response.text(), timeout.timedOut, timeout.aborted]);
      } catch {
        // A timeout while reading the body is still a timeout, not an unexpected response.
        if (timeout.signal.aborted) {
          throw new ApiError(0, 'REQUEST_TIMEOUT', 'The request timed out.');
        }
        // Unreadable body: fall through to the unexpected-response error.
      }
      if (/text\/html/i.test(type) && /<html|login/i.test(html)) {
        throw sessionExpiredError();
      }
      throw new Error('The export returned an unexpected response; your session may have expired.');
    }
    const blob = await Promise.race([response.blob(), timeout.timedOut, timeout.aborted]);
    const href = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = href;
    link.download = filename;
    document.body.appendChild(link);
    link.click();
    link.remove();
    window.setTimeout(() => URL.revokeObjectURL(href), 1000);
  } finally {
    timeout.cleanup();
  }
}

/**
 * A fresh UUID for one submission. Generated once per dialog opening, so a retry after a timeout
 * Reuses the same id and replays instead of executing the batch twice.
 */
export function newRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  if (typeof crypto !== 'undefined' && typeof crypto.getRandomValues === 'function') {
    const bytes = new Uint8Array(16);
    crypto.getRandomValues(bytes);
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
    return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
  }
  // Non-secure-context fallback: still a valid UUID v4 shape, which is what the server validates.
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (char) => {
    const random = Math.trunc(Math.random() * 16);
    const value = char === 'x' ? random : (random & 0x3) | 0x8;
    return value.toString(16);
  });
}

export async function postAction(
  action: string,
  jobIds: string[],
  reason: string,
  options: { requestId?: string; dryRun?: boolean; signal?: AbortSignal } = {},
): Promise<ActionResponse> {
  if (mockMode) {
    return (await import('./mock')).mockAction(action, jobIds, reason);
  }
  const body: Record<string, unknown> = { action, jobIds, reason };
  if (options.requestId) body.requestId = options.requestId;
  if (options.dryRun) body.dryRun = true;
  return request<ActionResponse>('/action', {
    method: 'POST',
    body: JSON.stringify(body),
    signal: options.signal,
  });
}

/** `dryRun: true`: what the single job action would do, with nothing written. */
export async function planAction(
  action: string,
  jobIds: string[],
): Promise<ActionPlan> {
  if (mockMode) {
    const items = jobIds.map((jobId) => ({
      jobId, action, allowed: true, reason: 'OK' as const,
      previousState: 'ACTIVE', slingState: 'ACTIVE',
    }));
    return { action, dryRun: true, items, allowed: items.length, blocked: 0 };
  }
  const body: Record<string, unknown> = { action, jobIds, reason: '', dryRun: true };
  return request<ActionPlan>('/action', { method: 'POST', body: JSON.stringify(body) });
}

export async function fetchQuarantine(fingerprint?: string, limit?: number): Promise<QuarantinePage> {
  if (mockMode) {
    return (await import('./mock')).mockQuarantine(fingerprint);
  }
  const parts: string[] = [];
  if (fingerprint) parts.push(`fingerprint=${encodeURIComponent(fingerprint)}`);
  if (limit && limit > 0) parts.push(`limit=${limit}`);
  const query = parts.length > 0 ? `?${parts.join('&')}` : '';
  return request<QuarantinePage>(`/quarantine${query}`);
}

export async function fetchQuarantineRecord(id: string): Promise<QuarantineRecord> {
  if (mockMode) {
    return (await import('./mock')).mockQuarantineRecord(id);
  }
  return request<QuarantineRecord>(`/quarantine?id=${encodeURIComponent(id)}`);
}

export async function redrive(
  id: string,
  reason: string,
  requestId?: string,
): Promise<RedriveResponse> {
  if (mockMode) {
    return (await import('./mock')).mockRedrive(id, reason);
  }
  const body = requestId ? { id, reason, requestId } : { id, reason };
  return request<RedriveResponse>('/quarantine', { method: 'POST', body: JSON.stringify(body) });
}

export async function grantElevation(
  minutes: number,
  reason: string,
  ticket: string,
): Promise<{ changed: boolean; elevation: unknown; capabilities: Capabilities }> {
  if (mockMode) {
    return (await import('./mock')).mockGrantElevation();
  }
  return request('/elevation', {
    method: 'POST',
    body: JSON.stringify({ minutes, reason, ticket }),
  });
}

export async function revokeElevation(): Promise<{ changed: boolean }> {
  if (mockMode) {
    return (await import('./mock')).mockRevokeElevation();
  }
  return request('/elevation', { method: 'DELETE' });
}

/**
 * The team-wide saved views.
 *
 * <p>`.json` is explicit because the servlet is registered with `sling.servlet.extensions=json`;
 * the response is the whole list, so a caller never has to merge pages. A failure is a failure —
 * the console keeps the built-in views available and says so, rather than pretending the
 * instance has none.</p>
 */
export async function listSharedViews(): Promise<SharedView[]> {
  if (mockMode) {
    return (await import('./mock')).mockSharedViews();
  }
  const payload = await request<{ views?: SharedView[] }>('/views.json');
  return Array.isArray(payload?.views) ? payload.views : [];
}

/** Upsert by id. Requires administrator role with effective writes (preserves original `createdBy`). */
export async function saveSharedView(view: {
  id: string;
  name: string;
  /** The serialised filter object (`JSON.stringify(filters)`), capped at 4096 characters. */
  filters: string;
}): Promise<SharedView> {
  if (mockMode) {
    return (await import('./mock')).mockSaveSharedView(view);
  }
  return request<SharedView>('/views.json', { method: 'POST', body: JSON.stringify(view) });
}

/** Remove a shared view: administrator with effective writes only. */
export async function deleteSharedView(id: string): Promise<{ id: string; deleted: boolean }> {
  if (mockMode) {
    return (await import('./mock')).mockDeleteSharedView(id);
  }
  return request<{ id: string; deleted: boolean }>(`/views.json?id=${encodeURIComponent(id)}`,
    { method: 'DELETE' });
}

/** One display row of a template job's payload, as the server redacted/truncated it (#13). */
export interface TemplateEntry {
  key: string;
  value: string;
  valueType: 'string' | 'number' | 'boolean' | 'other';
  redacted: boolean;
  truncated: boolean;
}

export interface TriggerTemplate {
  jobId: string;
  topic: string;
  omitted: boolean;
  entries: TemplateEntry[];
}

export interface TriggerResult {
  jobId: string;
  topic: string;
  replayed: boolean;
  message: string;
}

/**
 * Runs a mock fixture call and rethrows coded fixture errors as `ApiError`, so
 * mock mode exercises the same `instanceof ApiError` + status handling as live
 * mode (the detail page's missing-vs-load-failed distinction depends on it).
 */
async function mockCall<T>(call: () => Promise<T>, fallbackMessage: string): Promise<T> {
  try {
    return await call();
  } catch (error) {
    const coded = error as { code?: string; status?: number; message?: string };
    throw new ApiError(coded.status ?? 404, coded.code ?? 'NOT_FOUND', coded.message ?? fallbackMessage);
  }
}

/** The display payload of a job, for Trigger-dashboard template prefill. */
export async function fetchTriggerTemplate(jobId: string): Promise<TriggerTemplate> {
  if (mockMode) {
    return mockCall(async () => (await import('./mock')).mockTriggerTemplate(jobId), 'Template unavailable in mock mode.');
  }
  return request<TriggerTemplate>(`/trigger.json?jobId=${encodeURIComponent(jobId)}`);
}

/** The display payload of the last successful job on a topic (404 NO_SUCCESSFUL_JOB when none). */
export async function fetchTriggerTemplateByTopic(topic: string): Promise<TriggerTemplate> {
  if (mockMode) {
    return mockCall(async () => (await import('./mock')).mockTriggerTemplateByTopic(topic), 'Template unavailable in mock mode.');
  }
  return request<TriggerTemplate>(`/trigger.json?topic=${encodeURIComponent(topic)}`);
}

/**
 * Create one job now from the dashboard (#13). `params` carries only operator-typed values;
 * untouched template keys are absent and merged server-side over the template's raw payload.
 */
export async function triggerJob(command: {
  topic: string;
  params: Record<string, string | number | boolean>;
  removeKeys: string[];
  templateJobId?: string;
  reason: string;
  requestId: string;
}): Promise<TriggerResult> {
  if (mockMode) {
    return {
      jobId: 'mock-triggered-job',
      topic: command.topic,
      replayed: false,
      message: `Triggered job mock-triggered-job on topic ${command.topic}. (mock)`,
    };
  }
  return request<TriggerResult>('/trigger.json', {
    method: 'POST',
    body: JSON.stringify(command),
  });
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
      environment: meta.environment,
      topology: meta.topology,
      tier: meta.topology?.tier,
      console: {
        status: 'UNKNOWN', fail: 0, warn: 0, unknown: 1, generatedAt: new Date().toISOString(),
        rows: [
          { id: 'queues', label: 'Queue wait SLO', status: 'UNKNOWN', detail: 'No waiting job sampled.', scope: 'platform' },
        ],
      },
      readiness: {
        status: 'PASS', fail: 0, warn: 0, generatedAt: new Date().toISOString(),
        checks: [
          { id: 'groups', label: 'Console groups', status: 'PASS', detail: '3 configured group(s) resolve' },
          { id: 'serviceUser', label: 'Service user', status: 'PASS', detail: 'Service resolver opened.' },
          { id: 'audit', label: 'Audit write path', status: 'PASS', detail: '/var/aem-job-manager/audit is writable.' },
        ],
      },
    };
  }
  return request<Health>('/health.model.json');
}

/** The queue health board (fetched once per About visit and on manual reload). */
export async function fetchQueue(): Promise<QueueBoard> {
  if (mockMode) {
    return (await import('./mock')).mockQueue();
  }
  return request<QueueBoard>('/queue.model.json');
}

/** Administrator-only self-diagnosis. Called on demand, never on page load. */
export async function fetchDiagnostics(): Promise<Diagnostics> {
  if (mockMode) {
    return (await import('./mock')).mockDiagnostics();
  }
  return request<Diagnostics>('/diagnostics.model.json');
}

export const JOB_STATES: JobState[] = ['ACTIVE', 'QUEUED', 'SUCCEEDED', 'FAILED', 'STOPPED'];
