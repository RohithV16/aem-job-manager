import { keepPreviousData, useInfiniteQuery, useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import type { InfiniteData } from '@tanstack/react-query';
import {
  fetchAudit,
  fetchDiagnostics,
  fetchHealth,
  fetchJob,
  fetchJobs,
  fetchMeta,
  fetchQuarantine,
  fetchQueue,
  planAction,
  postAction,
  redrive,
  resolveJobWindow,
  triggerJob,
  withRequestTimeout,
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
    // While a break-glass grant is live the header must not keep claiming writes are on after
    // the grant lapsed, so poll until it is gone. Once the session is gone the shell is on the
    // sign-in screen: polling would only keep firing 401s behind it.
    refetchInterval: (query) => {
      if (sessionExpired) return false;
      return query.state.data?.elevation?.active ? 30_000 : false;
    },
  });
}

/** The edge probe, cached for five minutes because it checks once a minute server-side. */
export function useHealth() {
  return useQuery({
    queryKey: ['health'],
    queryFn: fetchHealth,
    staleTime: 5 * 60_000,
    retry: 0,
  });
}

/**
 * The queue board for the static About page. It is read once per visit (and on a manual
 * reload) rather than polled every 30 s while an operator leaves About open in a tab.
 */
export function useQueue() {
  return useQuery({
    queryKey: ['queue'],
    queryFn: fetchQueue,
    staleTime: 60_000,
    retry: 0,
  });
}

/** Diagnostics are fetched only when an administrator asks for them. */
export function useDiagnostics(enabled: boolean) {
  return useQuery({
    queryKey: ['diagnostics'],
    queryFn: fetchDiagnostics,
    enabled,
    staleTime: 10_000,
    retry: 0,
  });
}

/** Shares the API client's timeout/abort implementation so poll and request timers cannot drift. */
const withPollTimeout = withRequestTimeout;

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
  isPlaceholderData: boolean;
  /** A next page is in flight (the sentinel and the explicit button both use this). */
  isLoadingMore: boolean;
  error?: Error;
  /** True while any held page carries the server's refused-cursor marker. */
  cursorExpired: boolean;
  /** Set when a refused cursor actually forced a reset, and which fetch caused it. */
  cursorReset: CursorReset | null;
  /** Jobs that arrived after the operator opened the list, not yet acknowledged. */
  newSinceStart: number;
  /** Stable for the life of the list: safe as an observer dependency. */
  fetchNextPage: (onSettled?: (succeeded: boolean) => void) => void;
  refetch: () => void;
  /** Drop everything below page 0 (used when the server rejects the cursor). */
  resetPages: () => void;
  /** The "N new since you started" pill was followed: the baseline moves to now. */
  markSeen: () => void;
}

