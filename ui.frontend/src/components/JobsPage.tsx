import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AlertTriangle, ArrowUp, FilterX, RefreshCw, X } from 'lucide-react';
import type {
  ActionPlan,
  ActionReason,
  ActionResponse,
  Capabilities,
  Issue,
  Job,
  JobActionName,
  Meta,
  QuarantineRecord,
  ScheduledJob,
  StateFilter,
  Summary,
} from '../api/types';
import { ACTION_LABEL, ACTION_VERB, capabilityAllows, reasonLabel } from '../lib/actions';
import { newRequestId } from '../api/client';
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
import { bucketNow, formatDate, shortId } from '../lib/format';
import { captureTableReturn, returnFocusTarget, type TableReturn } from '../lib/route';
import {
  allViews,
  applyViewFilters,
  findView,
  readSavedViews,
  removeSavedView,
  saveView,
  viewIsActive,
  writeSavedViews,
  type SavedView,
  type ViewDef,
} from '../lib/views';
import {
  attentionJobs,
  computeTriageCounts,
  jobsInTriage,
  recordProgress,
  type ProgressMap,
  type TriageId,
} from '../lib/triage';
import {
  useCancelSchedule,
  useJob,
  useJobAction,
  useJobPlan,
  useJobs,
  useQuarantine,
  useRedrive,
  useScheduled,
  useStats,
} from '../hooks';
import { loadMoreLabel } from '../lib/cursor';
import { canAnimate, MOTION_MS } from '../lib/motion';
import {
  ALL_COLUMN_IDS,
  availableColumns,
  normaliseColumns,
  readColumns,
  readDensity,
  toggleColumn,
  writeColumns,
  writeDensity,
  type ColumnId,
  type Density,
  type SortKey,
} from '../lib/columns';
import { TableSettings } from './TableSettings';
import { TableSkeleton } from './TableSkeleton';
import {
  diffJobStates,
  readAnnounceEnabled,
  shouldAnnounce,
  summarizeChanges,
  writeAnnounceEnabled,
} from '../lib/announce';
import { KpiStrip } from './KpiStrip';
import { TrendChart } from './Charts';
import { FiltersBar } from './Filters';
import { JobTable } from './JobTable';
import { JobDetailPage } from './JobDetailPage';
import { ConfirmDialog } from './ConfirmDialog';
import { EmptyState } from './EmptyState';
import { TriageLane } from './TriageLane';
import { ViewBar } from './ViewBar';

