import { act, renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Job, ListResponse, Meta, Summary } from '../api/types';
import {
  fetchAudit,
  fetchDiagnostics,
  fetchJob,
  fetchJobs,
  fetchMeta,
  fetchQuarantine,
  planAction,
  postAction,
  redrive,
  triggerJob,
  REQUEST_TIMEOUT_MS,
} from '../api/client';
import {
  useAudit,
  useDiagnostics,
  useJob,
  useJobAction,
  useJobPlan,
  useJobs,
  useMeta,
  usePinnedJobs,
  useQuarantine,
  useRedrive,
  useTriggerJob,
} from '../hooks';

// One shared client mock (src/test/apiClientMock.ts); the factory is hoisted, so the
// module is imported dynamically.
vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock());

/* ── fixtures ─────────────────────────────────────────────────────────────── */

const summary = (over: Partial<Summary> = {}): Summary => ({
  total: 0, active: 0, queued: 0, succeeded: 0, failed: 0, stopped: 0, ...over,
});

const job = (id: string, over: Partial<Job> = {}): Job => ({
  id,
  topic: 'com/acme/import',
  topicLabel: `Import ${id}`,
  state: 'FAILED',
  slingState: 'ERROR',
  created: '2026-12-11T09:00:00Z',
  progressStep: 0,
  progressSteps: 0,
  retryCount: 0,
  numberOfRetries: 3,
  terminal: true,
  allowedActions: [],
  blockedReasons: {},
  phases: [],
  ...over,
});

function page(options: {
  ids?: string[]; token?: string; expired?: boolean; available?: number; generatedAt?: string;
} = {}): ListResponse {
  const ids = options.ids ?? ['job-1'];
  const generatedAt = options.generatedAt ?? '2026-12-11T09:00:00Z';
  return {
    jobs: ids.map((id) => job(id)),
    summary: summary({ total: options.available ?? ids.length, failed: ids.length }),
    topicGroups: {},
    topics: [],
    topicStatistics: [],
    pagination: {
      returned: ids.length,
      available: options.available ?? ids.length,
      hasMore: Boolean(options.token),
      nextCursorToken: options.token,
      cursorExpired: options.expired ?? false,
      truncated: false,
      generatedAt,
    },
    warnings: [],
    partial: false,
    validStates: ['ACTIVE', 'QUEUED', 'FAILED', 'STOPPED', 'SUCCEEDED'],
    capabilities: {
      role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true,
      canRequeue: true, canViewAudit: true, readOnlyMode: false, writable: true,
    },
    generatedAt,
  };
}

const meta = (over: Partial<Meta> = {}): Meta => ({
  title: 'Jobs',
  version: '1.0.0',
  instanceId: 'test',
  generatedAt: '2026-12-11T09:00:00Z',
  csrfTokenUrl: '/libs/granite/csrf/token.json',
  user: { id: 'admin', role: 'admin' },
  capabilities: {
    role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true,
    canRequeue: true, canViewAudit: true, readOnlyMode: false, writable: true,
  },
  topics: [],
  defaults: { scope: 'custom', limit: 100 },
  limits: { maxLimit: 500, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
  features: {},
  readOnlyMode: false,
  runModes: 'author',
  ...over,
});

/* ── harness ──────────────────────────────────────────────────────────────── */

let client: QueryClient;

function wrapper({ children }: { children: ReactNode }) {
  return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
}

const jobsMock = vi.mocked(fetchJobs);

beforeEach(() => {
  client = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: Infinity }, mutations: { retry: false } },
  });
  vi.clearAllMocks();
  jobsMock.mockResolvedValue(page());
  vi.mocked(fetchMeta).mockResolvedValue(meta());
});

afterEach(() => {
  client.clear();
  vi.useRealTimers();
});

/** Let an in-flight promise chain settle without sleeping a fixed number of milliseconds. */
async function flush() {
  await act(async () => {
    // React Query notifies its observers through a zero-delay task; one millisecond of fake time
    // runs that task and the render it schedules, without moving any meaningful clock forward.
    if (vi.isFakeTimers()) await vi.advanceTimersByTimeAsync(1);
  });
}

/** React Query resolves and notifies across a few microtask turns; give it a handful. */
async function settle(turns = 4) {
  for (let turn = 0; turn < turns; turn += 1) await flush();
}