/**
 * The job list.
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

  /** The same guard serves the sentinel and the button, so a same-tick race costs no request. */
  const guard = useRef(createNextPageGuard());
  const [cursorReset, setCursorReset] = useState<CursorReset | null>(null);

  // The page-chain refresh. Honours the operator's chosen cadence even while work is in flight
  // overriding a 30/60 s choice with 5 s contradicted the countdown and inflated scan load.
  const pollRef = useRef<Promise<unknown> | null>(null);
  /** Rotates which deeper page is refreshed, so the cost per tick stays bounded. */
  const pollTick = useRef(0);
  /** Lets a busy/pages change adjust cadence without tearing down the loop or its backoff state. */
  const rescheduleRef = useRef<() => void>(() => undefined);
  useEffect(() => {
    if (autoRefresh <= 0) return undefined;
    const intervalMs = () => autoRefresh * 1000;
    let failures = 0;
    let nextAttempt = 0;
    let timer: number | undefined;
    let stopped = false;
    const lifetime = new AbortController();
    const schedule = (delay: number) => {
      if (stopped) return;
      if (timer !== undefined) window.clearTimeout(timer);
      timer = window.setTimeout(tick, delay);
    };
    const tick = () => {
      timer = undefined;
      if (stopped) return;
      const scheduleNext = () => schedule(intervalMs());
      if (document.hidden || pollRef.current !== null) {
        scheduleNext();
        return;
      }
      if (Date.now() < nextAttempt) {
        scheduleNext();
        return;
      }
      const old = queryClient.getQueryData<InfiniteData<ListResponse, string | undefined>>(queryKey);
      if (!old?.pages.length) {
        scheduleNext();
        return;
      }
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
            if (current?.pageParams !== pageParams) return current;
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
          nextAttempt = Date.now() + Math.min(60_000, 3_000 * 2 ** (failures - 1));
        })
        .finally(() => {
          if (pollRef.current === request) pollRef.current = null;
        });
      pollRef.current = request;
      scheduleNext();
    };
    rescheduleRef.current = () => {
      if (timer !== undefined) schedule(intervalMs());
    };
    schedule(intervalMs());
    return () => {
      stopped = true;
      if (timer !== undefined) window.clearTimeout(timer);
      // An effect teardown (filter change, cadence change, unmount) must abort the in-flight poll
      // instead of leaving it to mutate a query (or React state) after its owner is gone.
      lifetime.abort();
      pollRef.current = null;
      rescheduleRef.current = () => undefined;
    };
    // `params` is a memoised object in the caller; the key already tracks its contents.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [autoRefresh, queryClient, queryKey]);

    // A newly loaded page changes the cadence, not the failure/backoff state or the in-flight request.
  useEffect(() => {
    rescheduleRef.current();
  }, [pages.length]);

  // A next-page fetch that the server refused appended a head-anchored page after pages 1..n.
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

  // "N new since you started": the baseline is page 0 as it looked when the list opened, and the
  // clock is the server's `generatedAt` so browser skew cannot hide or invent new rows.
  const startedAt = useRef(Date.now());
  const seededAt = useRef<string | null>(null);
  const [baseline, setBaseline] = useState<Set<string> | null>(null);
  const [seenAt, setSeenAt] = useState(0);
  const baselineQueryKey = useRef('');
  const headJobs = data?.jobs;
  const queryKeyToken = JSON.stringify(queryKey);
  useEffect(() => {
    if (baselineQueryKey.current === queryKeyToken) return;
    baselineQueryKey.current = queryKeyToken;
    setBaseline(null);
    setSeenAt(0);
    seededAt.current = null;
    startedAt.current = Date.now();
  }, [queryKeyToken]);
  useEffect(() => {
    if (seededAt.current !== null || query.isPlaceholderData) return;
    const generatedAt = data?.pagination.generatedAt;
    if (!generatedAt) return;
    const serverTime = Date.parse(generatedAt);
    if (Number.isNaN(serverTime)) return;
    startedAt.current = serverTime;
    seededAt.current = generatedAt;
  }, [data?.pagination.generatedAt, query.isPlaceholderData]);
  useEffect(() => {
    if (baseline || !headJobs?.length || query.isPlaceholderData) return;
    setBaseline(new Set(headJobs.map((job) => job.id)));
  }, [baseline, headJobs, query.isPlaceholderData]);
  const newSinceStart = useMemo(
    () => jobsNewSinceStart(jobs, baseline, seenAt > 0 ? Math.max(startedAt.current, seenAt) : startedAt.current).length,
    [jobs, baseline, seenAt, data?.pagination.generatedAt],
  );

  // A stable loader. The sentinel effect must never re-run because this render produced a new
  // closure, and the guard must be checked synchronously.
  const nextRef = useRef({ hasNext: false, fetching: false, run: query.fetchNextPage });
  nextRef.current = {
    hasNext: Boolean(query.hasNextPage),
    fetching: Boolean(query.isFetchingNextPage),
    run: query.fetchNextPage,
  };
  const fetchNextPage = useCallback((onSettled?: (succeeded: boolean) => void) => {
    const state = nextRef.current;
    if (!guard.current.fire(state.hasNext && !state.fetching)) {
      onSettled?.(false);
      return;
    }
    // Started inside a resolved promise so a SYNCHRONOUS throw becomes a rejection: the guard is
    // released on every path, and there is no try/catch around a promise whose rejection would
    // otherwise escape.
    void Promise.resolve()
      .then(() => state.run())
      .then(() => true, () => false)
      .then((succeeded) => {
        onSettled?.(succeeded);
        return succeeded;
      })
      .finally(() => guard.current.release());
  }, []);
  const markSeen = useCallback(() => {
    setBaseline(new Set(jobs.map((job) => job.id)));
    const serverTs = data?.pagination.generatedAt ? Date.parse(data.pagination.generatedAt) : Number.NaN;
    setSeenAt(Number.isFinite(serverTs) ? serverTs : Date.now());
  }, [jobs, data?.pagination.generatedAt]);

  return {
    data,
    pages,
    jobs,
    loaded: jobs.length,
    available: data?.pagination.available ?? jobs.length,
    hasMore: query.hasNextPage,
    isLoading: query.isLoading,
    isFetching: query.isFetching,
    isPlaceholderData: query.isPlaceholderData,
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
    markSeen,
  };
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
      // Scale the open detail's cadence with the operator's refresh preference (5–10 s), instead
      // of a fixed 4 s poll that ignored a 30/60 s setting.
      return Math.min(10_000, Math.max(5_000, autoRefresh * 1_000));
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
 * are the same cache entry. Polling uses max(20 s, the operator's auto-refresh cadence) while
 * non-terminal, and stops when the tab is hidden, auto-refresh is off, or the session has expired —
 * so 20 pinned jobs already consume the server's 60/min scan budget and combined polling can
 * exceed it.
 */
export function usePinnedJobs(
  pins: readonly PinEntry[],
  autoRefresh = 0,
  sessionExpired = false,
): PinnedJobView[] {
  const pinInterval = Math.max(20_000, autoRefresh * 1_000);
  const results = useQueries({
    queries: pins.map((pin) => ({
      queryKey: ['job', pin.id],
      queryFn: () => fetchJob(pin.id),
      refetchInterval: (query: { state: { data?: Job } }) => {
        if (sessionExpired || autoRefresh <= 0 || document.hidden) return false;
        const job = query.state.data;
        if (!job || job.terminal) return false;
        return pinInterval;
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
    queryFn: ({ signal }) => fetchAudit(params, signal),
    enabled,
    placeholderData: keepPreviousData,
  });
}

export function useJobAction() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ action, jobIds, reason, requestId }: {
      action: string; jobIds: string[]; reason: string; requestId?: string;
    }) => postAction(action, jobIds, reason, { requestId }),
    onSuccess: (_data, variables) => {
      void queryClient.invalidateQueries({ queryKey: ['jobs'] });
      void queryClient.invalidateQueries({ queryKey: ['stats'] });
      void queryClient.invalidateQueries({ queryKey: ['audit'] });
      variables.jobIds.forEach((id) => { void queryClient.invalidateQueries({ queryKey: ['job', id] }); });
    },
  });
}

/** The dry-run plan for the dialog, evaluated by the server's policy matrix. */
export function useJobPlan() {
  return useMutation({
    mutationFn: ({ action, jobIds }: { action: string; jobIds: string[] }) =>
      planAction(action, jobIds),
  });
}

export function useQuarantine(enabled: boolean) {
  return useQuery({
    queryKey: ['quarantine'],
    queryFn: () => fetchQuarantine(undefined, 200),
    enabled,
  });
}

export function useRedrive() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ id, reason, requestId }: { id: string; reason: string; requestId?: string }) =>
      redrive(id, reason, requestId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['quarantine'] });
      void queryClient.invalidateQueries({ queryKey: ['jobs'] });
      void queryClient.invalidateQueries({ queryKey: ['audit'] });
    },
  });
}