type Action = JobActionName;
type Segment = 'now' | 'scheduled' | 'parked';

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
  view,
  onApplyView,
  /** F3.6: report the loaded rows so the palette can search them without a second query. */
  onJobs,
  /** L5: bump the shell's view cache after a save/delete, so the palette sees it. */
  onViewsChanged,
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
  /** The named view from the route (`?view=`). */
  view: string | null;
  /** Apply a view's filters and its name in one history entry. */
  onApplyView: (filters: Filters, viewId: string | null, options?: { replace?: boolean }) => void;
  onJobs: (jobs: Job[]) => void;
  onViewsChanged: () => void;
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
  const [segment, setSegment] = useState<Segment>('now');
  /**
   * F2.4/F3.2: grouping and the triage refinement are filters, not component state, so they land in
   * the URL and in a saved view. A view that restored the rows but not the grouping was showing a
   * different table than the one that was saved.
   */
  const grouped = filters.group === 'fingerprint';
  const triageFocus = (filters.triage || null) as TriageId | null;
  /** F2.6: the scheduled instant, local datetime-local value. */
  const [at, setAt] = useState('');
  const [pendingSchedule, setPendingSchedule] = useState<ScheduledJob | null>(null);
  const [pendingRedrive, setPendingRedrive] = useState<QuarantineRecord | null>(null);
  /** F3.2: views saved in this browser, keyed by instance id. */
  const [savedViews, setSavedViews] = useState<SavedView[]>([]);
  /** F3.2: last poll's progress observations, for "no progress observed". */
  const [progress, setProgress] = useState<ProgressMap>({});
  /** M9: the reset that forced the banner, dismissed by its timestamp. */
  const [dismissedResetAt, setDismissedResetAt] = useState(0);
  /** M1: the last batch's outcome, kept until dismissed — the selection bar is not the record. */
  const [actionResult, setActionResult] = useState<ActionResult | null>(null);
  /** F3.8: visible columns and row density, both persisted per instance. */
  const [columns, setColumns] = useState<ColumnId[]>(() => readColumns(meta.instanceId));
  const [density, setDensity] = useState<Density>(() => readDensity(meta.instanceId));
  /** F4.6/F4.7: the skeleton is for the *first* load only; it then crossfades out. */
  const loadedOnce = useRef(false);
  const [skeleton, setSkeleton] = useState(true);
  const [skeletonLeaving, setSkeletonLeaving] = useState(false);
  const vendorId = filters.vendor
    || (filters.scope.startsWith('vendor:') ? filters.scope.slice('vendor:'.length) : undefined);
  // One mapping, shared with the saved-view round-trip test, so the request a restored view sends
  // cannot drift from the request the view was saved from.
  const query = useMemo(
    () => jobQueryFor(filters, meta.limits.maxLimit),
    [filters, meta.limits.maxLimit],
  );

  const feed = useJobs(query, autoRefresh);
  const statsQuery = useStats({ scope: query.scope, topics: filters.topics, vendor: vendorId }, autoRefresh);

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
   * `stateCounts` is the same window counted before the state filter; `summary` stays the footer's
   * "showing N matching jobs".
   */
  const chipCounts = data?.stateCounts && data.stateCounts.total > 0 ? data.stateCounts : summary;
  // The flattened pages — every row loaded so far, not just page 0.
  const jobs = feed.jobs;
  const capabilities: Capabilities = data?.capabilities ?? meta.capabilities;
  const history = statsQuery.data?.history ?? [];
  const busy = summary.active + summary.queued;
  // The scroll/focus restore below runs two frames later; it must read the *current*
  // row list, not the one captured when the detail opened.
  jobsRef.current = jobs;

  // F3.2 — views and triage. Counts and refinement are derived from the loaded window only;
  // the lane labels itself that way rather than implying a repository-wide total.
  //
  // M7: one clock per poll (bucketed), and every derivation memoised on it. A fresh `Date.now()`
  // per render made every memo below recompute on any state change — typing a reason in the
  // dialog re-ran four passes over the whole loaded window.
  const seedNow = useRef(Date.now());
  const now = useMemo(() => bucketNow(data?.generatedAt, undefined, seedNow.current), [data?.generatedAt]);
  const views = useMemo(() => allViews(savedViews), [savedViews]);
  const activeView = useMemo(() => findView(view, savedViews), [savedViews, view]);
  const triageCounts = useMemo(() => computeTriageCounts(jobs, progress, now), [jobs, progress, now]);
  const visibleJobs = useMemo(
    () => (triageFocus ? jobsInTriage(triageFocus, jobs, progress, now) : jobs),
    [triageFocus, jobs, progress, now],
  );
  const attentionCount = useMemo(() => attentionJobs(jobs, progress, now).length, [jobs, progress, now]);

  // The saved views belong to this instance and this browser.
  useEffect(() => {
    setSavedViews(readSavedViews(meta.instanceId));
    setColumns(readColumns(meta.instanceId));
    setDensity(readDensity(meta.instanceId));
  }, [meta.instanceId]);

  // F3.8: the Sling column is only offered when the payload actually differs from the bucket.
  const hasSlingState = useMemo(
    () => jobs.some((job) => job.slingState && job.slingState !== job.state),
    [jobs],
  );
  const availableIds = useMemo(() => availableColumns(hasSlingState), [hasSlingState]);
  const visibleColumns = useMemo(() => normaliseColumns(columns, availableIds), [columns, availableIds]);

  /**
   * M10: persist the *preference*, not the render-time projection. Normalising against the
   * currently available columns wrote `sling` out of storage the first time the operator toggled
   * any other column while no row had a differing raw state — a permanent, invisible loss.
   */
  const changeColumn = (id: ColumnId, checked: boolean) => {
    const preference = checked
      ? toggleColumn(columns, id, ALL_COLUMN_IDS)
      : columns.filter((value) => value !== id);
    const next = normaliseColumns(preference, ALL_COLUMN_IDS);
    setColumns(next);
    writeColumns(meta.instanceId, next);
  };

  const changeDensity = (next: Density) => {
    setDensity(next);
    writeDensity(meta.instanceId, next);
  };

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
  const [announceChanges, setAnnounceChanges] = useState(true);
  const lastStates = useRef<Map<string, string> | null>(null);
  const lastAnnounceAt = useRef(0);
  const pendingChanges = useRef<Map<string, { id: string; label: string; from: string; to: string }>>(new Map());
  useEffect(() => {
    setAnnounceChanges(readAnnounceEnabled(meta.instanceId));
  }, [meta.instanceId]);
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

  // One observation per poll: the counts compare *this* window with the previous one. Recording
  // after render is what makes a first sighting of an ACTIVE job not count as "no progress".
  useEffect(() => {
    setProgress((previous) => recordProgress(previous, jobsRef.current, Date.now()));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [data?.generatedAt]);

  // A pristine URL keeps no selection: the console shows the instance's default window (the last
  // 24 hours, every state) and the operator narrows it. It deliberately does not apply a triage
  // preset on arrival — that pre-selected `state=FAILED&range=7d&view=needs-triage` in the address
  // bar and hid everything else before the operator had asked for anything.

  // Changing the window, the view or the refinement is a deliberate move — the old selection no
  // longer describes what is on screen. A poll that merely drops a row does not clear it (F3.5).
  useEffect(() => {
    setSelection(EMPTY_SELECTION);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [filters, view, triageFocus]);

  // A view name in the URL only means something while the list still shows that preset. Editing a
  // filter drops the name (the filters themselves stay exactly as the operator set them), so the
  // address bar never claims a view the table is not showing.
  useEffect(() => {
    if (!view) return;
    const found = findView(view, savedViews);
    if (!found || viewIsActive(found, filters)) return;
    onApplyView(filters, null, { replace: true });
  }, [filters, onApplyView, savedViews, view]);

  const applyView = (next: ViewDef) => {
    // The view's own filters carry its triage refinement and grouping; nothing is reset here.
    onApplyView(applyViewFilters(next, filters), next.id);
  };

  const saveCurrentView = (name: string): string | undefined => {
    const result = saveView(savedViews, name, filters, Date.now());
    if (result.error || !result.view) return result.error ?? 'The view could not be saved.';
    setSavedViews(result.views);
    writeSavedViews(meta.instanceId, result.views);
    onViewsChanged();
    onApplyView(filters, result.view.id, { replace: true });
    notify('success', 'View saved', `“${result.view.name}” is stored in this browser.`);
    return undefined;
  };

  const deleteView = (id: string) => {
    const next = removeSavedView(savedViews, id);
    setSavedViews(next);
    writeSavedViews(meta.instanceId, next);
    onViewsChanged();
    if (view === id) onApplyView(filters, null, { replace: true });
  };

  /**
   * One click on the lane applies the server-side preset, then — when the bucket is finer than
   * that preset (retries exhausted, no progress, queued too long) — refines the loaded rows. The
   * refinement is a client-side view of the same window and is labelled as such above the table.
   */
  const focusTriage = (id: TriageId) => {
    if (triageFocus === id) {
      onFilters({ ...filters, triage: '' });
      return;
    }
    const bucket = triageCounts.find((count) => count.id === id);
    if (!bucket) return;
    // The refinement and the server-side preset land in one update, so the URL never names a
    // refinement over the wrong state set (and a saved view captures both).
    onFilters({
      ...filters,
      triage: id,
      states: filters.states.length > 0 && filters.states.join(',') === bucket.bucket.states.join(',')
        ? filters.states
        : [...bucket.bucket.states],
      order: bucket.bucket.order,
      sort: 'created',
    });
  };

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

  // F3.5 — honest selection. `visibleJobs` is the only thing any request can carry; ids a poll
  // removed stay in the selection and are counted as skipped instead of disappearing.
  const loadedIds = useMemo(() => visibleJobs.map((job) => job.id), [visibleJobs]);
  const selectedIds = selection.mode === 'allMatching' ? loadedIds : selection.ids;
  const selectedSet = useMemo(() => new Set(selectedIds), [selectedIds]);
  const selectedJobs = useMemo(
    () => visibleJobs.filter((job) => selectedSet.has(job.id)),
    [visibleJobs, selectedSet],
  );
  const orphanedIds = useMemo(
    () => (selection.mode === 'explicit' ? selection.ids.filter((id) => !loadedIds.includes(id)) : []),
    [loadedIds, selection],
  );
  // M2: the count "Select all N matching" promises is the count the *current view* matches.
  // With a triage refinement active, the server total describes rows this view can never reach,
  // so the refined loaded window is the only honest denominator.
  const matchingTotal = triageFocus ? visibleJobs.length : feed.available;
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
    void statsQuery.refetch();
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
      refreshing: feed.isFetching || statsQuery.isFetching,
    });
  }, [busy, data?.generatedAt, feed.isFetching, onStatus, statsQuery.isFetching]);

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

  return (
    <>
      {jobId ? (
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
      ) : (
      <main className="ajm-main" id="ajm-main" tabIndex={-1}>
        {/* M6: the target must exist on every segment and in both layouts, so it is the main
            region — not the table, which only exists on the Jobs tab with grouping off. */}
        <a className="ajm-skip-link" href="#ajm-main">Skip to the main content</a>
        <div className="ajm-page-heading">
          <div>
            <h1>Jobs</h1>
            <p>
              Sling jobs on this instance. Stop, retry or requeue work, and open a job for its phases,
              log and properties.
            </p>
          </div>
        </div>

        {/* M5: these navigate between views, not between in-page panels, so they are navigation
            links (aria-current), not a half-implemented tablist. The ARIA tabs pattern would
            promise arrow keys and aria-controls that this markup never provided. */}
        <nav className="ajm-segments" aria-label="Console sections">
          {([
            ['now', 'Jobs'],
            ['scheduled', 'Scheduled'],
            ...(meta.features?.quarantine ? [['parked', 'Parked'] as [Segment, string]] : []),
          ] as Array<[Segment, string]>).map(([key, label]) => (
            <button
              key={key}
              type="button"
              aria-current={segment === key ? 'page' : undefined}
              className={`ajm-segment${segment === key ? ' ajm-segment--active' : ''}`}
              onClick={() => setSegment(key)}
            >
              {label}
              {key === 'scheduled' && scheduledQuery.data?.total ? (
                <span className="ajm-segment__count">{scheduledQuery.data.total}</span>
              ) : null}
              {key === 'parked' && parkedQuery.data?.total ? (
                <span className="ajm-segment__count">{parkedQuery.data.total}</span>
              ) : null}
            </button>
          ))}
        </nav>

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

        <details className="ajm-trends">
          <summary>
            <span>24-hour trends</span>
            <small>Active, queued and failed jobs from the metrics snapshots</small>
          </summary>
          <div className="ajm-trends__grid">
            <TrendChart history={history} metric="active" label="Active" />
            <TrendChart history={history} metric="queued" label="Queued" />
            <TrendChart history={history} metric="failed" label="Failed" />
          </div>
        </details>

        <div className="ajm-workspace">
          <div className="ajm-workspace__main">
            <ViewBar
              views={views}
              activeId={activeView?.id ?? null}
              canSave={Boolean(meta.instanceId)}
              onApply={applyView}
              onSave={saveCurrentView}
              onDelete={deleteView}
            />

            <TriageLane
              counts={triageCounts}
              total={attentionCount}
              loaded={jobs.length}
              available={data?.pagination.available ?? jobs.length}
              active={triageFocus}
              onFocus={focusTriage}
              onClear={() => onFilters({ ...filters, triage: '' })}
            />

            <FiltersBar
              filters={filters}
              onChange={onFilters}
              topics={data?.topics ?? meta.topics}
              vendors={data?.vendors ?? meta.vendors}
              summary={summary}
              capabilities={capabilities}
            />

            {triageFocus ? (
              <p className="ajm-refinement" role="status">
                <strong>
                  Refined to {triageCounts.find((count) => count.id === triageFocus)?.label.toLowerCase()}
                </strong>
                <span>
                  {visibleJobs.length} of {jobs.length} loaded jobs match. The server filter is
                  {' '}
                  {triageCounts
                    .find((count) => count.id === triageFocus)
                    ?.bucket.states.map((state) => state.toLowerCase())
                    .join(' or ')}
                  ; this narrower rule is applied in the browser.
                </span>
                <button type="button" className="ajm-link" onClick={() => onFilters({ ...filters, triage: '' })}>
                  <X size={13} aria-hidden="true" /> Show all
                </button>
              </p>
            ) : null}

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
                    {/* M2: the number is the count this view actually matches, not the server's
                        unrefined total (which a refinement can never reach). */}
                    Select all {matchingTotal} {triageFocus ? 'loaded ' : ''}matching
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

            <div className="ajm-table-tools">
              <label className="ajm-toggle">
                <input
                  type="checkbox"
                  checked={grouped}
                  onChange={(event) => {
                    onFilters({ ...filters, group: event.target.checked ? 'fingerprint' : '' });
                    setSelection(EMPTY_SELECTION);
                  }}
                />
                Group identical failures
              </label>
              <TableSettings
                available={availableIds}
                visible={visibleColumns}
                density={density}
                onColumn={changeColumn}
                onDensity={changeDensity}
              />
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

            {grouped && (data?.issues?.length ?? 0) > 0 ? (
              <div className="ajm-issues" role="table" aria-label="Failure groups">
                <div className="ajm-issues__head" role="row">
                  <span role="columnheader">Issue</span>
                  <span role="columnheader">Jobs</span>
                  <span role="columnheader">First seen</span>
                  <span role="columnheader">Last seen</span>
                  <span role="columnheader" aria-label="Open" />
                </div>
                {(data?.issues ?? []).map((issue: Issue) => (
                  <div key={issue.fingerprint} className="ajm-issues__row" role="row">
                    <div role="cell">
                      <strong>{issue.topicLabel}</strong>
                      <span className="ajm-mono" title={issue.sampleMessage ?? ''}>
                        {issue.sampleMessage || issue.fingerprint}
                      </span>
                    </div>
                    <div role="cell">
                      <span className="ajm-chip ajm-chip--warn">{issue.count}</span>
                      {issue.retained < issue.count ? (
                        <span className="ajm-muted"> {issue.retained} of {issue.count} retained</span>
                      ) : null}
                    </div>
                    <div role="cell">{formatDate(issue.firstSeen)}</div>
                    <div role="cell">{formatDate(issue.lastSeen)}</div>
                    <div role="cell">
                      <button
                        type="button"
                        className="ajm-button ajm-button--ghost"
                        onClick={() => {
                          const sample = jobs.find((job) => job.id === issue.sampleJobId);
                          if (sample) openJob(sample);
                        }}
                      >
                        Open sample
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            ) : (
            <div className="ajm-table-slot" data-skeleton={skeleton ? 'true' : 'false'}>
              {data ? (
                <div className={skeleton ? 'ajm-table-reveal' : undefined}>
                  <JobTable
                    jobs={visibleJobs}
                    capabilities={capabilities}
                    selected={selectedSet}
                    onSelect={toggleSelected}
                    onToggleAll={selectAllVisible}
                    onOpen={openJob}
                    onAction={openAction}
                    available={feed.available}
                    hasMore={feed.hasMore}
                    isLoadingMore={feed.isLoadingMore}
                    onLoadMore={feed.fetchNextPage}
                    sort={filters.sort}
                    order={filters.order}
                    onSort={sortBy}
                    focusJobId={restoreJobId}
                    focusToken={restoreToken}
                    columns={visibleColumns}
                    density={density}
                  />
                </div>
              ) : null}
              {/* First load only: shape-matched rows, covered by the live table as it fades. */}
              {skeleton ? (
                <div className={`ajm-table-skel${skeletonLeaving ? ' ajm-table-skel--leaving' : ''}`} aria-hidden={skeletonLeaving ? 'true' : undefined}>
                  <TableSkeleton columns={visibleColumns} density={density} />
                </div>
              ) : null}
            </div>
            )}

            <div className="ajm-table-footer">
              <span>
                {data
                  ? `${feed.loaded} of ${feed.available} jobs loaded`
                  : 'Loading jobs…'}
                {data?.pagination.truncated ? ' · result window truncated' : ''}
                {feed.pages.length > 1 ? ` · ${feed.pages.length} pages` : ''}
              </span>
              <div className="ajm-table-footer__actions">
                <span className="ajm-muted">Auto-refresh {autoRefresh > 0 ? `every ${autoRefresh}s` : 'off'}</span>
                <label className="ajm-toggle ajm-toggle--inline" title="Announce job state changes politely to a screen reader">
                  <input
                    type="checkbox"
                    checked={announceChanges}
                    onChange={(event) => {
                      setAnnounceChanges(event.target.checked);
                      writeAnnounceEnabled(meta.instanceId, event.target.checked);
                    }}
                  />
                  Announce changes
                </label>
                {feed.hasMore || feed.loaded > 0 ? (
                  <button
                    type="button"
                    className="ajm-button ajm-button--ghost"
                    data-load-more=""
                    disabled={!feed.hasMore || feed.isLoadingMore}
                    onClick={feed.fetchNextPage}
                    aria-describedby="ajm-loaded-count"
                  >
                    {feed.isLoadingMore ? 'Loading…' : loadMoreLabel(meta.limits.maxLimit, feed.available, feed.loaded)}
                  </button>
                ) : null}
                <span id="ajm-loaded-count" className="ajm-sr-only">
                  {feed.loaded} of {feed.available} matching jobs are loaded.
                </span>
              </div>
            </div>
          </div>
        </div>

        {!feed.isLoading && !feed.error && !data?.notice && visibleJobs.length === 0 ? (
          <EmptyState
            title={triageFocus ? 'Nothing in this bucket' : 'No jobs in this window'}
            message={triageFocus
              ? 'No loaded job matches this refinement. Clear it, or widen the time window.'
              : 'Try a wider time window, a different scope, or clear the filters.'}
            action={triageFocus
              ? <button type="button" className="ajm-button ajm-button--secondary" onClick={() => onFilters({ ...filters, triage: '' })}><X size={14} /> Clear refinement</button>
              : <button type="button" className="ajm-button ajm-button--secondary" onClick={() => onFilters({ ...filters, states: [], topics: [], q: '', range: '7d' })}><FilterX size={14} /> Reset filters</button>}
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
      )}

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