describe('useJobs — the page chain', () => {
  it('exposes the head page’s summary, total and rows', async () => {
    jobsMock.mockResolvedValue(page({ ids: ['job-1', 'job-2'], available: 40 }));
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 0), { wrapper });

    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.jobs.map((row) => row.id)).toEqual(['job-1', 'job-2']);
    expect(result.current.loaded).toBe(2);
    // `available` is the server's total, not the number of rows on screen.
    expect(result.current.available).toBe(40);
    expect(result.current.data?.summary.total).toBe(40);
  });

  it('appends the next page and reports whether more remains', async () => {
    jobsMock.mockImplementation(async (params) =>
      params.cursor ? page({ ids: ['job-3'], token: undefined }) : page({ ids: ['job-1'], token: 'c1' }));
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 0), { wrapper });
    await waitFor(() => expect(result.current.loaded).toBe(1));
    expect(result.current.hasMore).toBe(true);

    act(() => result.current.fetchNextPage());
    await waitFor(() => expect(result.current.loaded).toBe(2));
    expect(result.current.jobs.map((row) => row.id)).toEqual(['job-1', 'job-3']);
    // The last page handed out no token, so the chain is finished.
    expect(result.current.hasMore).toBe(false);
  });

  it('issues one request for a next page even when two triggers fire in the same tick', async () => {
    jobsMock.mockImplementation(async (params) =>
      params.cursor ? page({ ids: ['job-3'], token: undefined }) : page({ ids: ['job-1'], token: 'c1' }));
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 0), { wrapper });
    await waitFor(() => expect(result.current.loaded).toBe(1));

    // The scroll sentinel and the "load more" button, both in one tick.
    act(() => {
      result.current.fetchNextPage();
      result.current.fetchNextPage();
    });
    await waitFor(() => expect(result.current.loaded).toBe(2));
    expect(jobsMock.mock.calls.filter(([params]) => params.cursor === 'c1')).toHaveLength(1);
  });

  it('asks for nothing more when the server says the list is exhausted', async () => {
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 0), { wrapper });
    await waitFor(() => expect(result.current.loaded).toBe(1));
    expect(result.current.hasMore).toBe(false);

    act(() => result.current.fetchNextPage());
    await flush();
    expect(jobsMock).toHaveBeenCalledTimes(1);
  });

  it('refreshes a held page on its poll turn, so a change below the fold is not frozen', async () => {
    vi.useFakeTimers();
    let pageTwoFetches = 0;
    jobsMock.mockImplementation(async (params) => {
      if (!params.cursor) return page({ ids: ['job-1'], token: 'c1' });
      // The second page's job changes state between the first load and the poll.
      pageTwoFetches += 1;
      return {
        ...page({ ids: ['job-2'], token: undefined }),
        jobs: [job('job-2', { state: pageTwoFetches > 1 ? 'SUCCEEDED' : 'FAILED' })],
      };
    });

    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 5), { wrapper });
    await settle();
    expect(result.current.loaded).toBe(1);

    act(() => result.current.fetchNextPage());
    await settle();
    expect(result.current.jobs.find((row) => row.id === 'job-2')?.state).toBe('FAILED');
    const pageTwoCallsBeforePoll = jobsMock.mock.calls.filter(([params]) => params.cursor === 'c1').length;

    // One poll interval: page 0 every tick plus one deeper page round-robin — with two pages open,
    // the held page is that one.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5_000);
    });
    await settle();

    expect(jobsMock.mock.calls.filter(([params]) => params.cursor === 'c1').length)
      .toBeGreaterThan(pageTwoCallsBeforePoll);
    expect(result.current.jobs.find((row) => row.id === 'job-2')?.state).toBe('SUCCEEDED');
    expect(result.current.jobs.map((row) => row.id)).toEqual(['job-1', 'job-2']);
  });

  it('drops back to the head page when a held cursor expired, and says which fetch refused it', async () => {
    jobsMock.mockImplementation(async (params) =>
      params.cursor
        ? page({ ids: ['job-2'], expired: true, token: undefined })
        : page({ ids: ['job-1'], token: 'c1' }));
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 0), { wrapper });
    await waitFor(() => expect(result.current.loaded).toBe(1));

    act(() => result.current.fetchNextPage());
    await waitFor(() => expect(result.current.cursorReset).not.toBeNull());

    expect(result.current.cursorReset?.from).toBe('page');
    // The refused page is gone: the list matches the banner instead of half-applying it.
    expect(result.current.pages).toHaveLength(1);
    expect(result.current.loaded).toBe(1);
  });

  it('reports an expired cursor on the head page without resetting a chain of one', async () => {
    jobsMock.mockResolvedValue(page({ ids: ['job-1'], expired: true, token: undefined }));
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 0), { wrapper });
    await waitFor(() => expect(result.current.loaded).toBe(1));

    expect(result.current.cursorExpired).toBe(true);
    // Nothing to reset: there is only the head page, so no banner is raised.
    expect(result.current.cursorReset).toBeNull();
    expect(result.current.pages).toHaveLength(1);
  });

  it('counts jobs that arrived after the list opened, until the operator acknowledges them', async () => {
    const later = new Date(Date.now() + 60_000).toISOString();
    jobsMock.mockResolvedValueOnce(page({ ids: ['job-1'], available: 2 }));
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 0), { wrapper });
    await waitFor(() => expect(result.current.loaded).toBe(1));
    expect(result.current.newSinceStart).toBe(0);

    jobsMock.mockResolvedValue({
      ...page({ ids: ['job-1', 'job-2'], available: 2 }),
      jobs: [job('job-1'), job('job-2', { created: later })],
    });
    act(() => result.current.refetch());
    await waitFor(() => expect(result.current.loaded).toBe(2));
    // `job-2` was created after the baseline, so it is new since the operator started.
    expect(result.current.newSinceStart).toBe(1);

    act(() => result.current.markSeen());
    await waitFor(() => expect(result.current.newSinceStart).toBe(0));
  });

 it('seeds "new since you started" from the server generatedAt instead of the client clock', async () => {
    const serverNow = Date.now() + 120_000;
    const generatedAt = new Date(serverNow).toISOString();
    const beforeServerStart = new Date(serverNow - 90_000).toISOString();
    jobsMock.mockResolvedValueOnce(page({ ids: ['job-1'], generatedAt }));
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 0), { wrapper });
    await waitFor(() => expect(result.current.loaded).toBe(1));

    jobsMock.mockResolvedValue({
      ...page({ ids: ['job-1', 'job-2'], generatedAt }),
      jobs: [job('job-1'), job('job-2', { created: beforeServerStart })],
    });
    act(() => result.current.refetch());
    await waitFor(() => expect(result.current.loaded).toBe(2));
    // a job created before the server timestamp must not be "new" just because
  // the browser clock lags.
    expect(result.current.newSinceStart).toBe(0);
  });

  it('surfaces a failed list request as an error instead of an empty table', async () => {
    jobsMock.mockRejectedValue(new Error('The jobs query failed.'));
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 0), { wrapper });
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.error?.message).toBe('The jobs query failed.');
    expect(result.current.jobs).toEqual([]);
  });

  it('times out a wedged poll, releases the lock and backs off before retrying', async () => {
    vi.useFakeTimers();
    let calls = 0;
    jobsMock.mockImplementation(async () => {
      calls += 1;
      if (calls === 1) return page({ ids: ['job-1'], token: undefined });
      return new Promise<ListResponse>(() => undefined);
    });
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 5), { wrapper });
    await settle();
    expect(result.current.loaded).toBe(1);
    expect(jobsMock).toHaveBeenCalledTimes(1);

    // First poll tick: the request never settles.
    await act(async () => { await vi.advanceTimersByTimeAsync(5_000); });
    expect(jobsMock).toHaveBeenCalledTimes(2);

    // The poll timeout releases the lock; the next tick is delayed by the backoff (3 s), then
    // the following interval tick is allowed to ask again.
    await act(async () => { await vi.advanceTimersByTimeAsync(REQUEST_TIMEOUT_MS); });
    await act(async () => { await vi.advanceTimersByTimeAsync(5_000); });
    expect(jobsMock.mock.calls.length).toBeGreaterThan(2);
  });

  it('backs off a failed poll by seconds, not milliseconds', async () => {
    vi.useFakeTimers();
    let calls = 0;
    jobsMock.mockImplementation(async () => {
      calls += 1;
      if (calls === 1) return page({ ids: ['job-1'], token: undefined });
      throw new Error('offline');
    });
    const { result } = renderHook(() => useJobs({ scope: 'custom' }, 5), { wrapper });
    await settle();
    expect(result.current.loaded).toBe(1);

    // Polls at 5 s and 10 s fail; the 6 s backoff after the second failure suppresses the 15 s
    // tick (with the old millisecond bug every tick fired).
    await act(async () => { await vi.advanceTimersByTimeAsync(15_500); });
    expect(calls).toBe(3);
  });

  it('aborts an in-flight poll when the effect is torn down or the hook unmounts', async () => {
    vi.useFakeTimers();
    let pollSignal: AbortSignal | undefined;
    let calls = 0;
    jobsMock.mockImplementation(async (_params, signal) => {
      calls += 1;
      if (calls === 1) return page({ ids: ['job-1'], token: undefined });
      pollSignal = signal;
      return new Promise<ListResponse>(() => undefined);
    });
    const { result, unmount } = renderHook(() => useJobs({ scope: 'custom' }, 5), { wrapper });
    await settle();
    expect(result.current.loaded).toBe(1);

    await act(async () => { await vi.advanceTimersByTimeAsync(5_000); });
    expect(pollSignal).toBeDefined();
    expect(pollSignal?.aborted).toBe(false);

    unmount();
    expect(pollSignal?.aborted).toBe(true);
  });
});

