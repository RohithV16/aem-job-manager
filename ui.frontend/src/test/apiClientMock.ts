import { vi } from 'vitest';

/**
 * One definition of the `api/client` module mock.
 *
 * Six test files each carried their own copy of this 24-key block — identical except for the API
 * base, one CSV url and (needlessly) the `ApiError` shape. Copies drift: a new client export had to
 * be added to all six or the test that used it failed at runtime with an undefined function, and
 * Sonar counted the block as duplicated lines six times over.
 *
 * `vi.mock` factories are hoisted above imports, so tests import this module dynamically inside the
 * factory (`vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock())`).
 */
export interface ApiClientMockOptions {
  /** Defaults to the console's real page path. */
  apiBase?: string;
  /** Defaults to the query-building implementation the real client uses. */
  auditCsvUrl?: (params: Record<string, unknown>) => string;
  /** Defaults to a fixed id; a test that asserts on it overrides this. */
  newRequestId?: () => string;
}

export function apiClientMock(options: ApiClientMockOptions = {}) {
  const apiBase = options.apiBase ?? '/apps/x/jcr:content/api';
  return {
    withRequestTimeout: mockWithRequestTimeout,
    fetchMeta: vi.fn(),
    fetchJobs: vi.fn(),
    fetchJob: vi.fn(),
    fetchStats: vi.fn(),
    fetchAudit: vi.fn(),
    fetchQuarantine: vi.fn(),
    fetchQueue: vi.fn(),
    fetchDiagnostics: vi.fn(),
    fetchHealth: vi.fn(),
    postAction: vi.fn(),
    planAction: vi.fn(),
    redrive: vi.fn(),
    /** Identity on a test's params: the window resolution is covered by the client's own tests. */
    resolveJobWindow: (params: Record<string, unknown>) => params,
    grantElevation: vi.fn(),
    revokeElevation: vi.fn(),
    // The shared views degrade to an empty team list by default, so a test that does not
    // care about them behaves exactly as before; one that does overrides these.
    listSharedViews: vi.fn(() => Promise.resolve([])),
    saveSharedView: vi.fn(),
    deleteSharedView: vi.fn(),
      // the jobs CSV export URL; mirror the real param mapping closely enough for link assertions.
    listCsvUrl: (params: Record<string, unknown>) =>
      `${apiBase}/list.csv?${new URLSearchParams(
        Object.entries(params)
          .filter(([, value]) => value !== undefined && value !== '' && value !== null)
          .flatMap(([key, value]) => (Array.isArray(value) ? value.map((v) => [key, String(v)]) : [[key, String(value)]])),
      ).toString()}`,
    // the Trigger dashboard client calls.
    fetchTriggerTemplate: vi.fn(),
    fetchTriggerTemplateByTopic: vi.fn(),
    triggerJob: vi.fn(),
    newRequestId: options.newRequestId ?? (() => 'req-1'),
    onSessionExpired: vi.fn(() => () => undefined),
    REQUEST_TIMEOUT_MS: 25_000,
    downloadCsv: vi.fn(() => Promise.resolve()),
    auditCsvUrl:
      options.auditCsvUrl ??
      ((params: Record<string, unknown>) =>
        `${apiBase}/audit.csv?${new URLSearchParams(
          Object.entries(params)
            .filter(([, value]) => value !== undefined)
            .map(([key, value]) => [key, String(value)]),
        ).toString()}`),
    attestationCsvUrl: () => `${apiBase}/attestation.csv`,
    resolveApiBase: () => apiBase,
    isMockMode: () => false,
    isRateLimitError: (error: unknown) =>
      Boolean(error && typeof error === 'object' && (error as { status?: number }).status === 429),
    JOB_STATES: ['ACTIVE', 'QUEUED', 'SUCCEEDED', 'FAILED', 'STOPPED'],
    // The richer shape: a test that constructs `new ApiError(status, code, message)` needs the
    // fields, and one that constructs it bare is unaffected.
    ApiError: class ApiError extends Error {
      status: number;
      code: string;

      constructor(status = 0, code = 'ERROR', message = '') {
        super(message);
        this.status = status;
        this.code = code;
      }
    },
  };
}

function mockWithRequestTimeout<T>(
  task: (signal: AbortSignal) => Promise<T>,
  caller?: AbortSignal,
): Promise<T> {
  const controller = new AbortController();
  let timer: ReturnType<typeof setTimeout> | undefined;
  let onAbort: (() => void) | undefined;
  const aborted = new Promise<never>((_, reject) => {
    onAbort = () => {
      controller.abort(caller?.reason);
      const error = new Error('The poll was aborted.');
      error.name = 'AbortError';
      reject(error);
    };
    if (caller?.aborted) onAbort();
    else caller?.addEventListener('abort', onAbort, { once: true });
  });
  const timeout = new Promise<never>((_, reject) => {
    timer = setTimeout(() => {
      controller.abort();
      reject(new Error('The poll timed out.'));
    }, 25_000);
  });
  return Promise.race([task(controller.signal), timeout, aborted]).finally(() => {
    if (timer !== undefined) clearTimeout(timer);
    if (caller && onAbort) caller.removeEventListener('abort', onAbort);
  });
}
