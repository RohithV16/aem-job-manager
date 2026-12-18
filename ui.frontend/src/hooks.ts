import { keepPreviousData, useInfiniteQuery, useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import type { InfiniteData } from '@tanstack/react-query';
import {
  cancelSchedule,
  fetchAudit,
  fetchDiagnostics,
  fetchHealth,
  fetchJob,
  fetchJobs,
  fetchMeta,
  fetchQuarantine,
  fetchQueue,
  fetchScheduled,
  fetchStats,
  planAction,
  postAction,
  purgeAudit,
  redrive,
  resolveJobWindow,
  triggerJob,
  REQUEST_TIMEOUT_MS,
  type AuditParams,
  type JobQueryParams,
} from './api/client';
import type { Job, ListResponse } from './api/types';
import type { PinEntry } from './lib/pins';
import {
  anyCursorExpired,
  createNextPageGuard,
  flattenJobPages,
  jobsNewSinceStart,
  nextToken,
  refetchSelectedPages,
} from './lib/cursor';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';

export function useMeta(sessionExpired = false) {
  return useQuery({
    queryKey: ['meta'],
    queryFn: fetchMeta,
    staleTime: 5 * 60_000,
    retry: 0,
    // M6: while a break-glass grant is live the header must not keep claiming writes are on after
    // the grant lapsed, so poll until it is gone. Once the session is gone the shell is on the
    // sign-in screen: polling would only keep firing 401s behind it.
    refetchInterval: (query) => {
      if (sessionExpired) return false;
      return query.state.data?.elevation?.active ? 30_000 : false;
    },
  });
}

/** F1.8: the edge probe, cached for five minutes because it checks once a minute server-side. */
export function useHealth() {
  return useQuery({
    queryKey: ['health'],
    queryFn: fetchHealth,
    staleTime: 5 * 60_000,
    retry: 0,
  });
}

/** F6.4: the queue board, refreshed slower than the server's 10 s cache. */
export function useQueue() {
  return useQuery({
    queryKey: ['queue'],
    queryFn: fetchQueue,
    staleTime: 15_000,
    refetchInterval: () => (document.hidden ? false : 30_000),
    retry: 0,
  });
}

/** F6.5: diagnostics are fetched only when an administrator asks for them. */
export function useDiagnostics(enabled: boolean) {
  return useQuery({
    queryKey: ['diagnostics'],
    queryFn: fetchDiagnostics,
    enabled,
    staleTime: 10_000,
    retry: 0,
  });
}

/** Bound one poll request so a fetch that never settles cannot hold the poll lock forever. */
function withPollTimeout<T>(
  task: (signal: AbortSignal) => Promise<T>,
  parentSignal?: AbortSignal,
): Promise<T> {
  const controller = new AbortController();
  let timer: ReturnType<typeof setTimeout> | undefined;
  let onParentAbort: (() => void) | undefined;
  const aborted = new Promise<never>((_, reject) => {
    onParentAbort = () => {
      controller.abort(parentSignal?.reason);
      const error = new Error('The poll was aborted.');
      error.name = 'AbortError';
      reject(error);
    };
    if (parentSignal?.aborted) {
      onParentAbort();
    } else {
      parentSignal?.addEventListener('abort', onParentAbort, { once: true });
    }
  });
  const timeout = new Promise<never>((_, reject) => {
    timer = setTimeout(() => {
      controller.abort();
      reject(new Error('The poll timed out.'));
    }, REQUEST_TIMEOUT_MS);
  });
  return Promise.race([task(controller.signal), timeout, aborted]).finally(() => {
    if (timer !== undefined) clearTimeout(timer);
    if (parentSignal && onParentAbort) parentSignal.removeEventListener('abort', onParentAbort);
  });
}

export interface CursorReset {
  /** Which fetch the server refused: the head poll, or a page the operator had loaded. */
  from: 'poll' | 'page';
  /** Monotonic-ish identity, so a banner can be dismissed without being re-shown by a render. */
  at: number;
}

export interface JobsFeed {
  /** Page 0 — the freshest server response: summary, capabilities, topics, pagination. */
  data?: ListResponse;
  pages: ListResponse[];
  jobs: ListResponse['jobs'];
  /** Flattened row count across pages (after duplicate ids are dropped). */
  loaded: number;
  available: number;
  hasMore: boolean;
  isLoading: boolean;
  isFetching: boolean;
  /** A next page is in flight (the sentinel and the explicit button both use this). */
  isLoadingMore: boolean;
  error?: Error;
  /** True while any held page carries the server's refused-cursor marker. */
  cursorExpired: boolean;
  /** Set when a refused cursor actually forced a reset, and which fetch caused it (H3/M9). */
  cursorReset: CursorReset | null;
  /** Jobs that arrived after the operator opened the list, not yet acknowledged. */
  newSinceStart: number;
  /** Stable for the life of the list: safe as an observer dependency (H1). */
  fetchNextPage: () => void;
  refetch: () => void;
  /** Drop everything below page 0 (used when the server rejects the cursor). */
  resetPages: () => void;
  /** The "N new since you started" pill was followed: the baseline moves to now. */
  markSeen: () => void;
}

/**
 * The job list (F3.3).
 *
 * Pages are keyset-cursor pages: `getNextPageParam` reads `nextCursorToken` and
 * the integer `nextCursor` is never consulted.
 *
 * Polling refreshes page 0 on every tick and **one** deeper page per tick, round-robin,
 * re-using the cursors the query holds. Refreshing page 0 alone used to leave pages 2..n
 * frozen, but re-walking every page turned a deep scroll into a burst of sequential
 * requests every few seconds. The round-robin keeps the tail converging within
 * {@code pageCount} ticks at two requests per tick. If a held cursor has expired, the
 * list drops back to page 1 and the banner says so ({@link CursorReset}).
 */
export function useJobs(params: JobQueryParams, autoRefresh = 20): JobsFeed {
  const queryClient = useQueryClient();
  const queryKey = useMemo(() => ['jobs', params] as const, [params]);
  const query = useInfiniteQuery({
    queryKey,
    queryFn: ({ pageParam, signal }) => fetchJobs({ ...params, cursor: pageParam }, signal),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (lastPage) => nextToken(lastPage),
    placeholderData: keepPreviousData,
    // Polling is a whole-chain refresh, not an infinite-query refetch: see the effect below.
    refetchInterval: false,
  });

  const pages = query.data?.pages ?? [];
  const data = pages[0];
  const { jobs } = useMemo(() => flattenJobPages(pages), [pages]);
  const headSummary = data?.summary;
  const busy = (headSummary?.active ?? 0) + (headSummary?.queued ?? 0);

  /** H1: the same guard serves the sentinel and the button, so a same-tick race costs no request. */
  const guard = useRef(createNextPageGuard());
  const [cursorReset, setCursorReset] = useState<CursorReset | null>(null);

  // The page-chain refresh. Same cadence policy as before: faster while work is in flight, never
  // in a hidden tab, and a failed poll leaves the visible list exactly as it was.
  const pollRef = useRef<Promise<unknown> | null>(null);
  /** Rotates which deeper page is refreshed, so the cost per tick stays bounded. */
  const pollTick = useRef(0);
  useEffect(() => {
    if (autoRefresh <= 0 || pages.length === 0) return undefined;
    const intervalMs = (busy > 0 ? Math.min(autoRefresh, 5) : autoRefresh) * 1000;
    let failures = 0;
    let nextAttempt = 0;
    const lifetime = new AbortController();
    const tick = async () => {
      if (document.hidden || pollRef.current) return;
      if (Date.now() < nextAttempt) return;
      const old = queryClient.getQueryData<InfiniteData<ListResponse, string | undefined>>(queryKey);
      if (!old?.pages.length) return;
      const pageParams = old.pageParams;
      const pageCount = old.pages.length;
      // Page 0 every tick; one deeper page per tick, wrapping. With N pages open each tick is at
      // most two requests instead of N, and every page is refreshed once every N ticks.
      const indices = [0];
      if (pageCount > 1) {
        indices.push(1 + (pollTick.current % (pageCount - 1)));
      }
      pollTick.current += 1;
      // One window per tick, shared by every page refreshed in it.
      const windowed = resolveJobWindow(params);
      const request = refetchSelectedPages(
        pageParams,
        old.pages,
        (cursor) => withPollTimeout((signal) => fetchJobs({ ...windowed, cursor }, signal), lifetime.signal),
        indices,
      )
        .then((refreshed) => {
          if (lifetime.signal.aborted) return;
          failures = 0;
          nextAttempt = 0;
          let applied = false;
          queryClient.setQueryData<InfiniteData<ListResponse, string | undefined>>(queryKey, (current) => {
            // A newer load (a page, a filter change) replaced the chain while this poll ran: its
            // result is no longer the truth, so it is dropped rather than spliced in.
            if (!current || current.pageParams !== pageParams) return current;
            applied = true;
            return { pages: refreshed.pages, pageParams: refreshed.pageParams };
          });
          if (applied && refreshed.expired) setCursorReset({ from: 'poll', at: Date.now() });
        })
        .catch(() => {
          if (lifetime.signal.aborted) return;
          // A failed poll backs off (3 s, 6 s, 12 s … up to a minute) instead of retrying on the
          // next tick with the same broken connection.
          failures += 1;
          nextAttempt = Date.now() + Math.min(60_000, 3 * 2 ** (failures - 1));
        })
        .finally(() => {
          if (pollRef.current === request) pollRef.current = null;
        });
      pollRef.current = request;
    };
    const timer = window.setInterval(tick, intervalMs);
    return () => {
      window.clearInterval(timer);
      // An effect teardown (filter change, cadence change, unmount) must abort the in-flight poll
      // instead of leaving it to mutate a query (or React state) after its owner is gone.
      lifetime.abort();
      pollRef.current = null;
    };
    // `params` is a memoised object in the caller; the key already tracks its contents.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [autoRefresh, busy, queryClient, queryKey, pages.length]);

  // M9: a next-page fetch that the server refused appended a head-anchored page after pages 1..n.
  // Reset to page 1 so the list matches the banner instead of half-doing it.
  const resetPages = useCallback(() => {
    queryClient.setQueryData<InfiniteData<ListResponse, string | undefined>>(queryKey, (old) =>
      old ? { pages: old.pages.slice(0, 1), pageParams: old.pageParams.slice(0, 1) } : old,
    );
  }, [queryClient, queryKey]);

  const expired = anyCursorExpired(pages);
  useEffect(() => {
    if (!expired) return;
    const last = pages.at(-1);
    const fromPage = pages.length > 1 && last?.pagination.cursorExpired === true;
    if (fromPage) {
      resetPages();
      setCursorReset({ from: 'page', at: Date.now() });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [expired, pages.length, resetPages]);

  // "N new since you started": the baseline is page 0 as it looked when the list opened.
  const startedAt = useRef(Date.now());
  const [baseline, setBaseline] = useState<Set<string> | null>(null);
  const headJobs = data?.jobs;
  useEffect(() => {
    if (baseline || !headJobs?.length) return;
    setBaseline(new Set(headJobs.map((job) => job.id)));
  }, [baseline, headJobs]);
  const [seenAt, setSeenAt] = useState(0);
  const newSinceStart = useMemo(
    () => jobsNewSinceStart(jobs, baseline, seenAt > 0 ? Math.max(startedAt.current, seenAt) : startedAt.current).length,
    [jobs, baseline, seenAt],
  );

  // H1: a stable loader. The sentinel effect must never re-run because this render produced a new
  // closure, and the guard must be checked synchronously.
  const nextRef = useRef({ hasNext: false, fetching: false, run: query.fetchNextPage });
  nextRef.current = {
    hasNext: Boolean(query.hasNextPage),
    fetching: Boolean(query.isFetchingNextPage),
    run: query.fetchNextPage,
  };
  const fetchNextPage = useCallback(() => {
    const state = nextRef.current;
    if (!guard.current.fire(state.hasNext && !state.fetching)) return;
    // Started inside a resolved promise so a SYNCHRONOUS throw becomes a rejection: the guard is
    // released on every path, and there is no try/catch around a promise whose rejection would
    // otherwise escape. The query client surfaces the failure; here it is only swallowed.
    Promise.resolve()
      .then(() => state.run())
      .catch(() => undefined)
      .finally(() => guard.current.release());
  }, []);

  return {
    data,
    pages,
    jobs,
    loaded: jobs.length,
    available: data?.pagination.available ?? jobs.length,
    hasMore: query.hasNextPage,
    isLoading: query.isLoading,
    isFetching: query.isFetching,
    isLoadingMore: query.isFetchingNextPage,
    error: query.error ?? undefined,
    cursorExpired: expired,
    cursorReset,
    newSinceStart,
    fetchNextPage,
    refetch: () => {
      void query.refetch();
    },
    resetPages,
    markSeen: () => {
      setBaseline(new Set(jobs.map((job) => job.id)));
      setSeenAt(Date.now());
    },
  };
}

export function useStats(params: Pick<JobQueryParams, 'scope' | 'topics'>, autoRefresh = 0) {
  return useQuery({
    queryKey: ['stats', params],
    queryFn: () => fetchStats(params),
    placeholderData: keepPreviousData,
    refetchInterval: () => {
      if (autoRefresh <= 0 || document.hidden) return false;
      return autoRefresh * 1_000;
    },
    refetchIntervalInBackground: false,
  });
}

export function useJob(id: string | null, autoRefresh = 0) {
  return useQuery({
    queryKey: ['job', id],
    queryFn: () => fetchJob(id as string),
    enabled: Boolean(id),
    // No keepPreviousData here on purpose: carrying the previous job into the drawer would show
    // another job's actions while the next detail loads.
    refetchInterval: (query) => {
      if (autoRefresh <= 0 || document.hidden) return false;
      const job = query.state.data;
      if (!job || job.terminal) return false;
      return 4_000;
    },
    refetchIntervalInBackground: false,
  });
}

/** One pinned job, resolved live. `missing` means the job settled out of history (404). */
export interface PinnedJobView extends PinEntry {
  liveState?: Job['state'];
  missing: boolean;
}

/**
 * Live state for every pin (#10), sharing the detail query key so a pin and its open detail
 * are the same cache entry. Polling mirrors `useJob` exactly (4s while non-terminal, off when
 * the tab is hidden or auto-refresh is off) — the cap in `lib/pins` bounds the fan-out.
 */
export function usePinnedJobs(pins: readonly PinEntry[], autoRefresh = 0): PinnedJobView[] {
  const results = useQueries({
    queries: pins.map((pin) => ({
      queryKey: ['job', pin.id],
      queryFn: () => fetchJob(pin.id),
      refetchInterval: (query: { state: { data?: Job } }) => {
        if (autoRefresh <= 0 || document.hidden) return false;
        const job = query.state.data;
        if (!job || job.terminal) return false;
        return 4_000;
      },
      refetchIntervalInBackground: false,
    })),
  });
  return pins.map((pin, index) => {
    const result = results[index];
    const job = result?.data;
    const missing = !job && result?.isError === true
      && ((result.error as { status?: number })?.status === 404);
    return {
      ...pin,
      liveState: job?.state ?? (missing ? undefined : (pin.state as Job['state'] | undefined)),
      missing,
    };
  });
}

/** The Trigger dashboard's one write (#13). Invalidates the list so the new job shows up. */
export function useTriggerJob() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (command: Parameters<typeof triggerJob>[0]) => triggerJob(command),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['jobs'] });
      void queryClient.invalidateQueries({ queryKey: ['audit'] });
    },
  });
}