describe('useMeta — the elevation clock', () => {
  it('does not poll while no grant is live', async () => {
    vi.useFakeTimers();
    renderHook(() => useMeta(), { wrapper });
    await flush();
    expect(fetchMeta).toHaveBeenCalledTimes(1);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(120_000);
    });
    expect(fetchMeta).toHaveBeenCalledTimes(1);
  });

  it('polls while a break-glass grant is active, so the banner cannot outlive it', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchMeta).mockResolvedValue(meta({
      elevation: {
        maxMinutes: 120, active: true, userId: 'admin',
        reason: 'incident', ticket: 'INC-1', expiresAt: '2026-12-12T12:00:00Z',
      },
    }));
    renderHook(() => useMeta(), { wrapper });
    await flush();
    expect(fetchMeta).toHaveBeenCalledTimes(1);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(30_000);
    });
    expect(fetchMeta).toHaveBeenCalledTimes(2);
  });

  it('stops polling once the session has expired', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchMeta).mockResolvedValue(meta({
      elevation: {
        maxMinutes: 120, active: true, userId: 'admin',
        reason: 'incident', ticket: 'INC-1', expiresAt: '2026-12-12T12:00:00Z',
      },
    }));
    const { rerender } = renderHook(({ expired }: { expired: boolean }) => useMeta(expired), {
      wrapper,
      initialProps: { expired: false },
    });
    await flush();
    expect(fetchMeta).toHaveBeenCalledTimes(1);

    rerender({ expired: true });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(120_000);
    });
    expect(fetchMeta).toHaveBeenCalledTimes(1);
  });
});

