import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useQueryClient } from '@tanstack/react-query';
import { AlertTriangle, ArrowUp, ChevronLeft, ChevronRight, FilterX, RefreshCw, X } from 'lucide-react';
import type {
  ActionPlan,
  ActionReason,
  ActionResponse,
  BulkStatus,
  Capabilities,
  Job,
  JobActionName,
  JobState,
  Meta,
  QuarantineRecord,
  ScheduledJob,
  StateFilter,
  Summary,
} from '../api/types';
import { ACTION_LABEL, ACTION_VERB, capabilityAllows, reasonLabel } from '../lib/actions';
import { bulkStatus, cancelBulk, newRequestId, startBulk } from '../api/client';
import { bulkPollIsTerminal, isTerminalBulk, mergeBulkStatus } from '../lib/bulk';
import {
  EMPTY_SELECTION,
  SUBMIT_CHUNK,
  announceSelection,
  chunkIds,
  readiness,
  summarizeSelection,
  toggleId,
  type ActionReadiness,
  type SelectionState,
} from '../lib/selection';
import type { Filters } from '../lib/urlState';
import { jobQueryFor } from '../lib/query';
import { formatDate, shortId } from '../lib/format';
import { captureTableReturn, returnFocusTarget, type TableReturn } from '../lib/route';
import {
  useCancelSchedule,
  useJob,
  useJobAction,
  useJobPlan,
  useJobs,
  useQuarantine,
  useRedrive,
  useScheduled,
} from '../hooks';
import { canAnimate, MOTION_MS } from '../lib/motion';
import { type ColumnId, type SortKey } from '../lib/columns';
import { TableSkeleton } from './TableSkeleton';
import { diffJobStates, shouldAnnounce, summarizeChanges } from '../lib/announce';
import { KpiStrip } from './KpiStrip';
import { FiltersBar } from './Filters';
import { JobTable } from './JobTable';
import { JobDetailPage } from './JobDetailPage';
import { JobDetailDialog } from './JobDetailDialog';
import { ProgressBar } from './ProgressBar';
import { ConfirmDialog } from './ConfirmDialog';
import { EmptyState } from './EmptyState';

type Action = JobActionName;
type Segment = 'now' | 'scheduled' | 'parked';

/** The console's fixed column set: what the mockup shows, and what the operator reads first. */
const TABLE_COLUMNS: ColumnId[] = ['select', 'job', 'status', 'topic', 'queue', 'duration', 'progress', 'actions'];


interface PendingAction {
  action: Action;
  jobs: Job[];
  /** Minted once when the dialog opens; a retry with the same id replays, never re-executes. */
  requestId: string;
  /** Selected rows the policy matrix already excluded, so the dialog cannot claim to act on them. */
  notSent: number;
  /** The first reason those rows were excluded, for the post-submit summary. */
  notSentReason?: ActionReason;
}

/** M1: what a submitted batch actually did, kept until the operator dismisses it. */
interface ActionResult {
  action: Action;
  applied: number;
  skipped: number;
  refused: number;
  reason?: ActionReason;
}

/**
 * T10.6: the background recovery the operator confirmed.
 *
 * Snapshotted when the dialog opens, not re-derived from the live list: a poll that lands while the
 * dialog is open must not change the count in the title or the ids that are submitted. The request
 * id is minted here for the same reason — a retry after a timeout has to replay *this* batch, and
 * minting a fresh key in the submit handler made it a second one.
 */
interface BulkRequest {
  action: Action;
  ids: string[];
  requestId: string;
}

/** Outcomes the server reports as applied. CANCELLED_OTHER is a success: the job finished. */
const APPLIED_OUTCOMES = new Set([
  'STOPPED', 'STOP_REQUESTED', 'CANCELLED_OTHER', 'RETRIED', 'REMOVED', 'REQUEUED',
  'ALREADY_REQUEUED', 'SCHEDULED', 'ALREADY_APPLIED',
]);

const emptySummary: Summary = { total: 0, active: 0, queued: 0, succeeded: 0, failed: 0, stopped: 0 };