export function useAudit(params: AuditParams, enabled: boolean) {
  return useQuery({
    queryKey: ['audit', params],
    queryFn: () => fetchAudit(params),
    enabled,
    placeholderData: keepPreviousData,
  });
}

export function useJobAction() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ action, jobIds, reason, at, requestId }: {
      action: string; jobIds: string[]; reason: string; at?: string; requestId?: string;
    }) => postAction(action, jobIds, reason, at, { requestId }),
    onSuccess: (_data, variables) => {
      void queryClient.invalidateQueries({ queryKey: ['jobs'] });
      void queryClient.invalidateQueries({ queryKey: ['stats'] });
      void queryClient.invalidateQueries({ queryKey: ['audit'] });
      variables.jobIds.forEach((id) => { void queryClient.invalidateQueries({ queryKey: ['job', id] }); });
    },
  });
}

/** F1.5: the dry-run plan for the dialog, evaluated by the server's policy matrix. */
export function useJobPlan() {
  return useMutation({
    mutationFn: ({ action, jobIds, at }: { action: string; jobIds: string[]; at?: string }) =>
      planAction(action, jobIds, at),
  });
}

export function usePurgeAudit() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => purgeAudit(),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['audit'] });
    },
  });
}

export function useScheduled(enabled: boolean) {
  return useQuery({
    queryKey: ['scheduled'],
    queryFn: fetchScheduled,
    enabled,
    refetchInterval: enabled ? 30_000 : false,
  });
}

export function useCancelSchedule() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ id, topic, reason }: { id?: string; topic?: string; reason: string }) =>
      cancelSchedule(id, topic, reason),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['scheduled'] });
      void queryClient.invalidateQueries({ queryKey: ['audit'] });
    },
  });
}

export function useQuarantine(enabled: boolean) {
  return useQuery({
    queryKey: ['quarantine'],
    queryFn: () => fetchQuarantine(),
    enabled,
  });
}

export function useRedrive() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ id, reason }: { id: string; reason: string }) => redrive(id, reason),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['quarantine'] });
      void queryClient.invalidateQueries({ queryKey: ['jobs'] });
      void queryClient.invalidateQueries({ queryKey: ['audit'] });
    },
  });
}