describe('query gates', () => {
  it('does not fetch a job until there is an id', async () => {
    const { result, rerender } = renderHook(({ id }: { id: string | null }) => useJob(id, 0), {
      wrapper,
      initialProps: { id: null as string | null },
    });
    await flush();
    expect(fetchJob).not.toHaveBeenCalled();
    expect(result.current.fetchStatus).toBe('idle');

    vi.mocked(fetchJob).mockResolvedValue(job('job-9'));
    rerender({ id: 'job-9' });
    await waitFor(() => expect(result.current.data?.id).toBe('job-9'));
  });

  it('keeps diagnostics, audit and quarantine quiet until asked for', async () => {
    vi.mocked(fetchDiagnostics).mockResolvedValue({} as never);
    vi.mocked(fetchAudit).mockResolvedValue({ records: [], total: 0, truncated: false });
    vi.mocked(fetchQuarantine).mockResolvedValue({
      records: [], total: 0, truncated: false, fingerprints: [], generatedAt: '',
    });

    renderHook(() => {
      useDiagnostics(false);
      useAudit({ limit: 10 }, false);
      useQuarantine(false);
    }, { wrapper });
    await flush();
    expect(fetchDiagnostics).not.toHaveBeenCalled();
    expect(fetchAudit).not.toHaveBeenCalled();
    expect(fetchQuarantine).not.toHaveBeenCalled();
  });

});