export function JobsPage({
  meta,
  filters,
  onFilters,
  segment = 'now',
  onCounts = () => {},
  announceChanges = true,
  /** F3.6: report the loaded rows so the palette can search them without a second query. */
  onJobs,
  /** F3.7: the shell's polite live region. */
  onAnnounce,
  jobId,
  onOpenJob,
  onCloseJob,
  autoRefresh,
  refreshSignal,
  onStatus,
  notify,
}: {
  meta: Meta;
  filters: Filters;
  onFilters: (filters: Filters) => void;
  /** The sidebar's selection: the list, the schedules or the parked failures. */
  segment?: Segment;
  /** The sidebar's counts, fed from the same facets the list renders. */
  onCounts?: (counts: { jobs: number; scheduled: number; parked: number }) => void;
  /** Owned by the shell's preferences menu; the list only obeys it. */
  announceChanges?: boolean;
  onJobs: (jobs: Job[]) => void;
  onAnnounce: (message: string) => void;
  /** The open job comes from the route (`?job=`), not from local state. */
  jobId: string | null;
  onOpenJob: (jobId: string) => void;
  onCloseJob: () => void;
  autoRefresh: number;
  refreshSignal: number;
  onStatus: (status: { lastUpdated?: string; busy: number; refreshing: boolean }) => void;
  notify: (tone: 'success' | 'error' | 'info' | 'warning', title: string, detail?: string) => void;
}) {
  /** F2.6: the scheduled instant, local datetime-local value. */
  const [at, setAt] = useState('');
  const [pendingSchedule, setPendingSchedule] = useState<ScheduledJob | null>(null);
  const [pendingRedrive, setPendingRedrive] = useState<QuarantineRecord | null>(null);
  /** M9: the reset that forced the banner, dismissed by its timestamp. */
  const [dismissedResetAt, setDismissedResetAt] = useState(0);
  /** M1: the last batch's outcome, kept until dismissed — the selection bar is not the record. */
  const [actionResult, setActionResult] = useState<ActionResult | null>(null);
  /** The pager: which loaded page is on screen. Previous re-uses a page already held. */
  const [pageIndex, setPageIndex] = useState(0);
  /**
   * How the open job is shown. A row click opens the popup over the list; arriving on a `?job=`
   * link opens the full page, because a link is a request for the page, not for a dialog.
   */
  const [detailMode, setDetailMode] = useState<'popup' | 'page'>(jobId ? 'page' : 'popup');

  /** F4.6/F4.7: the skeleton is for the *first* load only; it then crossfades out. */
  const loadedOnce = useRef(false);
  const [skeleton, setSkeleton] = useState(true);
  const [skeletonLeaving, setSkeletonLeaving] = useState(false);
  const query = useMemo(
    () => jobQueryFor(filters, meta.limits.maxLimit),
    [filters, meta.limits.maxLimit],
  );

  const feed = useJobs(query, autoRefresh);

  // F4.6/F4.7 — the skeleton predicts the layout on the first load and is then removed for the
  // rest of the session. `keepPreviousData` means a poll or a filter change already has rows to
  // show; replacing those with boxes would be a downgrade, not a loading state.
  useEffect(() => {
    if (feed.error) {
      loadedOnce.current = true;
      setSkeleton(false);
      return undefined;
    }
    if (!feed.data) return undefined;
    if (loadedOnce.current) {
      setSkeleton(false);
      return undefined;
    }
    loadedOnce.current = true;
    if (!canAnimate()) {
      setSkeleton(false);
      return undefined;
    }
    // Both layers are mounted for one transition: the rows fade in over the fading skeleton.
    setSkeletonLeaving(true);
    const timer = window.setTimeout(() => {
      setSkeleton(false);
      setSkeletonLeaving(false);
    }, MOTION_MS.rowEnter + 40);
    return () => window.clearTimeout(timer);
  }, [feed.data, feed.error]);
  const scheduledQuery = useScheduled(segment === 'scheduled');
  const parkedQuery = useQuarantine(segment === 'parked' && meta.features?.quarantine === true);
  const cancelScheduleAction = useCancelSchedule();
  const redriveAction = useRedrive();
  /** F3.5: mode + ids. Orphaned ids stay in `ids` so the bar can count them as skipped. */
  const [selection, setSelection] = useState<SelectionState>(EMPTY_SELECTION);
  const [pending, setPending] = useState<PendingAction | null>(null);
  const [reason, setReason] = useState('');
  const [actionError, setActionError] = useState<string | undefined>();
  const action = useJobAction();
  const planMutation = useJobPlan();
  const [plan, setPlan] = useState<ActionPlan | null>(null);
  /**
   * T10.6: the background recovery this tab is watching. The server owns the batch; this holds the
   * last status it reported plus the dialog state that starts one.
   */
  const [bulkBatch, setBulkBatch] = useState<BulkStatus | null>(null);
  const [bulkRequest, setBulkRequest] = useState<BulkRequest | null>(null);
  const [bulkReason, setBulkReason] = useState('');
  const [bulkError, setBulkError] = useState<string | undefined>();
  const [bulkBusy, setBulkBusy] = useState(false);
  /**
   * T10.6: the batch's local clock. It advances on every transition this tab makes (a new batch, a
   * cancel), so a poll that was in flight at that moment can be recognised as older than the state
   * it would overwrite. `bulkInFlight` keeps the 2 s interval from stacking requests when an answer
   * is slower than the tick.
   */
  const bulkEpoch = useRef(0);
  const bulkInFlight = useRef(false);
  const queryClient = useQueryClient();
  const detailQuery = useJob(jobId, autoRefresh);
  /** Where the list was when the open job was entered — consumed on return. */
  const returnRef = useRef<TableReturn | null>(null);
  const wasOpen = useRef(Boolean(jobId));
  const jobsRef = useRef<Job[]>([]);

  const data = feed.data;
  const summary = data?.summary ?? emptySummary;
  /**
   * The KPI chips are facet counts, not the result of the current query: selecting Failed must not
   * blank out Succeeded/Queued, or the strip can no longer be used to navigate between states.
   * `stateCounts` is the same window counted before the state filter.
   */
  const chipCounts = data?.stateCounts && data.stateCounts.total > 0 ? data.stateCounts : summary;
  // The flattened pages — every row loaded so far, not just the page on screen.
  const jobs = feed.jobs;
  const capabilities: Capabilities = data?.capabilities ?? meta.capabilities;
  const busy = summary.active + summary.queued;
  // The rail's counts are these same numbers (plus the other two views), so the sidebar cannot
  // show a total the list disagrees with.
  useEffect(() => {
    onCounts({
      jobs: summary.total,
      scheduled: scheduledQuery.data?.total ?? 0,
      parked: parkedQuery.data?.total ?? 0,
    });
  }, [onCounts, parkedQuery.data?.total, scheduledQuery.data?.total, summary.total]);
  // The scroll/focus restore below runs two frames later; it must read the *current*
  // row list, not the one captured when the detail opened.
  jobsRef.current = jobs;

  /**
   * The pager walks the pages the infinite query already holds. A page that is not loaded yet
   * clamps to the last one, so "Next" shows the current page until the next arrives instead of an
   * empty table.
   */
  const pageSize = Math.max(1, query.limit ?? meta.limits.maxLimit);
  const pageCount = Math.max(1, feed.pages.length);
  const page = Math.min(pageIndex, pageCount - 1);
  const pageJobs = feed.pages[page]?.jobs ?? jobs;
  const matching = data?.pagination.available ?? feed.available ?? jobs.length;
  const firstRow = page * pageSize + 1;
  const lastRow = firstRow + Math.max(0, pageJobs.length - 1);
  const hasNextPage = page < pageCount - 1 || feed.hasMore;

  /** A filter change starts at page 1 again: page 3 of the old window means nothing in the new one. */
  useEffect(() => {
    setPageIndex(0);
  }, [filters]);

  const nextPage = () => {
    if (page < pageCount - 1) {
      setPageIndex(page + 1);
      return;
    }
    if (feed.hasMore && !feed.isLoadingMore) {
      feed.fetchNextPage();
      setPageIndex(page + 1);
    }
  };
  const previousPage = () => setPageIndex(Math.max(0, page - 1));

  /** M7: a stable sort handler, so `memo(JobTable)` is not defeated by an inline arrow. */
  const sortBy = useCallback((key: SortKey) => {
    onFilters({
      ...filters,
      sort: key,
      // The first click sorts a column descending (newest/worst first); the second flips it.
      order: filters.sort === key && filters.order === 'desc' ? 'asc' : 'desc',
    });
  }, [filters, onFilters]);

  // F3.6: hand the loaded rows to the shell so the palette can rank them locally.
  useEffect(() => {
    onJobs(jobs);
  }, [jobs, onJobs]);

  // F3.7 — the change announcer. One diff per poll, at most one announcement every 30 seconds,
  // and nothing at all when the operator has switched it off for this instance.
  //
  // L1: a change seen inside a closed window is queued, not swallowed. The baseline only advances
  // when the batch is actually announced, so nothing can be folded away unseen.
  const lastStates = useRef<Map<string, string> | null>(null);
  const lastAnnounceAt = useRef(0);
  const pendingChanges = useRef<Map<string, { id: string; label: string; from: string; to: string }>>(new Map());
  useEffect(() => {
    const next = new Map(jobs.map((job) => [job.id, job.state]));
    const previous = lastStates.current;
    if (!previous) {
      // Only a window with rows is a baseline. Seeding an empty map on the first (loading)
      // paint made every later row look like an arrival, and `diffJobStates` reports changes
      // only for rows it has already seen — so the announcer never spoke at all.
      if (jobs.length) lastStates.current = next;
      return;
    }
    if (!announceChanges) {
      lastStates.current = next;
      pendingChanges.current.clear();
      return;
    }
    diffJobStates(previous, jobs).forEach((change) => pendingChanges.current.set(change.id, change));
    if (!pendingChanges.current.size) return;
    const stamp = Date.now();
    if (!shouldAnnounce(lastAnnounceAt.current, stamp)) return;
    lastAnnounceAt.current = stamp;
    const batch = [...pendingChanges.current.values()];
    pendingChanges.current.clear();
    lastStates.current = next;
    onAnnounce(summarizeChanges(batch));
  }, [announceChanges, jobs, onAnnounce]);

  // M9: a refused cursor is worded from what actually happened, and a next-page refusal resets
  // the list (the hook does that) instead of leaving pages 1..n under a banner that says otherwise.
  const cursorReset = feed.cursorReset && feed.cursorReset.at > dismissedResetAt ? feed.cursorReset : null;

  // A pristine URL keeps no selection: the console shows the instance's default window (the last
  // 24 hours, every state) and the operator narrows it. It deliberately does not apply a triage
  // preset on arrival — that pre-selected `state=FAILED&range=7d&view=needs-triage` in the address
  // bar and hid everything else before the operator had asked for anything.

  // Changing the window, the scope or the states is a deliberate move — the old selection no
  // longer describes what is on screen. A poll that merely drops a row does not clear it (F3.5).
  useEffect(() => {
    setSelection(EMPTY_SELECTION);
  }, [filters]);

  const toggleState = (state: StateFilter) => {
    onFilters({
      ...filters,
      states: filters.states.includes(state)
        ? filters.states.filter((value) => value !== state)
        : [...filters.states, state],
    });
  };

  /** F3.7: the row that opened the job gets focus back when the list returns. */
  const [restoreJobId, setRestoreJobId] = useState<string | null>(null);
  /**
   * L2: each request carries a token, so reopening the *same* job still triggers the repair.
   * A bare id is a value React can see as unchanged and drop.
   */
  const [restoreToken, setRestoreToken] = useState(0);

  const openJob = useCallback((job: Job) => {
    // A row click is a request for the popup; only a `?job=` link opens the full page.
    setDetailMode('popup');
    // Remember where the list was before the route changes: the offset is restored
    // on the way back and the row is re-focused if it is still on screen.
    const scroll = document.querySelector<HTMLElement>('.ajm-table__scroll');
    const index = jobs.findIndex((candidate) => candidate.id === job.id);
    returnRef.current = captureTableReturn(job.id, index, scroll?.scrollTop ?? 0);
    setRestoreJobId(null);
    onOpenJob(job.id);
  }, [jobs, onOpenJob]);

  // A job opened from a link or from the command palette does not pass through `openJob`,
  // so nothing captured a return target. Capture one here: Back must still land on the row
  // when that row is in the list, and on the table when it is not.
  useEffect(() => {
    if (!jobId || returnRef.current) return;
    const index = jobsRef.current.findIndex((job) => job.id === jobId);
    const scroll = document.querySelector<HTMLElement>('.ajm-table__scroll');
    returnRef.current = captureTableReturn(jobId, Math.max(0, index), scroll?.scrollTop ?? 0);
  }, [jobId]);

  /**
   * F1.5: one requestId and one dry-run per dialog opening. The plan is what the server would
   * actually do, so the dialog shows the blocked rows and their reasons instead of guessing.
   */
  const preparePending = useCallback(
    (next: Action, chosenJobs: Job[], notSent = 0, notSentReason?: ActionReason) => {
      setReason('');
      setActionError(undefined);
      setPlan(null);
      const requestId = newRequestId();
      setPending({ action: next, jobs: chosenJobs, requestId, notSent, notSentReason });
      planMutation.mutate(
        { action: next, jobIds: chosenJobs.map((job) => job.id) },
        { onSuccess: (result) => setPlan(result) },
      );
    },
    [planMutation],
  );

  const openAction = useCallback(
    (job: Job, next: Action) => preparePending(next, [job]),
    [preparePending],
  );

  // F3.5 — honest selection. The rows loaded so far are the only thing any request can carry; ids
  // a poll removed stay in the selection and are counted as skipped instead of disappearing.
  const loadedIds = useMemo(() => jobs.map((job) => job.id), [jobs]);
  const selectedIds = selection.mode === 'allMatching' ? loadedIds : selection.ids;
  const selectedSet = useMemo(() => new Set(selectedIds), [selectedIds]);
  const selectedJobs = useMemo(
    () => jobs.filter((job) => selectedSet.has(job.id)),
    [jobs, selectedSet],
  );
  const orphanedIds = useMemo(
    () => (selection.mode === 'explicit' ? selection.ids.filter((id) => !loadedIds.includes(id)) : []),
    [loadedIds, selection],
  );
  const matchingTotal = feed.available;
  const selectionSummary = summarizeSelection(selection, loadedIds, matchingTotal);
  // Counts and the first blocking reason come from the server's per-job matrix, one call per
  // action, so the bar and the button can never disagree.
  const actionReadiness = useMemo(
    () => Object.fromEntries(
      (['STOP', 'RETRY', 'REQUEUE', 'REMOVE'] as Action[]).map((next) => [
        next,
        readiness(next, selectedJobs, orphanedIds, capabilities),
      ]),
    ) as Record<Action, ActionReadiness>,
    [capabilities, orphanedIds, selectedJobs],
  );

  // The action whose skip list the bar explains: among the actions this session may use, the one
  // with the most to skip — that is the line an operator actually needs to read.
  const skipAction: Action | null =
    (['STOP', 'RETRY', 'REQUEUE', 'REMOVE'] as Action[])
      .filter((next) => capabilityAllows(next, capabilities))
      .sort((a, b) => actionReadiness[b].skipped.length - actionReadiness[a].skipped.length)[0] ?? null;
  const skipInfo = skipAction ? actionReadiness[skipAction] : undefined;

  const toggleSelected = useCallback((id: string, checked: boolean) => {
    setSelection((current) => {
      // Toggling inside "all matching" turns into an explicit list at that moment: the operator is
      // now carving out rows, and the bar must describe exactly those.
      const base = current.mode === 'allMatching' ? loadedIds : current.ids;
      return { mode: 'explicit', ids: toggleId(base, id, checked) };
    });
  }, [loadedIds]);

  const selectAllVisible = useCallback((checked: boolean) => {
    setSelection(checked ? { mode: 'explicit', ids: loadedIds } : EMPTY_SELECTION);
  }, [loadedIds]);

  const openBulk = useCallback((next: Action) => {
    // Only the rows the endpoint would accept: the dialog must never claim to act on a job the
    // policy matrix already blocked. M1: the count that stayed behind rides along, so the result
    // summary can say "N skipped (ineligible)" instead of implying the whole selection ran.
    const info = actionReadiness[next];
    if (!info.eligible.length) return;
    preparePending(next, info.eligible, info.skipped.length, info.firstReason);
  }, [actionReadiness, preparePending]);

  /**
   * T10.6 — the background path.
   *
   * Above `maxBulkActions` the interactive dialog would send several requests from this tab and hold
   * it for the duration. The server-side batch does the same work with the same per-job
   * authorization, returns immediately, and is polled. Offered only when the selection is wider than
   * one request and the caller may retry at all: a button behind a gate the endpoint refuses is the
   * one thing this console does not ship.
   */
  const bulkLimit = Math.max(1, meta.limits.maxBulkActions || 25);
  const recoverIds = actionReadiness.RETRY.eligible.map((job) => job.id);
  const canRecoverInBackground = capabilities.canRetry && recoverIds.length > bulkLimit;
  const bulkRunning = Boolean(
    bulkBatch && (bulkBatch.status === 'QUEUED' || bulkBatch.status === 'RUNNING'),
  );
  const bulkId = bulkBatch?.id ?? null;

  /**
   * T10.6: a finished batch has changed the jobs it retried, so every view of them is stale — the
   * table, the KPI strip's numbers and the audit trail. It used to only toast, leaving the operator
   * to reload by hand to see the recovery they had just watched finish.
   */
  const invalidateAfterBatch = useCallback(() => {
    void queryClient.invalidateQueries({ queryKey: ['jobs'] });
    void queryClient.invalidateQueries({ queryKey: ['stats'] });
    void queryClient.invalidateQueries({ queryKey: ['audit'] });
  }, [queryClient]);

  const settleBatch = useCallback((next: BulkStatus) => {
    if (!isTerminalBulk(next.status)) return;
    notify(next.status === 'FAILED' ? 'error' : 'info',
      `Background recovery ${next.status.toLowerCase()}`,
      next.message ?? `${next.processed} of ${next.total} processed.`);
    invalidateAfterBatch();
  }, [invalidateAfterBatch, notify]);

  useEffect(() => {
    if (!bulkId || !bulkRunning) return undefined;
    let stopped = false;
    const poll = () => {
      // A slow answer must not be overtaken by the next tick: one request in flight at a time.
      if (bulkInFlight.current) return;
      bulkInFlight.current = true;
      const epoch = bulkEpoch.current;
      void bulkStatus(bulkId)
        .then((next) => {
          if (stopped) return;
          setBulkBatch((current) => mergeBulkStatus(current, next, epoch, bulkEpoch.current));
          // An answer that predates a local transition is history: it may not announce an outcome.
          if (bulkEpoch.current === epoch) settleBatch(next);
        })
        .catch((error: unknown) => {
          if (stopped) return;
          // Only a batch the server no longer knows is over. A 5xx or a dropped connection happens
          // while the server keeps working through the chunks, so the tab keeps asking; declaring
          // it FAILED would stop the poll and tell the operator a running recovery had failed.
          if (!bulkPollIsTerminal(error)) return;
          if (bulkEpoch.current !== epoch) return;
          setBulkBatch((current) => (current && current.id === bulkId
            ? { ...current, status: 'FAILED', message: 'The batch is no longer readable.' }
            : current));
          notify('error', 'Background recovery failed', 'The batch is no longer readable.');
          invalidateAfterBatch();
        })
        .finally(() => {
          bulkInFlight.current = false;
        });
    };
    // 2 s: the record is written once per chunk, so a faster poll would only re-read the same row.
    const timer = window.setInterval(poll, 2000);
    return () => {
      stopped = true;
      bulkInFlight.current = false;
      window.clearInterval(timer);
    };
  }, [bulkId, bulkRunning, invalidateAfterBatch, notify, settleBatch]);

  const openBulkRecovery = useCallback(() => {
    const info = actionReadiness.RETRY;
    if (!info.eligible.length) return;
    setBulkReason('');
    setBulkError(undefined);
    // The snapshot the dialog speaks for: these ids, this count, this idempotency key — whatever a
    // poll does to the list underneath it.
    setBulkRequest({
      action: 'RETRY',
      ids: info.eligible.map((job) => job.id),
      requestId: newRequestId(),
    });
  }, [actionReadiness]);

  const submitBulk = () => {
    if (!bulkRequest || bulkBusy) return;
    setBulkBusy(true);
    setBulkError(undefined);
    void startBulk(bulkRequest.action, bulkRequest.ids, bulkReason, bulkRequest.requestId)
      .then((status) => {
        bulkEpoch.current += 1;
        setBulkBatch(status);
        setBulkRequest(null);
        setSelection(EMPTY_SELECTION);
        notify('info', 'Recovery started',
          `${status.total} jobs will be retried in the background, ${bulkLimit} at a time.`);
      })
      .catch((error: Error) => setBulkError(error.message))
      .finally(() => setBulkBusy(false));
  };

  const cancelBatch = () => {
    if (!bulkBatch) return;
    // The local clock moves now: a poll that is already in flight is older than this cancel and may
    // not report the batch as RUNNING after it.
    bulkEpoch.current += 1;
    void cancelBulk(bulkBatch.id)
      .then((result) => {
        const batch = result.batch ?? { ...bulkBatch, status: 'CANCELLED' as const };
        setBulkBatch(batch);
        if (isTerminalBulk(batch.status)) invalidateAfterBatch();
        notify(result.changed ? 'info' : 'warning',
          result.changed ? 'Cancelling the recovery' : 'That batch had already finished',
          result.changed
            ? 'The chunk in flight finishes; the next one will not start.'
            : 'Nothing was cancelled.');
      })
      .catch((error: Error) => notify('error', 'Cancel failed', error.message));
  };

  /**
   * Submit the pending batch. Above `SUBMIT_CHUNK` ids the console sends several requests,
   * sequentially, and aggregates the outcomes — the bar promised a count, so the toast has to
   * report on exactly that many rows however many requests it took.
   */
  const runAction = () => {
    if (!pending) return;
    setActionError(undefined);
    const jobIds = pending.jobs.map((job) => job.id);
    // The server caps a batch at `maxBulkActions`; the console never sends more than that in one
    // request, and never more than its own 100-id ceiling.
    const chunkSize = Math.max(1, Math.min(SUBMIT_CHUNK, meta.limits.maxBulkActions || SUBMIT_CHUNK));
    const chunks = chunkIds(jobIds, chunkSize);
    const base = {
      action: pending.action,
      reason,
      at: pending.action === 'SCHEDULE' ? new Date(at).toISOString() : undefined,
    };

    const finish = (responses: ActionResponse[]) => {
      // M3/M4: categorise from the server's summaries, not from a hand-kept list of strings.
      const applied = responses.reduce((total, response) =>
        total + (response.summary?.applied
          ?? response.results.filter((result) => APPLIED_OUTCOMES.has(result.outcome)).length), 0);
      const skipped = responses.reduce((total, response) =>
        total + (response.summary?.skipped
          ?? response.results.filter((result) => !APPLIED_OUTCOMES.has(result.outcome)
            && !['ERROR', 'NOT_REMOVED'].includes(result.outcome)).length), 0);
      const failed = responses.reduce((total, response) =>
        total + (response.summary?.failed
          ?? response.results.filter((result) => ['ERROR', 'NOT_REMOVED'].includes(result.outcome)).length), 0);
      const results = responses.flatMap((response) => response.results);
      const stopRequested = results.filter((result) => result.outcome === 'STOP_REQUESTED').length;
      // M1: rows the dialog already excluded are skipped too — they were part of the selection the
      // operator made, and the toast must not report on a smaller batch than they asked for.
      const ineligible = pending.notSent;
      const totalSkipped = skipped + ineligible;
      // A non-applied outcome can still carry `OK` (a job that vanished mid-batch). `OK` explains
      // nothing in a "skipped" line, so it is not used as the summary's reason.
      const firstRefused = results.find(
        (result) => !APPLIED_OUTCOMES.has(result.outcome) && result.reason && result.reason !== 'OK',
      )?.reason;
      const parts = [
        `${applied} applied`,
        stopRequested ? `${stopRequested} stop requested` : '',
        totalSkipped ? `${totalSkipped} skipped` : '',
        failed ? `${failed} refused` : '',
      ].filter(Boolean);
      if (chunks.length > 1) parts.push(`${chunks.length} batches`);
      const tone = failed ? 'error' : totalSkipped ? 'warning' : 'success';
      const blockedDetail = results
        .filter((result) => !APPLIED_OUTCOMES.has(result.outcome))
        .map((result) => {
          const reason = result.reason && result.reason !== 'OK' ? result.reason : result.outcome;
          return `${result.jobId}: ${reason}: ${result.message}`;
        })
        .join(' · ');
      notify(tone, parts.join(' · '), blockedDetail || responses[0]?.message);
      // M1: the outcome outlives the selection bar. Clearing a selection is not an acknowledgement
      // of what was submitted, and the bar was the only place that said how many rows were skipped.
      setActionResult({
        action: pending.action,
        applied,
        skipped: totalSkipped,
        refused: failed,
        reason: firstRefused ?? pending.notSentReason,
      });
      if (responses.every((response) => response.replayed)) {
        notify('info', 'Replayed', 'This request was already applied; the stored result was returned and nothing ran again.');
      }
      const auditMissing = results.filter((result) => !result.auditRecorded).length;
      if (auditMissing) {
        notify('warning', 'Audit incomplete', `${auditMissing} action(s) were not recorded; check the audit service user mapping.`);
      }
      setPending(null);
      setPlan(null);
      setAt('');
      setSelection(EMPTY_SELECTION);
      if (pending.action === 'REMOVE' && jobId && jobIds.includes(jobId)) {
        // The job no longer exists: drop it from the route so the URL and the
        // screen agree, instead of leaving a dead `?job=` in the address bar.
        onCloseJob();
      }
    };

    if (chunks.length <= 1) {
      action.mutate(
        {
          ...base,
          jobIds: chunks[0] ?? [],
          // The id minted when the dialog opened: a second click or a retry replays the stored result.
          requestId: pending.requestId,
        },
        {
          onSuccess: (response) => finish([response]),
          onError: (error: Error) => setActionError(error.message),
        },
      );
      return;
    }

    notify('info', 'Submitting in batches', `${jobIds.length} jobs in ${chunks.length} requests of up to ${chunkSize}.`);
    void (async () => {
      const responses: ActionResponse[] = [];
      try {
        for (let index = 0; index < chunks.length; index += 1) {
          // Each batch gets its own requestId suffix so a retry of one batch replays only that batch.
          const response = await action.mutateAsync({
            ...base,
            jobIds: chunks[index],
            requestId: `${pending.requestId}:${index}`,
          });
          responses.push(response);
        }
        finish(responses);
      } catch (error) {
        setActionError(error instanceof Error ? error.message : 'The batch failed.');
      }
    })();
  };

  const refreshAll = () => {
    void feed.refetch();
    if (jobId) void detailQuery.refetch();
  };

  /** Follow the "new since you started" pill: top of the list, and acknowledge the batch. */
  const jumpToNew = () => {
    const scroll = document.querySelector<HTMLElement>('.ajm-table__scroll');
    if (scroll) {
      scroll.scrollTop = 0;
      scroll.dispatchEvent(new Event('scroll'));
    }
    feed.markSeen();
  };

  useEffect(() => {
    if (refreshSignal > 0) {
      refreshAll();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [refreshSignal]);

  useEffect(() => {
    onStatus({
      lastUpdated: data?.generatedAt,
      busy,
      refreshing: feed.isFetching,
    });
  }, [busy, data?.generatedAt, feed.isFetching, onStatus]);

  // A poll that drops rows does not touch the selection: the ids stay, and anything whose row is
  // gone is reported as skipped with its reason (F3.5).

  // Coming back from the detail — Back, or the console's own Back button — the route
  // no longer names a job. Put the list back where it was: same scroll offset, focus on
  // the row that was opened, or on the table when that row is gone.
  useEffect(() => {
    const hadJob = wasOpen.current;
    wasOpen.current = Boolean(jobId);
    if (!hadJob || jobId) return;
    const pendingReturn = returnRef.current;
    returnRef.current = null;
    const scroll = document.querySelector<HTMLElement>('.ajm-table__scroll');
    if (scroll && pendingReturn) {
      scroll.scrollTop = pendingReturn.scrollTop;
      // The virtualizer measures on scroll; a restored offset fires no event of its
      // own in jsdom and not reliably in every browser.
      scroll.dispatchEvent(new Event('scroll'));
    }
    let second = 0;
    const first = window.requestAnimationFrame(() => {
      // Two frames: one for React to mount the table, one for the virtualizer to
      // paint the rows at the restored offset.
      second = window.requestAnimationFrame(() => {
        const target = returnFocusTarget(pendingReturn, jobsRef.current.map((job) => job.id));
        if (target.kind === 'row') {
          // JobTable scrolls the virtualizer to the row and focuses it, so a row that is
          // outside the rendered window still gets focus instead of the page body.
          setRestoreJobId(target.jobId);
          setRestoreToken((value) => value + 1);
          return;
        }
        const table = document.querySelector<HTMLElement>('#ajm-jobs-table');
        if (table) {
          table.tabIndex = -1;
          table.focus({ preventScroll: true });
        }
      });
    });
    return () => {
      window.cancelAnimationFrame(first);
      window.cancelAnimationFrame(second);
    };
  }, [jobId]);

  // A `?job=` link is a request for the page, not for a dialog.
  /** The confirm dialogs render with the detail page too: an action taken from the full
   *  page opens them, and they used to live only in the list branch. */
  const actionDialogs = (
    <>
      <ConfirmDialog
        open={Boolean(pendingSchedule)}
        title={pendingSchedule ? `Cancel schedule for ${pendingSchedule.topicLabel}` : ''}
        description="The scheduled announcement is removed. If it already fired, cancel has no effect on the running job."
        confirmLabel="Cancel schedule"
        tone="danger"
        reason={reason}
        onReason={setReason}
        requireReason={meta.features.requireReason !== false}
        minReasonLength={meta.limits.minReasonLength}
        busy={cancelScheduleAction.isPending}
        onCancel={() => setPendingSchedule(null)}
        onConfirm={() => {
          if (!pendingSchedule) return;
          cancelScheduleAction.mutate({ id: pendingSchedule.id, reason }, {
            onSuccess: (result) => {
              notify(result.cancelled ? 'success' : 'info', result.message);
              setPendingSchedule(null);
            },
            onError: (error: Error) => notify('error', 'Cancel failed', error.message),
          });
        }}
      />

      <ConfirmDialog
        open={Boolean(pendingRedrive)}
        title={pendingRedrive ? `Redrive ${pendingRedrive.topicLabel || pendingRedrive.topic}` : ''}
        description="A new job is created from the stored payload. This repeats the work that failed, and is audited."
        confirmLabel="Redrive"
        reason={reason}
        onReason={setReason}
        requireReason={meta.features.requireReason !== false}
        minReasonLength={meta.limits.minReasonLength}
        busy={redriveAction.isPending}
        onCancel={() => setPendingRedrive(null)}
        onConfirm={() => {
          if (!pendingRedrive) return;
          redriveAction.mutate({ id: pendingRedrive.id, reason }, {
            onSuccess: (result) => {
              notify(result.jobId ? 'success' : 'error', result.message);
              setPendingRedrive(null);
            },
            onError: (error: Error) => notify('error', 'Redrive failed', error.message),
          });
        }}
      />

      <ConfirmDialog
        open={Boolean(bulkRequest)}
        title={`Recover ${bulkRequest?.ids.length ?? 0} jobs in the background`}
        description={`The batch runs on the server in chunks of ${bulkLimit} with a pause between them, and each job is re-authorized exactly as an interactive retry would be. This tab shows the progress until it finishes.`}
        confirmLabel="Recover in background"
        tone="primary"
        reason={bulkReason}
        onReason={setBulkReason}
        requireReason={meta.features.requireReason !== false}
        minReasonLength={meta.limits.minReasonLength}
        busy={bulkBusy}
        error={bulkError}
        onCancel={() => setBulkRequest(null)}
        onConfirm={submitBulk}
      />

      <ConfirmDialog
        open={Boolean(pending)}
        title={pending ? `${labelFor(pending.action)} ${pending.jobs.length} job${pending.jobs.length === 1 ? '' : 's'}` : ''}
        description={pending ? descriptionFor(pending.action, pending.jobs) : ''}
        confirmLabel={pending ? labelFor(pending.action) : 'Confirm'}
        tone={pending?.action === 'STOP' || pending?.action === 'REMOVE' ? 'danger' : 'primary'}
        reason={reason}
        onReason={setReason}
        requireReason={meta.features.requireReason !== false}
        minReasonLength={meta.limits.minReasonLength}
        plan={plan}
        planLoading={planMutation.isPending}
        busy={action.isPending}
        error={actionError}
        at={pending?.action === 'SCHEDULE' ? at : undefined}
        onAt={pending?.action === 'SCHEDULE' ? setAt : undefined}
        minAt={new Date(Date.now() + 60_000).toISOString().slice(0, 16)}
        onCancel={() => { setPending(null); setPlan(null); }}
        onConfirm={runAction}
      />
    </>
  );

  if (jobId && detailMode === 'page') {
    return (
      <>
      <JobDetailPage
        jobId={jobId}
        job={detailQuery.data}
        loading={detailQuery.isLoading}
        busy={detailQuery.isFetching}
        missing={!detailQuery.isLoading && !detailQuery.data}
        error={detailQuery.error?.message}
        capabilities={capabilities}
        onBack={onCloseJob}
        onOpenJob={onOpenJob}
        onAction={openAction}
        onRefresh={() => detailQuery.refetch()}
        onNotify={notify}
      />

      {/* Portalled to the body like the job popup: AEM's transformed layout panel would otherwise
          put these behind it, whatever their z-index (a transformed ancestor is its own stacking
          context). On the body, `.ajm-modal-backdrop` (1100) sits above the popup (1000). */}
      {createPortal(
        <div className="ajm-portal ajm-portal--bare">{actionDialogs}</div>,
        document.body,
      )}
      </>
    );
  }

  return (
    <>
      <main className="ajm-main" id="ajm-main" tabIndex={-1}>

        {feed.error ? (
          <div className="ajm-banner ajm-banner--error" role="alert">
            <AlertTriangle size={16} />
            <div>
              <strong>The jobs query failed.</strong>
              <span>{feed.error.message}</span>
            </div>
            <button type="button" className="ajm-button ajm-button--ghost" onClick={() => feed.refetch()}>
              <RefreshCw size={14} /> Retry
            </button>
          </div>
        ) : null}

        {data?.partial ? (
          <div className="ajm-banner ajm-banner--warning" role="status">
            <AlertTriangle size={16} />
            <div>
              <strong>Some job queries failed.</strong>
              <span>{data.warnings.join(' ')}</span>
            </div>
          </div>
        ) : null}

        {/* M1: truncation is routine, not failure - so it has its own copy and its own banner. */}
        {data?.pagination.truncated && !data.partial ? (
          <div className="ajm-banner ajm-banner--info" role="status">
            <AlertTriangle size={16} />
            <div>
              <strong>The window was capped.</strong>
              <span>{data.warnings[0] ?? 'Narrow the filters to see the rest.'}</span>
            </div>
          </div>
        ) : null}

        {/* Scope honesty: an empty application-jobs scope is a configuration fact, not an empty
            queue. The callout says what to configure and offers the one scope that does work. */}
        {data?.notice ? (
          <div className="ajm-banner ajm-banner--info" role="status" data-scope-notice={data.notice.code}>
            <AlertTriangle size={16} />
            <div>
              <strong>The application-jobs scope is empty.</strong>
              <span>{data.notice.message}</span>
            </div>
            <button
              type="button"
              className="ajm-button ajm-button--ghost"
              data-scope-notice-action="all"
              onClick={() => onFilters({ ...filters, scope: 'all', topics: [] })}
            >
              Show all topics
            </button>
          </div>
        ) : null}

        {/* M9: worded from what actually happened. A poll refusal kept the refreshed head and
            dropped the pages below it; a next-page refusal had the list reset to page one. */}
        {cursorReset ? (
          <div className="ajm-banner ajm-banner--info" role="status" data-cursor-notice={cursorReset.from}>
            <AlertTriangle size={16} />
            <div>
              <strong>The list was reset.</strong>
              <span>
                {cursorReset.from === 'page'
                  ? 'The cursor for the next page had expired, so the list was reset to page one. Load the page again to see the rest.'
                  : 'Filters or the sort order changed while a later page was loading, so the server refused the cursor. The head page was refreshed and the pages below it were dropped; the list is on page one.'}
              </span>
            </div>
            <button type="button" className="ajm-button ajm-button--ghost" onClick={() => setDismissedResetAt(cursorReset.at)}>
              <X size={14} /> Dismiss
            </button>
          </div>
        ) : null}

        {segment === 'now' ? (<>
        <KpiStrip
          summary={chipCounts}
          states={filters.states}
          onToggleState={toggleState}
          onClearStates={() => onFilters({ ...filters, states: [] })}
        />

        <div className="ajm-workspace">
          <div className="ajm-workspace__main">
            <FiltersBar
              filters={filters}
              onChange={onFilters}
              topics={data?.topics ?? meta.topics}
              vendors={data?.vendors ?? meta.vendors}
              capabilities={capabilities}
            />

            {selectionSummary.selected > 0 ? (
              <div className="ajm-bulkbar" role="group" aria-label="Selection actions">
                <strong>{selectionSummary.selected} selected</strong>
                <span className="ajm-bulkbar__summary" data-selection-summary="">
                  {[
                    selectionSummary.orphaned ? `${selectionSummary.orphaned} no longer visible` : '',
                    selectionSummary.notLoaded ? `${selectionSummary.notLoaded} matching not loaded` : '',
                    skipInfo && skipInfo.skipped.length ? `${skipInfo.skipped.length} will be skipped` : '',
                  ].filter(Boolean).join(' · ')}
                </span>

                {selection.mode === 'explicit'
                  && loadedIds.length > 0
                  && selectionSummary.visible === loadedIds.length
                  && matchingTotal > loadedIds.length ? (
                  <button
                    type="button"
                    className="ajm-link"
                    data-select-all-matching=""
                    onClick={() => setSelection({ mode: 'allMatching', ids: [] })}
                  >
                    {/* M2: the number is the count this view actually matches. */}
                    Select all {matchingTotal} matching
                  </button>
                ) : null}

                {(['STOP', 'RETRY', 'REQUEUE', 'REMOVE'] as Action[]).map((next) => {
                  // Second gate: the request-level capability. In read-only mode or for a
                  // viewer the button is not rendered at all; a role that may act but has no
                  // eligible row sees a disabled button with the count and the first reason.
                  if (!capabilityAllows(next, capabilities)) return null;
                  const info = actionReadiness[next];
                  const total = selectedJobs.length + orphanedIds.length;
                  const note = `${info.eligible.length} of ${total} selected can be ${ACTION_VERB[next]}`
                    + (info.skipped.length ? ` · ${info.skipped.length} will be skipped` : '');
                  return (
                    <button
                      key={next}
                      type="button"
                      className={next === 'REMOVE' ? 'ajm-button ajm-button--danger-ghost' : 'ajm-button ajm-button--ghost'}
                      data-bulk-action={next}
                      disabled={info.eligible.length === 0}
                      title={note + (info.firstReason ? ` · ${reasonLabel(info.firstReason)}` : '')}
                      onClick={() => openBulk(next)}
                    >
                      {ACTION_LABEL[next]}
                      <span className="ajm-bulkbar__count">{info.eligible.length} of {total}</span>
                    </button>
                  );
                })}

                {canRecoverInBackground ? (
                  <button
                    type="button"
                    className="ajm-button ajm-button--primary"
                    data-bulk-background=""
                    title={`Retry ${recoverIds.length} jobs on the server in chunks of ${bulkLimit}, with a pause between chunks`}
                    onClick={openBulkRecovery}
                  >
                    Recover in background
                  </button>
                ) : null}

                <button type="button" className="ajm-link" onClick={() => setSelection(EMPTY_SELECTION)}>
                  <X size={13} /> Clear selection
                </button>

                {skipInfo && skipInfo.skipped.length > 0 ? (
                  <details className="ajm-bulkbar__skipped" data-bulk-skipped={skipAction}>
                    <summary>
                      {skipInfo.skipped.length} will be skipped for {skipAction ? ACTION_LABEL[skipAction] : 'this action'}
                      {skipInfo.firstReason ? ` · ${reasonLabel(skipInfo.firstReason)}` : ''}
                    </summary>
                    <ul>
                      {skipInfo.skipped.slice(0, 8).map((item) => (
                        <li key={item.jobId}>
                          <code>{shortId(item.jobId)}</code>
                          {' — '}
                          {item.visible ? reasonLabel(item.reason) : 'no longer visible in the loaded list'}
                        </li>
                      ))}
                      {skipInfo.skipped.length > 8 ? <li>…and {skipInfo.skipped.length - 8} more</li> : null}
                    </ul>
                  </details>
                ) : null}

                {/* Announced once per change, politely: the bar itself is not a live region, so
                    arrowing through rows cannot spam a screen reader with re-counts. */}
                <p className="ajm-sr-only" role="status" aria-live="polite" aria-atomic="true" data-selection-status="">
                  {announceSelection(selectionSummary, skipAction ?? undefined, skipInfo)}
                </p>
              </div>
            ) : null}

            {/* T10.6: the background batch. Its progress outlives the selection: the work is on the
                server, and this strip is the only place in the tab that reports it. */}
            {bulkBatch ? (
              <div className="ajm-bulkbar ajm-bulkbar--progress" role="status" data-bulk-batch={bulkBatch.id}>
                <strong>Recovery {bulkBatch.status.toLowerCase()}</strong>
                <span className="ajm-bulkbar__summary" data-bulk-progress="">
                  {[
                    `${bulkBatch.processed} / ${bulkBatch.total} processed`,
                    bulkBatch.failed ? `${bulkBatch.failed} refused` : '',
                    bulkBatch.skipped ? `${bulkBatch.skipped} skipped` : '',
                    bulkRunning ? 'polling every 2s' : bulkBatch.message ?? '',
                  ].filter(Boolean).join(' · ')}
                </span>
                <ProgressBar
                  step={bulkBatch.processed}
                  steps={bulkBatch.total}
                  state={bulkState(bulkBatch.status)}
                  label="Background recovery progress"
                />
                {bulkRunning ? (
                  <button type="button" className="ajm-button ajm-button--danger-ghost" data-bulk-cancel=""
                    onClick={cancelBatch}>
                    Cancel
                  </button>
                ) : (
                  <button type="button" className="ajm-link" onClick={() => setBulkBatch(null)}>
                    <X size={13} /> Dismiss
                  </button>
                )}
              </div>
            ) : null}

            {/* M1: the outcome of the last batch, kept after the selection bar is gone. The bar
                was the only place that said how many selected rows were ineligible; clearing it
                silently turned "10 applied of 20 selected" into a claim that all 20 ran. */}
            {actionResult ? (
              <div className="ajm-bulkbar ajm-bulkbar--result" role="status" data-action-result={actionResult.action}>
                <strong>{ACTION_LABEL[actionResult.action]} finished</strong>
                <span className="ajm-bulkbar__summary" data-action-result-counts="">
                  {[
                    `${actionResult.applied} applied`,
                    `${actionResult.skipped} skipped`,
                    actionResult.refused ? `${actionResult.refused} refused` : '',
                    actionResult.reason ? reasonLabel(actionResult.reason) : '',
                  ].filter(Boolean).join(' · ')}
                </span>
                <button type="button" className="ajm-link" onClick={() => setActionResult(null)}>
                  <X size={13} /> Dismiss
                </button>
              </div>
            ) : null}

            <div className="ajm-list-head">
              <h2>All jobs <span className="ajm-list-head__count">{matching} matching</span></h2>
            </div>

            {/* F3.3: jobs that arrived after the list opened. The pill jumps to them and
                acknowledges the batch, so it never counts the same arrival twice. */}
            {feed.newSinceStart > 0 ? (
              <div className="ajm-newjobs">
                <button type="button" className="ajm-newjobs__pill" onClick={jumpToNew} data-new-since={feed.newSinceStart}>
                  <ArrowUp size={13} aria-hidden="true" />
                  {feed.newSinceStart} new since you started
                </button>
              </div>
            ) : null}

            <div className="ajm-table-slot" data-skeleton={skeleton ? 'true' : 'false'}>
              {data ? (
                <div className={skeleton ? 'ajm-table-reveal' : undefined}>
                  <JobTable
                    jobs={pageJobs}
                    capabilities={capabilities}
                    selected={selectedSet}
                    onSelect={toggleSelected}
                    onToggleAll={selectAllVisible}
                    onOpen={openJob}
                    onAction={openAction}
                    available={matching}
                    sort={filters.sort}
                    order={filters.order}
                    onSort={sortBy}
                    focusJobId={restoreJobId}
                    focusToken={restoreToken}
                    columns={TABLE_COLUMNS}
                    density="comfortable"
                  />
                </div>
              ) : null}
              {/* First load only: shape-matched rows, covered by the live table as it fades. */}
              {skeleton ? (
                <div className={`ajm-table-skel${skeletonLeaving ? ' ajm-table-skel--leaving' : ''}`} aria-hidden={skeletonLeaving ? 'true' : undefined}>
                  <TableSkeleton columns={TABLE_COLUMNS} density="comfortable" />
                </div>
              ) : null}
            </div>

            <div className="ajm-table-footer">
              <span data-page-range="">
                {data
                  ? pageJobs.length > 0
                    ? `Showing ${firstRow}–${lastRow} of ${matching}`
                    : `Showing 0 of ${matching}`
                  : 'Loading jobs…'}
                {data?.pagination.truncated ? ' · result window truncated' : ''}
              </span>
              <div className="ajm-table-footer__actions">
                <button
                  type="button"
                  className="ajm-button ajm-button--ghost"
                  data-page-previous=""
                  disabled={page === 0}
                  onClick={previousPage}
                >
                  <ChevronLeft size={14} aria-hidden="true" /> Previous
                </button>
                <button
                  type="button"
                  className="ajm-button ajm-button--ghost"
                  data-page-next=""
                  disabled={!hasNextPage || feed.isLoadingMore}
                  onClick={nextPage}
                >
                  {feed.isLoadingMore ? 'Loading…' : 'Next'} <ChevronRight size={14} aria-hidden="true" />
                </button>
              </div>
            </div>
          </div>
        </div>

        {!feed.isLoading && !feed.error && !data?.notice && jobs.length === 0 ? (
          <EmptyState
            title="No jobs in this window"
            message="Try a wider time window, a different scope, or clear the filters."
            action={
              <button type="button" className="ajm-button ajm-button--secondary" onClick={() => onFilters({ ...filters, states: [], topics: [], q: '', range: '7d' })}>
                <FilterX size={14} /> Reset filters
              </button>
            }
          />
        ) : null}
        </>) : segment === 'scheduled' ? (
          <section className="ajm-panel" aria-label="Scheduled jobs">
            <div className="ajm-page-heading">
              <div>
                <h2>Scheduled</h2>
                <p>{scheduledQuery.data?.note ?? 'Jobs Sling will create when their time comes.'}</p>
                {(scheduledQuery.data?.filteredOut ?? 0) > 0 ? (
                  <p className="ajm-hint" data-scheduled-filtered-out={scheduledQuery.data?.filteredOut}>
                    {scheduledQuery.data?.filteredOut} schedule
                    {scheduledQuery.data?.filteredOut === 1 ? ' is' : 's are'} on topics outside this
                    console's scope and not listed here — configure <code>topicPrefixes</code> or a
                    vendor, or view All topics.
                  </p>
                ) : null}
              </div>
              <button type="button" className="ajm-button ajm-button--ghost" onClick={() => scheduledQuery.refetch()}>
                <RefreshCw size={14} /> Refresh
              </button>
            </div>
            {scheduledQuery.error ? (
              <div className="ajm-banner ajm-banner--error" role="alert">{scheduledQuery.error.message}</div>
            ) : null}
            {!scheduledQuery.isLoading && (scheduledQuery.data?.items.length ?? 0) === 0 ? (
              (scheduledQuery.data?.filteredOut ?? 0) > 0 ? (
                // The payload counts schedules this console withholds, so the instance is not empty:
                // "nothing scheduled on this instance" would contradict the number printed above.
                <EmptyState
                  title="Nothing in scope"
                  message="No schedule on a topic this console operates on is waiting. The ones outside its scope are counted above, not listed here."
                />
              ) : (
                <EmptyState title="Nothing scheduled" message="No Sling job is waiting for a future time on this instance." />
              )
            ) : (
              <div className="ajm-table ajm-table--jobs" role="table" aria-label="Scheduled jobs">
                <div className="ajm-table__header" role="row" style={{ gridTemplateColumns: 'minmax(220px, 1fr) 200px 120px 120px' }}>
                  <div role="columnheader">Job</div>
                  <div role="columnheader">Next run</div>
                  <div role="columnheader">State</div>
                  <div role="columnheader" aria-label="Actions" />
                </div>
                {(scheduledQuery.data?.items ?? []).map((item) => (
                  <div key={item.id} className="ajm-table__row ajm-table__row--static" role="row" style={{ gridTemplateColumns: 'minmax(220px, 1fr) 200px 120px 120px' }}>
                    <div role="cell" className="ajm-table__topic">
                      <strong>{item.topicLabel}</strong>
                      <span className="ajm-mono" title={item.topic}>{item.topic}</span>
                    </div>
                    <div role="cell" title={item.nextExecution ?? ''}>{formatDate(item.nextExecution)}</div>
                    <div role="cell">
                      {item.suspended ? <span className="ajm-chip ajm-chip--warn">suspended</span> : <span className="ajm-muted">scheduled, not yet queued</span>}
                    </div>
                    <div role="cell" className="ajm-table__actions">
                      {scheduledQuery.data?.canCancel ? (
                        <button
                          type="button"
                          className="ajm-button ajm-button--ghost"
                          onClick={() => { setReason(''); setPendingSchedule(item); }}
                        >
                          Cancel
                        </button>
                      ) : null}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </section>
        ) : (
          <section className="ajm-panel" aria-label="Parked failures">
            <div className="ajm-page-heading">
              <div>
                <h2>Parked</h2>
                <p>Failures captured before the history entry was removed. Opening one is audited.</p>
                {(parkedQuery.data?.filteredOut ?? 0) > 0 ? (
                  <p className="ajm-hint" data-parked-filtered-out={parkedQuery.data?.filteredOut}>
                    {parkedQuery.data?.filteredOut} captured failure
                    {parkedQuery.data?.filteredOut === 1 ? ' is' : 's are'} on topics outside this
                    console's scope and not listed here.
                  </p>
                ) : null}
              </div>
              <button type="button" className="ajm-button ajm-button--ghost" onClick={() => parkedQuery.refetch()}>
                <RefreshCw size={14} /> Refresh
              </button>
            </div>
            {parkedQuery.error ? (
              <div className="ajm-banner ajm-banner--error" role="alert">{parkedQuery.error.message}</div>
            ) : null}
            {!parkedQuery.isLoading && (parkedQuery.data?.records.length ?? 0) === 0 ? (
              <EmptyState title="Nothing parked" message="No failure has been captured in the retention window." />
            ) : (
              <div className="ajm-table ajm-table--jobs" role="table" aria-label="Parked failures">
                <div className="ajm-table__header" role="row" style={{ gridTemplateColumns: 'minmax(220px, 1fr) 180px 150px 120px' }}>
                  <div role="columnheader">Job</div>
                  <div role="columnheader">Captured</div>
                  <div role="columnheader">Result</div>
                  <div role="columnheader" aria-label="Actions" />
                </div>
                {(parkedQuery.data?.records ?? []).map((record) => (
                  <div key={record.id} className="ajm-table__row ajm-table__row--static" role="row" style={{ gridTemplateColumns: 'minmax(220px, 1fr) 180px 150px 120px' }}>
                    <div role="cell" className="ajm-table__topic">
                      <strong>{record.topicLabel || record.topic}</strong>
                      <span className="ajm-mono" title={record.id}>{shortId(record.jobId)} · {record.fingerprint}</span>
                    </div>
                    <div role="cell" title={record.capturedAt ?? ''}>{formatDate(record.capturedAt)}</div>
                    <div role="cell" title={record.resultMessage ?? ''} className="ajm-muted">
                      {(record.resultMessage ?? '—').slice(0, 80)}
                      {record.propertiesOmitted ? ' · payload truncated' : ''}
                    </div>
                    <div role="cell" className="ajm-table__actions">
                      {record.redriveJobId ? (
                        <span className="ajm-muted">redriven</span>
                      ) : parkedQuery.data?.canRedrive ? (
                        // C1: the server's effective write verdict for this caller. Not
                        // `meta.capabilities.canRequeue`, which ignores read-only mode and is up
                        // to five minutes stale; not `writable` alone, which ignores the role.
                        <button
                          type="button"
                          className="ajm-button ajm-button--ghost"
                          onClick={() => { setReason(''); setPendingRedrive(record); }}
                        >
                          Redrive
                        </button>
                      ) : null}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </section>
        )}
      </main>

      {createPortal(
        <div className="ajm-portal ajm-portal--bare">{actionDialogs}</div>,
        document.body,
      )}

      {/* A row click opens the popup over the list it came from; a `?job=` link renders the page
          above instead, so a shared link still lands on a real page. The popup's "Open full page"
          control hands the same job to that page without touching the route. */}
      {jobId ? (
        <JobDetailDialog onClose={onCloseJob} onOpenFullPage={() => setDetailMode('page')}>
          <JobDetailPage
            jobId={jobId}
            job={detailQuery.data}
            loading={detailQuery.isLoading}
            busy={detailQuery.isFetching}
            missing={!detailQuery.isLoading && !detailQuery.data}
            error={detailQuery.error?.message}
            capabilities={capabilities}
            onBack={onCloseJob}
            onOpenJob={onOpenJob}
            onAction={openAction}
            onRefresh={() => detailQuery.refetch()}
            onNotify={notify}
            embedded
          />
        </JobDetailDialog>
      ) : null}
    </>
  );
}

/** T10.6: a batch status as the progress bar's tone. Never a job state - it is the batch's. */
function bulkState(status: BulkStatus['status']): JobState {
  switch (status) {
    case 'DONE':
      return 'SUCCEEDED';
    case 'FAILED':
      return 'FAILED';
    case 'CANCELLED':
      return 'STOPPED';
    default:
      return 'ACTIVE';
  }
}

function labelFor(action: Action): string {
  switch (action) {
    case 'STOP':
      return 'Stop';
    case 'RETRY':
      return 'Retry';
    case 'REQUEUE':
      return 'Requeue';
    case 'SCHEDULE':
      return 'Schedule';
    default:
      return 'Remove';
  }
}

function descriptionFor(action: Action, jobs: Job[]): string {
  const topic = jobs.length === 1 ? `“${jobs[0].topicLabel}”` : 'the selected jobs';
  switch (action) {
    case 'STOP':
      return `Stop ${topic}? Active work may be interrupted. The action is recorded in the audit trail.`;
    case 'RETRY':
      return `Queue ${topic} for another attempt using the same properties?`;
    case 'REQUEUE':
      return `Create a new job from ${topic} with the same properties?`;
    case 'SCHEDULE':
      return `Schedule ${topic} to run once at a chosen time. It is not queued until it fires.`;
    default:
      return `Remove ${topic} from the job history? This does not undo side effects.`;
  }
}
