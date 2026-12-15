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
  /** Defaults to a deterministic valid UUID per batch index. */
  batchRequestId?: (base: string, index: number) => string;
}

export function apiClientMock(options: ApiClientMockOptions = {}) {
  const apiBase = options.apiBase ?? '/apps/x/jcr:content/api';
  return {
    fetchMeta: vi.fn(),
    fetchJobs: vi.fn(),
    fetchJob: vi.fn(),
    fetchStats: vi.fn(),
    fetchAudit: vi.fn(),
    fetchScheduled: vi.fn(),
    fetchQuarantine: vi.fn(),
    fetchQueue: vi.fn(),
    fetchDiagnostics: vi.fn(),
    fetchHealth: vi.fn(),
    postAction: vi.fn(),
    planAction: vi.fn(),
    purgeAudit: vi.fn(),
    redrive: vi.fn(),
    /** Identity on a test's params: the window resolution is covered by the client's own tests. */
    resolveJobWindow: (params: Record<string, unknown>) => params,
    cancelSchedule: vi.fn(),
    /** T10.6: the background recovery batch. */
    startBulk: vi.fn(),
    bulkStatus: vi.fn(),
    cancelBulk: vi.fn(),
    grantElevation: vi.fn(),
    revokeElevation: vi.fn(),
    // Gap #2: the shared views degrade to an empty team list by default, so a test that does not
    // care about them behaves exactly as before; one that does overrides these.
    listSharedViews: vi.fn(async () => []),
    saveSharedView: vi.fn(),
    deleteSharedView: vi.fn(),
    newRequestId: options.newRequestId ?? (() => 'req-1'),
    batchRequestId: options.batchRequestId ?? ((_base: string, index: number) =>
      `00000000-0000-4000-8000-${index.toString(16).padStart(12, '0')}`),
    onSessionExpired: vi.fn(() => () => undefined),
    REQUEST_TIMEOUT_MS: 25_000,
    auditCsvUrl:
      options.auditCsvUrl ??
      ((params: Record<string, unknown>) =>
        `${apiBase}/audit.csv?${new URLSearchParams(
          Object.entries(params)
            .filter(([, value]) => value !== undefined)
            .map(([key, value]) => [key, String(value)]),
        ).toString()}`),
    apiBase,
    exportBase: apiBase,
    isMockMode: () => false,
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