describe('mutations invalidate what they changed', () => {
  it('invalidates the list, the statistics, the audit trail and every acted-on job', async () => {
    vi.mocked(postAction).mockResolvedValue({ results: [], success: true, message: 'ok' });
    const { result } = renderHook(() => useJobAction(), { wrapper });
    client.setQueryData(['jobs', { scope: 'custom' }], page());
    client.setQueryData(['stats', { scope: 'custom' }], {});
    client.setQueryData(['audit', { limit: 10 }], {});
    client.setQueryData(['job', 'job-1'], job('job-1'));
    client.setQueryData(['job', 'job-2'], job('job-2'));

    await act(async () => {
      await result.current.mutateAsync({ action: 'STOP', jobIds: ['job-1', 'job-2'], reason: 'why' });
    });

    for (const key of [
      ['jobs', { scope: 'custom' }],
      ['stats', { scope: 'custom' }],
      ['audit', { limit: 10 }],
      ['job', 'job-1'],
      ['job', 'job-2'],
    ]) {
      expect(client.getQueryState(key)?.isInvalidated, JSON.stringify(key)).toBe(true);
    }
    expect(postAction).toHaveBeenCalledWith('STOP', ['job-1', 'job-2'], 'why', { requestId: undefined });
  });

  it('invalidates the quarantine list after a redrive', async () => {
    vi.mocked(redrive).mockResolvedValue({
      quarantineId: 'q1', topic: 'com/acme/a', outcome: 'REQUEUED', message: 'ok',
    });
    client.setQueryData(['quarantine'], {});
    const requeue = renderHook(() => useRedrive(), { wrapper });
    await act(async () => {
      await requeue.result.current.mutateAsync({ id: 'q1', reason: 'replay' });
    });
    expect(client.getQueryState(['quarantine'])?.isInvalidated).toBe(true);
  });

  it('runs the dry-run plan through the same action endpoint', async () => {
    vi.mocked(planAction).mockResolvedValue({ action: 'STOP', dryRun: true, items: [], allowed: 0, blocked: 0 });
    const { result } = renderHook(() => useJobPlan(), { wrapper });
    await act(async () => {
      await result.current.mutateAsync({ action: 'STOP', jobIds: ['job-1'] });
    });
    expect(planAction).toHaveBeenCalledWith('STOP', ['job-1']);
  });

 it('invalidates the jobs and audit after a trigger', async () => {
    vi.mocked(triggerJob).mockResolvedValue({
      jobId: 'new-job', topic: 'com/acme/a', replayed: false, message: 'Triggered.',
    });
    client.setQueryData(['jobs', { scope: 'custom' }], page());
    client.setQueryData(['audit', { limit: 10 }], {});
    const trigger = renderHook(() => useTriggerJob(), { wrapper });
    await act(async () => {
      await trigger.result.current.mutateAsync({
        topic: 'com/acme/a', params: { path: '/x' }, removeKeys: [], reason: 'manual', requestId: 'req-1',
      });
    });
    expect(client.getQueryState(['jobs', { scope: 'custom' }])?.isInvalidated).toBe(true);
    expect(client.getQueryState(['audit', { limit: 10 }])?.isInvalidated).toBe(true);
  });
});

describe('useJob polling and pinned-job live state', () => {
  it('polls a non-terminal job on a cadence scaled by auto-refresh, and stops once terminal', async () => {
    vi.useFakeTimers();
    const active = job('job-1', { state: 'ACTIVE', terminal: false });
    vi.mocked(fetchJob).mockResolvedValue(active);
    const { result } = renderHook(() => useJob('job-1', 30), { wrapper });
    await act(async () => { await vi.advanceTimersByTimeAsync(1); });
    expect(result.current.data?.state).toBe('ACTIVE');
    // At a 30 s preference the open detail caps at 10 s instead of a fixed 4 s poll.
    await act(async () => { await vi.advanceTimersByTimeAsync(4_500); });
    expect(vi.mocked(fetchJob).mock.calls.length).toBe(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(6_000); });
    expect(vi.mocked(fetchJob).mock.calls.length).toBeGreaterThanOrEqual(2);

    // Terminal result stops the poll: no further request over another 10 s.
    vi.mocked(fetchJob).mockResolvedValue(job('job-1', { state: 'FAILED', terminal: true }));
    await act(async () => { await vi.advanceTimersByTimeAsync(10_500); });
    const count = vi.mocked(fetchJob).mock.calls.length;
    await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
    expect(vi.mocked(fetchJob).mock.calls.length).toBe(count);
  });

  it('resolves live state per pin, flags a 404 as missing and keeps the snapshot on other errors', async () => {
    vi.mocked(fetchJob).mockImplementation(async (id: string) => {
      if (id === 'pin-active') return job('pin-active', { state: 'ACTIVE', terminal: false });
      if (id === 'pin-gone') {
        throw Object.assign(new Error('No job'), { status: 404 });
      }
      throw new Error('network');
    });
    const pins = [
      { id: 'pin-active', topicLabel: 'Active', state: 'QUEUED' },
      { id: 'pin-gone', topicLabel: 'Gone', state: 'FAILED' },
      { id: 'pin-err', topicLabel: 'Err', state: 'FAILED' },
    ];
    const { result } = renderHook(() => usePinnedJobs(pins, 30), { wrapper });
    await waitFor(() => expect(vi.mocked(fetchJob)).toHaveBeenCalledTimes(3));
    await waitFor(() => expect(result.current[0].liveState).toBe('ACTIVE'));
    expect(result.current[0].missing).toBe(false);
    expect(result.current[1].missing).toBe(true);
    expect(result.current[1].liveState).toBeUndefined();
    // A non-404 error keeps the pin's stored snapshot rather than blanking it.
    await waitFor(() => expect(result.current[2].liveState).toBe('FAILED'));
    expect(result.current[2].missing).toBe(false);
  });

  it('stops polling pinned jobs when the session has expired', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchJob).mockResolvedValue(job('pin-1', { state: 'ACTIVE', terminal: false }));
    const pins = [{ id: 'pin-1', topicLabel: 'One', state: 'ACTIVE' }];
    const { rerender } = renderHook(
      ({ expired }: { expired: boolean }) => usePinnedJobs(pins, 30, expired),
      { wrapper, initialProps: { expired: false } },
    );
    await act(async () => { await vi.advanceTimersByTimeAsync(1); });
    const before = vi.mocked(fetchJob).mock.calls.length;
    expect(before).toBeGreaterThanOrEqual(1);

    rerender({ expired: true });
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    expect(vi.mocked(fetchJob).mock.calls.length).toBe(before);
  });

  it('polls a non-terminal pinned job at max(10 s, auto-refresh)', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchJob).mockResolvedValue(job('pin-1', { state: 'ACTIVE', terminal: false }));
    renderHook(() => usePinnedJobs([{ id: 'pin-1', topicLabel: 'One', state: 'ACTIVE' }], 30), { wrapper });
    await act(async () => { await vi.advanceTimersByTimeAsync(1); });
    const before = vi.mocked(fetchJob).mock.calls.length;

    // With a 30 s auto-refresh the pin follows the same cadence rather than a tight 10 s loop.
    await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
    expect(vi.mocked(fetchJob).mock.calls.length).toBe(before);
    await act(async () => { await vi.advanceTimersByTimeAsync(20_500); });
    expect(vi.mocked(fetchJob).mock.calls.length).toBeGreaterThan(before);
  });

 it('keeps the minimum pinned-job cadence at 20 s to bound scan rate', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchJob).mockResolvedValue(job('pin-1', { state: 'ACTIVE', terminal: false }));
    renderHook(() => usePinnedJobs([{ id: 'pin-1', topicLabel: 'One', state: 'ACTIVE' }], 5), { wrapper });
    await act(async () => { await vi.advanceTimersByTimeAsync(1); });
    const before = vi.mocked(fetchJob).mock.calls.length;
    await act(async () => { await vi.advanceTimersByTimeAsync(19_000); });
    expect(vi.mocked(fetchJob).mock.calls.length).toBe(before);
    await act(async () => { await vi.advanceTimersByTimeAsync(2_000); });
    expect(vi.mocked(fetchJob).mock.calls.length).toBeGreaterThan(before);
  });

  it('does not poll pinned jobs when auto-refresh is off or the tab is hidden', async () => {
    vi.mocked(fetchJob).mockResolvedValue(job('pin-1', { state: 'ACTIVE', terminal: false }));
    const first = renderHook(() => usePinnedJobs([{ id: 'pin-1', topicLabel: 'One', state: 'ACTIVE' }], 0), { wrapper });
    await waitFor(() => expect(vi.mocked(fetchJob)).toHaveBeenCalled());
    expect(first.result.current[0].liveState).toBe('ACTIVE');
    first.unmount();

    const hiddenSpy = vi.spyOn(document, 'hidden', 'get').mockReturnValue(true);
    renderHook(() => usePinnedJobs([{ id: 'pin-1', topicLabel: 'One', state: 'ACTIVE' }], 30), { wrapper });
    await waitFor(() => expect(vi.mocked(fetchJob)).toHaveBeenCalledTimes(2));
    hiddenSpy.mockRestore();
  });
});
