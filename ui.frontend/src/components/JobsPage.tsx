import { memo, useCallback, useEffect, useMemo, useReducer, useRef, useState } from 'react';
import type { CSSProperties, ReactNode } from 'react';
import { createPortal } from 'react-dom';
import {
  AlertTriangle, ArrowUp, ChevronDown, ChevronLeft, ChevronRight, ChevronUp, Columns3, Download, FilterX, RefreshCw, X,
} from 'lucide-react';
import type {
  ActionPlan,
  ActionOutcome,
  ActionResponse,
  Capabilities,
  Job,
  JobActionName,
  Meta,
  QuarantineRecord,
  StateFilter,
  Summary,
  Topic,
} from '../api/types';
import { ApiError, downloadCsv, listCsvUrl, newRequestId } from '../api/client';
import { defaultFilters, type Filters } from '../lib/urlState';
import { jobQueryFor } from '../lib/query';
import { formatDate, shortId, stateLabel } from '../lib/format';
import { auditOutcomeLabel } from '../lib/auditVocabulary';
import {
  ACTION_DESCRIPTION,
  ACTION_LABEL,
  ACTION_TONE,
  ACTION_VERB,
} from '../lib/actions';
import { useDismissDetails } from '../lib/useDismissDetails';
import { captureTableReturn, returnFocusTarget, type TableReturn } from '../lib/route';
import {
  useJob,
  useJobAction,
  useJobPlan,
  useJobs,
  useQuarantine,
  useRedrive,
} from '../hooks';
import type { PinEntry } from '../lib/pins';
import { canAnimate, MOTION_MS } from '../lib/motion';
import {
  DENSITIES,
  availableColumns,
  columnDef,
  gridFor,
  moveColumn,
  readColumns,
  readDensity,
  reorderColumn,
  toggleColumn,
  writeColumns,
  writeDensity,
  type ColumnId,
  type Density,
} from '../lib/columns';
import { TableSkeleton } from './TableSkeleton';
import { diffJobStates, shouldAnnounce, summarizeChanges } from '../lib/announce';
import { KpiStrip } from './KpiStrip';
import { FiltersBar } from './Filters';
import { JobTable } from './JobTable';
import { JobDetailPage } from './JobDetailPage';
import { JobDetailDialog } from './JobDetailDialog';
import { ConfirmDialog } from './ConfirmDialog';
import { EmptyState } from './EmptyState';

type Action = JobActionName;
type Segment = 'now' | 'parked';

interface PendingAction {
  action: Action;
  job: Job;
  /** Minted once when the dialog opens; a retry with the same id replays, never re-executes. */
  requestId: string;
}

/** Outcomes the server reports as applied. CANCELLED_OTHER is a success: the job finished. */
const APPLIED_OUTCOMES = new Set([
  'STOPPED', 'STOP_REQUESTED', 'CANCELLED_OTHER', 'RETRIED', 'REMOVED', 'REQUEUED',
  'ALREADY_REQUEUED', 'ALREADY_APPLIED',
]);

type Notify = (tone: 'success' | 'error' | 'info' | 'warning', title: string, detail?: string) => void;

function actionOutcomeTone(refused: boolean, skipped: boolean): 'success' | 'error' | 'warning' {
  if (refused) return 'error';
  if (skipped) return 'warning';
  return 'success';
}

function blockedActionDetail(result: ActionOutcome | undefined, applied: boolean): string {
  if (!result || applied) return '';
  let reason: string | undefined = result.reason;
  // An OK reason is not a reason: say what happened to the job instead of leaking the wire code.
  if (!reason || reason === 'OK') reason = auditOutcomeLabel(result.outcome);
  return `${result.jobId}: ${reason}: ${result.message}`;
}

/** Server messages often start with the action token ("STOP accepted."); speak the UI label. */
function humanizeActionMessage(message: string, action: Action): string {
  if (!message) return message;
  const label = ACTION_LABEL[action];
  return message.replace(new RegExp(`^${action}\\b`), label);
}

function actionResultTitle(
  action: Action,
  outcome: string,
  applied: boolean,
  refused: boolean,
  skipped: boolean,
): string {
  const label = ACTION_LABEL[action];
  if (refused) return `${label} refused`;
  if (skipped) return `${label} skipped`;
  if (outcome === 'STOP_REQUESTED') return 'Stop requested';
  if (applied) return `Job ${ACTION_VERB[action]}`;
  return '';
}

function handleActionSuccess(
  response: ActionResponse,
  context: Readonly<{
    actionJobId: string;
    pendingAction: PendingAction;
    jobId: string | null;
    notify: Notify;
    onCloseJob: () => void;
    onFinish: () => void;
  }>,
) {
  const result = response.results[0];
  const outcome = result?.outcome ?? '';
  const applied = APPLIED_OUTCOMES.has(outcome);
  const refused = ['ERROR', 'NOT_REMOVED'].includes(outcome);
  const skipped = !applied && !refused;
  const tone = actionOutcomeTone(refused, skipped);
  const title = actionResultTitle(context.pendingAction.action, outcome, applied, refused, skipped);
  const blockedDetail = blockedActionDetail(result, applied);
  context.notify(
    tone,
    title || response.message,
    blockedDetail
      || humanizeActionMessage(result?.message ?? '', context.pendingAction.action)
      || response.message,
  );
  if (response.replayed) {
    context.notify(
      'info',
      'Replayed',
      'This request was already applied; the stored result was returned and nothing ran again.',
    );
  }
  if (result && !result.auditRecorded) {
    context.notify(
      'warning',
      'Audit incomplete',
      '1 action was not recorded; check the audit service user mapping.',
    );
  }
  context.onFinish();
  if (context.pendingAction.action === 'REMOVE' && context.jobId === context.actionJobId) {
    context.onCloseJob();
  }
}

function isSessionExpired(error: Error): boolean {
  return ('status' in error && error.status === 401)
    || ('code' in error && error.code === 'SESSION_EXPIRED');
}

function jobsPageRange(data: boolean, pageJobs: number, firstRow: number, lastRow: number, matching: number): string {
  if (!data) return 'Loading jobs…';
  if (pageJobs > 0) return `Showing ${firstRow}–${lastRow} of ${matching}`;
  return `Showing 0 of ${matching}`;
}

function JobsHeading({ loaded, matching, filters, topics }: Readonly<{
  loaded: boolean;
  matching: number;
  filters: Filters;
  topics: Topic[];
}>) {
  const scope = loaded ? headingClauses(filters, topics).join(' · ') : '';
  return (
    <h2 data-list-heading="">
      {loaded ? countLabel(matching, filters.states) : 'Jobs'}
      {scope ? <> <span className="ajm-list-head__count">· {scope}</span></> : null}
    </h2>
  );
}

function FeedStatus({ error, onRetry }: Readonly<{ error?: Error; onRetry: () => void }>) {
  if (!error) return null;
  if (isSessionExpired(error)) {
    return (
      <div className="ajm-banner ajm-banner--error" data-session-expired="">
        <div className="ajm-banner__body" role="alert">
          <AlertTriangle size={16} aria-hidden="true" />
          <div>
            <strong>Your session expired.</strong>
            <span>Reload the page to sign in again. The open job stays in the address bar.</span>
          </div>
        </div>
        <button type="button" className="ajm-button ajm-button--ghost" onClick={() => window.location.reload()}>
          <RefreshCw size={14} aria-hidden="true" /> Reload
        </button>
      </div>
    );
  }
  return (
    <div className="ajm-banner ajm-banner--error">
      <div className="ajm-banner__body" role="alert">
        <AlertTriangle size={16} aria-hidden="true" />
        <div>
          <strong>The jobs query failed.</strong>
          <span>{error.message}</span>
        </div>
      </div>
      <button type="button" className="ajm-button ajm-button--ghost" onClick={onRetry}>
        <RefreshCw size={14} aria-hidden="true" /> Retry
      </button>
    </div>
  );
}

function JobsStatus({
  partial,
  warnings,
  truncated,
  scopeNotice,
  cursorReset,
  onShowAll,
  onDismissCursor,
}: Readonly<{
  partial: boolean;
  warnings: readonly string[];
  truncated: boolean;
  scopeNotice: { code: string; message: string } | null | undefined;
  cursorReset: { at: number; from: 'page' | 'poll' } | null;
  onShowAll: () => void;
  onDismissCursor: (at: number) => void;
}>) {
  return (
    <>
      {partial ? (
        <output className="ajm-banner ajm-banner--warning" aria-live="polite">
          <AlertTriangle size={16} />
          <div>
            <strong>Some job queries failed.</strong>
            <span>{warnings.join(' ')}</span>
          </div>
        </output>
      ) : null}
      {truncated ? (
        <output className="ajm-banner ajm-banner--info" aria-live="polite">
          <AlertTriangle size={16} />
          <div>
            <strong>The window was capped.</strong>
            <span>{warnings[0] ?? 'Narrow the filters to see the rest.'}</span>
          </div>
        </output>
      ) : null}
      {scopeNotice ? (
        <div className="ajm-banner ajm-banner--info" data-scope-notice={scopeNotice.code}>
          <output className="ajm-banner__body" aria-live="polite">
            <AlertTriangle size={16} aria-hidden="true" />
            <div>
              <strong>The application-jobs scope is empty.</strong>
              <span>{scopeNotice.message}</span>
            </div>
          </output>
          <button type="button" className="ajm-button ajm-button--ghost" data-scope-notice-action="all" onClick={onShowAll}>
            Show all topics
          </button>
        </div>
      ) : null}
      {cursorReset ? (
        <div className="ajm-banner ajm-banner--info" data-cursor-notice={cursorReset.from}>
          <output className="ajm-banner__body" aria-live="polite">
            <AlertTriangle size={16} aria-hidden="true" />
            <div>
              <strong>The list was reset.</strong>
              <span>
                {cursorReset.from === 'page'
                  ? 'The cursor for the next page had expired, so the list was reset to page one. Load the page again to see the rest.'
                  : 'Filters or the sort order changed while a later page was loading, so the server refused the cursor. The head page was refreshed and the pages below it were dropped; the list is on page one.'}
              </span>
            </div>
          </output>
          <button type="button" className="ajm-button ajm-button--ghost" onClick={() => onDismissCursor(cursorReset.at)}>
            <X size={14} aria-hidden="true" /> Dismiss
          </button>
        </div>
      ) : null}
    </>
  );
}

/**
 * How long the re-settle fade lasts. One transition token — the same 160 ms `--ajm-t-base`
 * names in the stylesheet — so the JS timer and the CSS animation end together and the flag is
 * not left set (which would leave the group mid-fade until the next change).
 */
const SETTLE_MS = MOTION_MS.rowEnter;

const emptySummary: Summary = { total: 0, active: 0, queued: 0, succeeded: 0, failed: 0, stopped: 0 };

function TableSettings({
  columns,
  orderedChoices,
  density,
  onChooseColumn,
  onMoveColumn,
  onChooseDensity,
}: Readonly<{
  columns: ColumnId[];
  orderedChoices: readonly ColumnId[];
  density: Density;
  onChooseColumn: (id: ColumnId) => void;
  onMoveColumn: (id: ColumnId, direction: -1 | 1) => void;
  onChooseDensity: (density: Density) => void;
}>) {
  const ref = useRef<HTMLDetailsElement>(null);
  useDismissDetails(ref);
  return (
    <details className="ajm-tablesettings" ref={ref}>
      <summary>
        <Columns3 size={13} aria-hidden="true" />
        Columns &amp; density
        <ChevronDown size={14} className="ajm-chevron" aria-hidden="true" />
      </summary>
      <div className="ajm-tablesettings__panel">
        <fieldset>
          <legend>Columns</legend>
          {orderedChoices.map((id) => {
            const definition = columnDef(id);
            if (!definition) return null;
            const visible = columns.includes(id);
            const position = columns.indexOf(id);
            return (
              <div key={id} className="ajm-tablesettings__row">
                <label className="ajm-tablesettings__option">
                  <input type="checkbox" checked={visible} disabled={definition.required} onChange={() => onChooseColumn(id)} />
                  {definition.label}
                </label>
                {visible && id !== 'actions' ? (
                  <span className="ajm-tablesettings__move">
                    <button type="button" onClick={() => onMoveColumn(id, -1)} disabled={position <= 0} aria-label={`Move ${definition.label} up`} title={`Move ${definition.label} up`}>
                      <ChevronUp size={12} aria-hidden="true" />
                    </button>
                    <button type="button" onClick={() => onMoveColumn(id, 1)} disabled={position >= columns.length - 2} aria-label={`Move ${definition.label} down`} title={`Move ${definition.label} down`}>
                      <ChevronDown size={12} aria-hidden="true" />
                    </button>
                  </span>
                ) : null}
              </div>
            );
          })}
        </fieldset>
        <fieldset>
          <legend>Density</legend>
          {DENSITIES.map((option) => (
            <label key={option} className="ajm-tablesettings__option">
              <input type="radio" name="ajm-density" checked={density === option} onChange={() => onChooseDensity(option)} />
              {option === 'compact' ? 'Compact' : 'Comfortable'}
            </label>
          ))}
        </fieldset>
      </div>
    </details>
  );
}

function JobsTableRegion({
  data,
  empty,
  skeleton,
  skeletonLeaving,
  settling,
  columns,
  density,
  emptyList,
  table,
}: Readonly<{
  data: boolean;
  empty: boolean;
  skeleton: boolean;
  skeletonLeaving: boolean;
  settling: boolean;
  columns: ColumnId[];
  density: Density;
  emptyList: ReactNode;
  table: ReactNode;
}>) {
  return (
    <div className="ajm-table-slot" data-skeleton={skeleton ? 'true' : 'false'} data-empty={empty ? 'true' : 'false'} data-settle={settling ? 'true' : 'false'}>
      {data ? (
        <div className={skeleton ? 'ajm-table-reveal' : undefined}>
          {empty ? emptyList : table}
        </div>
      ) : null}
      {skeleton ? (
        <div className={`ajm-table-skel${skeletonLeaving ? ' ajm-table-skel--leaving' : ''}`} aria-hidden={skeletonLeaving ? 'true' : undefined}>
          <TableSkeleton columns={columns} density={density} />
        </div>
      ) : null}
    </div>
  );
}

function JobsTableFooter({
  text,
  truncated,
  page,
  hasNext,
  loadingMore,
  onPrevious,
  onNext,
}: Readonly<{
  text: string;
  truncated: boolean;
  page: number;
  hasNext: boolean;
  loadingMore: boolean;
  onPrevious: () => void;
  onNext: () => void;
}>) {
  return (
    <div className="ajm-table-footer">
      <span data-page-range="">
        {text}
        {truncated ? ' · result window truncated' : ''}
      </span>
      <div className="ajm-table-footer__actions">
        <button type="button" className="ajm-button ajm-button--ghost" data-page-previous="" disabled={page === 0} onClick={onPrevious}>
          <ChevronLeft size={14} aria-hidden="true" /> Previous
        </button>
        <button type="button" className="ajm-button ajm-button--ghost" data-page-next="" disabled={!hasNext || loadingMore} onClick={onNext}>
          {loadingMore ? 'Loading…' : 'Next'} <ChevronRight size={14} aria-hidden="true" />
        </button>
      </div>
    </div>
  );
}

function ParkedFailures({
  data,
  loading,
  error,
  onRefresh,
  onRedrive,
}: Readonly<{
  data: {
    records: readonly QuarantineRecord[];
    total?: number;
    truncated?: boolean;
    filteredOut?: number;
    canRedrive?: boolean;
  } | undefined;
  loading: boolean;
  error: { message: string } | null;
  onRefresh: () => void;
  onRedrive: (record: QuarantineRecord) => void;
}>) {
  // bound rendered <tr>/<div role="row"> count even though the API returns up to 200 records.
  const PARKED_PAGE_SIZE = 25;
  const [page, setPage] = useState(0);
  const records = data?.records ?? [];
  const pageCount = Math.max(1, Math.ceil(records.length / PARKED_PAGE_SIZE));
  const current = Math.min(page, pageCount - 1);
  const visible = records.slice(current * PARKED_PAGE_SIZE, (current + 1) * PARKED_PAGE_SIZE);
  return (
    <section className="ajm-panel" aria-label="Parked failures">
      <div className="ajm-page-heading">
        <div>
          <h2>Parked failures</h2>
          <p>Failures captured before the history entry was removed. Opening one is audited.</p>
          {(data?.filteredOut ?? 0) > 0 ? (
            <p className="ajm-hint" data-parked-filtered-out={data?.filteredOut}>
              {data?.filteredOut} captured failure
              {data?.filteredOut === 1 ? ' is' : 's are'} on topics outside this console's scope and not listed here.
            </p>
          ) : null}
          {(data?.truncated || (data?.total ?? 0) > (data?.records.length ?? 0)) ? (
            <p className="ajm-hint" data-parked-truncated="true">
              Showing {data?.records.length ?? 0} of {data?.total ?? data?.records.length ?? 0}{' '}
              captured failures; the list is capped at 200 records.
            </p>
          ) : null}
        </div>
        <button type="button" className="ajm-button ajm-button--ghost" onClick={onRefresh}>
          <RefreshCw size={14} /> Refresh
        </button>
      </div>
      {error ? (
        <div className="ajm-banner ajm-banner--error" role="alert">
          <AlertTriangle size={16} aria-hidden="true" />
          <div>
            <strong>Could not load parked failures.</strong>
            <span>{error.message}</span>
          </div>
        </div>
      ) : null}
      {!loading && (data?.records.length ?? 0) === 0 ? (
        <EmptyState title="No parked failures" message="No failure has been captured in the retention window." />
      ) : (
        <div className="ajm-table ajm-table--jobs ajm-table--parked" role="table" aria-label="Parked failures">
          <div className="ajm-table__header" role="row">
            <div role="columnheader">Job</div>
            <div role="columnheader">Captured</div>
            <div role="columnheader">Result</div>
            <div role="columnheader" aria-label="Actions" />
          </div>
          {visible.map((record) => {
            let redriveContent: ReactNode = null;
            if (record.redriveJobId) {
              redriveContent = <span className="ajm-muted">redriven</span>;
            } else if (data?.canRedrive) {
              redriveContent = (
                <button type="button" className="ajm-button ajm-button--ghost" onClick={() => onRedrive(record)}>
                  Redrive
                </button>
              );
            }
            return (
              <div key={record.id} className="ajm-table__row ajm-table__row--static" role="row">
                <div role="cell" className="ajm-table__topic">
                  <strong>{record.topicLabel || record.topic}</strong>
                  <span className="ajm-mono" title={record.id}>{shortId(record.jobId)} · {record.fingerprint}</span>
                </div>
                <div role="cell" title={record.capturedAt ?? ''}>{formatDate(record.capturedAt)}</div>
                <div role="cell" title={record.resultMessage ?? ''} className="ajm-muted">
                  {(record.resultMessage ?? '—').slice(0, 80)}
                  {record.propertiesOmitted ? ' · payload truncated' : ''}
                </div>
                <div role="cell" className="ajm-table__actions">{redriveContent}</div>
              </div>
            );
          })}
        </div>
      )}
      {pageCount > 1 ? (
        <div className="ajm-table-footer" data-parked-page={current + 1}>
          <span>{current * PARKED_PAGE_SIZE + 1}–{current * PARKED_PAGE_SIZE + visible.length} of {records.length}</span>
          <div className="ajm-table-footer__actions">
            <button
              type="button"
              className="ajm-button ajm-button--ghost"
              disabled={current === 0}
              onClick={() => setPage(Math.max(0, current - 1))}
            >
              Previous
            </button>
            <button
              type="button"
              className="ajm-button ajm-button--ghost"
              disabled={current >= pageCount - 1}
              onClick={() => setPage(Math.min(pageCount - 1, current + 1))}
            >
              Next
            </button>
          </div>
        </div>
      ) : null}
    </section>
  );
}

function NewJobsPill({ count, onJump }: Readonly<{ count: number; onJump: () => void }>) {
  if (count <= 0) return null;
  return (
    <div className="ajm-newjobs">
      <button type="button" className="ajm-newjobs__pill" onClick={onJump} data-new-since={count}>
        <ArrowUp size={13} aria-hidden="true" />
        {count} new since you started
      </button>
    </div>
  );
}

interface PendingRedrive {
  record: QuarantineRecord;
  requestId: string;
}

function JobsActionDialogs({
  meta,
  pendingRedrive,
  reason,
  onReason,
  redriveBusy,
  onCancelRedrive,
  onConfirmRedrive,
  pending,
  plan,
  planLoading,
  actionBusy,
  actionError,
  planError,
  onCancelAction,
  onConfirmAction,
  exportWarn,
  available,
  onCancelExport,
  onConfirmExport,
}: Readonly<{
  meta: Meta;
  pendingRedrive: PendingRedrive | null;
  reason: string;
  onReason: (reason: string) => void;
  redriveBusy: boolean;
  onCancelRedrive: () => void;
  onConfirmRedrive: () => void;
  pending: PendingAction | null;
  plan: ActionPlan | null;
  planLoading: boolean;
  actionBusy: boolean;
  actionError: string | undefined;
  planError: string | undefined;
  onCancelAction: () => void;
  onConfirmAction: () => void;
  exportWarn: boolean;
  available: number;
  onCancelExport: () => void;
  onConfirmExport: () => void;
}>) {
  return (
    <>
      <ConfirmDialog
        open={Boolean(pendingRedrive)}
        title={pendingRedrive ? `Redrive ${pendingRedrive.record.topicLabel || pendingRedrive.record.topic}` : ''}
        description="A new job is created from the stored payload. This repeats the work that failed, and is audited."
        confirmLabel="Redrive"
        reason={reason}
        onReason={onReason}
        requireReason={meta.features.requireReason !== false}
        minReasonLength={meta.limits.minReasonLength}
        busy={redriveBusy}
        onCancel={onCancelRedrive}
        onConfirm={onConfirmRedrive}
      />
      <ConfirmDialog
        open={Boolean(pending)}
        title={pending ? `${ACTION_LABEL[pending.action]} job` : ''}
        subject={pending?.job}
        description={pending ? ACTION_DESCRIPTION[pending.action](pending.job.topicLabel || pending.job.topic) : ''}
        confirmLabel={pending ? ACTION_LABEL[pending.action] : 'Confirm'}
        tone={pending ? ACTION_TONE[pending.action] : 'primary'}
        reason={reason}
        onReason={onReason}
        requireReason={meta.features.requireReason !== false}
        minReasonLength={meta.limits.minReasonLength}
        plan={plan}
        planLoading={planLoading}
        busy={actionBusy}
        error={actionError ?? planError}
        onCancel={onCancelAction}
        onConfirm={onConfirmAction}
      />
      <ConfirmDialog
        open={exportWarn}
        title="Export a partial list?"
        description={`Only the first ${meta.limits.maxExportRows} of ${available} matching jobs will be exported. Narrow the filters to export everything.`}
        confirmLabel={`Export first ${meta.limits.maxExportRows}`}
        reason=""
        onReason={() => undefined}
        requireReason={false}
        onCancel={onCancelExport}
        onConfirm={onConfirmExport}
      />
    </>
  );
}

// The page orchestrates multiple independent server-backed UI surfaces.
export const JobsPage = memo(function JobsPage({
  meta,
  filters,
  onFilters,
  segment = 'now',
  onCounts = () => {},
  announceChanges = true,
  /** Report the loaded rows so the palette can search them without a second query. */
  onJobs,
  /** The shell's polite live region. */
  onAnnounce,
  jobId,
  onOpenJob,
  onCloseJob,
  autoRefresh,
  refreshSignal,
  onStatus,
  notify,
  pins = [],
  onTogglePin,
  onTriggerSimilar,
}: Readonly<{
  meta: Meta;
  filters: Filters;
  onFilters: (filters: Filters) => void;
  /** The sidebar's selection: the list or the parked failures. */
  segment?: Segment;
  /** The sidebar's counts, fed from the same facets the list renders. */
  onCounts?: (counts: { jobs: number; parked: number }) => void;
  /** this browser's pins, for the detail toggle. */
  pins?: readonly PinEntry[];
  onTogglePin?: (job: Job) => void;
  /** leave for the Trigger dashboard prefilled from this job. */
  onTriggerSimilar?: (jobId: string) => void;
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
}>) {
  const [pendingRedrive, setPendingRedrive] = useState<PendingRedrive | null>(null);
  /** The over-cap export warning, shown before a truncated download. */
  const [exportWarn, setExportWarn] = useState(false);
  /** The reset that forced the banner, dismissed by its timestamp. */
  const [dismissedResetAt, setDismissedResetAt] = useState(0);
  /** The pager: which loaded page is on screen. Previous re-uses a page already held. */
  const [pageIndex, setPageIndex] = useState(0);

  /**
   * How the open job is shown. A row click opens the popup over the list; arriving on a `?job=`
   * link opens the full page, because a link is a request for the page, not for a dialog.
   */
  const [detailMode, setDetailMode] = useState<'popup' | 'page'>(jobId ? 'page' : 'popup');
  // Navigating back/forward to a `?job=` URL opens the full detail page; other history changes
  // keep popup mode for subsequent row clicks.
  useEffect(() => {
    const onPopState = () => {
      setDetailMode(new URLSearchParams(window.location.search).has('job') ? 'page' : 'popup');
    };
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, []);

  /** The skeleton is for the *first* load only; it then crossfades out. */
  const loadedOnce = useRef(false);
  const [skeleton, setSkeleton] = useState(true);
  const [skeletonLeaving, setSkeletonLeaving] = useState(false);
  const query = useMemo(
    () => jobQueryFor(filters, meta.limits.maxLimit),
    [filters, meta.limits.maxLimit],
  );

  const feed = useJobs(query, autoRefresh);
  const [tableAtTop, setTableAtTop] = useState(true);

  // The skeleton predicts the layout on the first load and is then removed for the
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
    }, MOTION_MS.rowEnter);
    return () => window.clearTimeout(timer);
  }, [feed.data, feed.error]);
  const parkedQuery = useQuarantine(segment === 'parked' && meta.features?.quarantine === true);
  const redriveAction = useRedrive();
  const [pending, setPending] = useState<PendingAction | null>(null);
  const [reason, setReason] = useState('');
  const [actionError, setActionError] = useState<string | undefined>();
  const [planError, setPlanError] = useState<string | undefined>();
  const action = useJobAction();
  const planMutation = useJobPlan();
  const [plan, setPlan] = useState<ActionPlan | null>(null);
  /** Guards the dry-run answer: a slow plan from an earlier dialog must not land in a newer one. */
  const planSequence = useRef(0);
  const detailQuery = useJob(jobId, autoRefresh);
  const detailPinned = jobId ? pins.some((pin) => pin.id === jobId) : false;
    /** land on the list filtered to one topic (and, optionally, its successes). */
  const showTopicJobs = useCallback((topic: string, succeededOnly: boolean) => {
    // Reset every unrelated refinement (search, ownership/SLA, grouping): keeping an old q or
    // site would silently narrow/empty the "related" list. Only the current scope is retained.
    onFilters({
      ...defaultFilters,
      scope: filters.scope,
      topics: [topic],
      states: succeededOnly ? (['SUCCEEDED'] as StateFilter[]) : [],
      sort: 'created',
      order: 'desc',
      range: 'all',
    });
    onCloseJob();
  }, [filters, onCloseJob, onFilters]);
  /** Where the list was when the open job was entered — consumed on return. */
  const returnRef = useRef<TableReturn | null>(null);
  const wasOpen = useRef(Boolean(jobId));
  const jobsRef = useRef<Job[]>([]);

  const data = feed.data;
  const summary = data?.summary ?? emptySummary;
  /**
   * The strip is a facet count over this window counted *before* the state filter, and that
   * is the only thing it may be fed.
   *
   * It used to fall back to the filtered `summary`, so a Failed filter rendered Total 3 / Active 0 /
   * Queued 0 / Succeeded 0 — the strip announced an idle queue exactly while someone was triaging
   * it. When the payload cannot supply the pre-filter counts (for a grouped
   * response, which sends an empty one) the strip is not rendered at all: a strip of zeros is a
   * claim, and a wrong one.
   */
  const facetCounts = data?.stateCounts;
  // The flattened pages — every row loaded so far, not just the page on screen.
  const jobs = feed.jobs;
  const capabilities: Capabilities = data?.capabilities ?? meta.capabilities;
  const busy = summary.active + summary.queued;
  /**
   * The column set and the density are the operator's, stored per instance (`lib/columns.ts`),
   * not a literal in this component. `availableColumns` drops the Sling column until a row actually
   * reports a raw state that differs from its bucket, which is when it has something to say.
   */
  const instanceId = meta.instanceId;
  const [columns, setColumns] = useState<ColumnId[]>(() => readColumns(instanceId));
  const [density, setDensity] = useState<Density>(() => readDensity(instanceId));
  useEffect(() => {
    // `meta` can arrive after the first paint (instanceId is `unknown` until then); the stored
    // layout belongs to the instance, so it is read again when the instance is finally known.
    setColumns(readColumns(instanceId));
    setDensity(readDensity(instanceId));
  }, [instanceId]);
  const hasSlingState = jobs.some((job) => Boolean(job.slingState) && job.slingState !== job.state);
  const columnChoices = useMemo(() => availableColumns(hasSlingState), [hasSlingState]);
  const orderedColumnChoices = useMemo(
    () => [
      ...columns.filter((id) => columnChoices.includes(id)),
      ...columnChoices.filter((id) => !columns.includes(id)),
    ],
    [columnChoices, columns],
  );
  const chooseColumn = useCallback((id: ColumnId) => {
    const next = toggleColumn(columns, id, columnChoices);
    setColumns(next);
    writeColumns(instanceId, next);
  }, [columnChoices, columns, instanceId]);
  const chooseMove = useCallback((id: ColumnId, direction: -1 | 1) => {
    const next = moveColumn(columns, id, direction, columnChoices);
    setColumns(next);
    writeColumns(instanceId, next);
  }, [columnChoices, columns, instanceId]);
  const chooseReorder = useCallback((from: ColumnId, to: ColumnId) => {
    const next = reorderColumn(columns, from, to, columnChoices);
    setColumns(next);
    writeColumns(instanceId, next);
  }, [columnChoices, columns, instanceId]);
  const chooseDensity = useCallback((next: Density) => {
    setDensity(next);
    writeDensity(instanceId, next);
  }, [instanceId]);

  // The rail's counts are these same numbers (plus the other two views), so the sidebar cannot
  // show a total the list disagrees with.
  useEffect(() => {
    onCounts({
      jobs: summary.total,
      parked: parkedQuery.data?.total ?? 0,
    });
  }, [onCounts, parkedQuery.data?.total, summary.total]);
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

  /**
   * The list re-settles.
   *
   * A filter, a search, a sort or a page change replaces the rows under the operator's eyes. With
   * nothing in between, the swap reads as a repaint: the numbers change and the eye has nothing to
   * follow. `data-settle` marks the slot for one motion token so the stylesheet can fade the body
   * group into its new arrangement — the rows themselves are never animated (the virtualizer owns
   * their `transform`), only the group's opacity.
   *
   * The key is the *request identity* plus the page, never the rows: a poll that returns the same
   * window is not a settle, and neither is the first load (the skeleton already crossfaded out).
   * Rows are not faded the moment the filter changes either — `keepPreviousData` means the old
   * window is still on screen then, so the flag waits for the fetch that belongs to the new key.
   */
  const settleKey = useMemo(() => JSON.stringify({ ...query, page }), [page, query]);
  const [settling, setSettling] = useState(false);
  const settledKey = useRef<string | null>(null);
  useEffect(() => {
    // The key we arrive with is the arrival itself; the skeleton is that entrance.
    if (settledKey.current === null) {
      settledKey.current = settleKey;
      return undefined;
    }
    // Same request, same page: a poll tick, a selection change, a toast. Nothing to re-settle.
    if (settledKey.current === settleKey) return undefined;
    // The new window is still in flight and the previous rows are what is painted; fading those
    // would animate a list that is about to be replaced.
    if (feed.isFetching) return undefined;
    settledKey.current = settleKey;
    if (!canAnimate()) return undefined;
    setSettling(true);
    const timer = window.setTimeout(() => setSettling(false), SETTLE_MS);
    return () => window.clearTimeout(timer);
  }, [feed.isFetching, settleKey]);

  /* The liveness line owns its own 1 s tick (see `<Liveness>`); the page does not re-render
     for it. */
  const emptyCopy = emptyStateCopy(filters, meta.topics);

  /**
   * A scope notice explains *why* the scope is empty; it does not replace the empty state.
   * Gating this on `!data?.notice` left the shipped instance — which has no application topics —
   * with 540 px of blank scrollport under the column header and no reset control at all, while the
   * guidance only appeared once a filter emptied a list that already had rows.
   */
  const empty = Boolean(data) && !feed.isLoading && !feed.error && jobs.length === 0;
  const resetFilters = () => onFilters({ ...defaultFilters });

  // Track whether the list scroller is at the top. New rows appear at the top of the table, so
  // the "N new since you started" pill is only useful after the operator has scrolled away.
  useEffect(() => {
    const scroll = document.querySelector<HTMLElement>('.ajm-table__scroll');
    if (!scroll) {
      setTableAtTop(true);
      return undefined;
    }
    const sync = () => setTableAtTop(scroll.scrollTop <= 0);
    sync();
    scroll.addEventListener('scroll', sync, { passive: true });
    return () => scroll.removeEventListener('scroll', sync);
  }, [data, empty, page, skeleton, jobId]);

  // At the top the new row is already visible, so acknowledge it instead of leaving a stale pill
  // behind for the next time the operator scrolls down.
  const markSeen = feed.markSeen;
  useEffect(() => {
    if (tableAtTop && feed.newSinceStart > 0) markSeen();
  }, [feed.newSinceStart, markSeen, tableAtTop]);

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
      feed.fetchNextPage((succeeded) => {
        if (succeeded) setPageIndex(page + 1);
      });
    }
  };
  const previousPage = () => setPageIndex(Math.max(0, page - 1));

  // Hand the loaded rows to the shell so the palette can rank them locally.
  useEffect(() => {
    onJobs(jobs);
  }, [jobs, onJobs]);

  // The change announcer. One diff per poll, at most one announcement every 30 seconds,
  // and nothing at all when the operator has switched it off for this instance.
  //
  // A change seen inside a closed window is queued, not swallowed. The baseline only advances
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

  // A refused cursor is worded from what actually happened, and a next-page refusal resets
  // the list (the hook does that) instead of leaving pages 1..n under a banner that says otherwise.
  const cursorReset = feed.cursorReset && feed.cursorReset.at > dismissedResetAt ? feed.cursorReset : null;

  // A pristine URL keeps no filter: the console shows the instance's default window (the last
  // 24 hours, every state) and the operator narrows it. It deliberately does not apply a triage
  // preset on arrival — that pre-selected `state=FAILED&range=7d&view=needs-triage` in the address
  // bar and hid everything else before the operator had asked for anything.

  // The state filter has one home — the chip row in Filters. The strip is context, so this
  // page keeps no toggle of its own (it used to pass one to the KPI cells).

  /** The row that opened the job gets focus back when the list returns. */
  const [restoreJobId, setRestoreJobId] = useState<string | null>(null);

  /**
   * Each request carries a token, so reopening the *same* job still triggers the repair.
   * A bare id is a value React can see as unchanged and drop.
   */
  const [restoreToken, setRestoreToken] = useState(0);

  const openJob = useCallback((job: Job) => {
    // A row click is a request for the popup; only a `?job=` link opens the full page.
    setDetailMode('popup');
    // Remember where the list was before the route changes: the offset is restored
    // on the way back and the row is re-focused if it is still on screen. Read the current list
    // through the ref so a background poll does not give this callback a fresh identity and
    // invalidate memo(JobTable) on every tick.
    const scroll = document.querySelector<HTMLElement>('.ajm-table__scroll');
    const index = jobsRef.current.findIndex((candidate) => candidate.id === job.id);
    returnRef.current = captureTableReturn(job.id, index, scroll?.scrollTop ?? 0);
    setRestoreJobId(null);
    onOpenJob(job.id);
  }, [onOpenJob]);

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
   * One requestId and one dry-run per dialog opening. The plan is what the server would
   * actually do, so the dialog shows the blocked row and its reason instead of guessing.
   */
  const runPlan = planMutation.mutate;
  const preparePending = useCallback(
    (next: Action, job: Job) => {
      const sequence = planSequence.current + 1;
      planSequence.current = sequence;
      setReason('');
      setActionError(undefined);
      setPlanError(undefined);
      setPlan(null);
      const requestId = newRequestId();
      setPending({ action: next, job, requestId });
      runPlan(
        { action: next, jobIds: [job.id] },
        {
          onSuccess: (result) => {
            if (planSequence.current !== sequence) return;
            setPlan(result);
          },
          onError: (error: Error) => {
            if (planSequence.current !== sequence) return;
            setPlanError(error.message || 'The action could not be checked.');
          },
        },
      );
    },
    [runPlan],
  );

  const openAction = useCallback(
    (job: Job, next: Action) => preparePending(next, job),
    [preparePending],
  );

  /** Stable so memo(JobTable) is not invalidated by a fresh arrow on every page render. */
  const setSort = useCallback(
    (sort: string, order: 'asc' | 'desc') => onFilters({ ...filters, sort, order }),
    [filters, onFilters],
  );

  /**
   * Submit the single job action. One job id and one requestId minted when the dialog opened: a
   * second click or a retry replays the stored result instead of running the action twice.
   */
  const jobIdRef = useRef(jobId);
  jobIdRef.current = jobId;
  const runAction = () => {
    if (!pending) return;
    setActionError(undefined);
    const actionJobId = pending.job.id;
    action.mutate(
      {
        action: pending.action,
        jobIds: [actionJobId],
        reason,
        requestId: pending.requestId,
      },
      {
        onSuccess: (response) => {
          handleActionSuccess(response, {
            actionJobId,
            pendingAction: pending,
            jobId: jobIdRef.current,
            notify,
            onCloseJob,
            onFinish: () => {
              planSequence.current += 1;
              setPending(null);
              setPlan(null);
              setPlanError(undefined);
            },
          });
        },
        onError: (error: Error) => setActionError(error.message),
      },
    );
  };

  const refreshAll = () => {
    feed.refetch();
    if (jobId) void detailQuery.refetch();
  };

  /** Follow the "new since you started" pill: top of the list, and acknowledge the batch. */
  const jumpToNew = () => {
    const scroll = document.querySelector<HTMLElement>('.ajm-table__scroll');
    if (scroll) {
      scroll.scrollTop = 0;
      scroll.dispatchEvent(new Event('scroll'));
    }
    setTableAtTop(true);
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

  /** One CSV query/href shared between the toolbar button and row action. */
  const exportParams = jobQueryFor(filters, meta.limits.maxExportRows);
  const exportHref = listCsvUrl({ ...exportParams, limit: meta.limits.maxExportRows });
  const exportAvailable = data?.pagination.available ?? 0;
  // Don't disable Export on every background auto-refresh poll; only while initial data or
  // placeholder filter transitions are unsettled, or when there are zero matching rows.
  const exportDisabled = !data || feed.isPlaceholderData || exportAvailable === 0;
  const exportJobsCsv = (href: string) => {
    void downloadCsv(href, 'jobs.csv').catch((error: unknown) => {
      notify('error', 'Export failed',
        error instanceof Error ? error.message : 'The CSV could not be exported.');
    });
  };

  /** The confirm dialogs render with the detail page too: an action taken from the full
   *  page opens them, and they used to live only in the list branch. */
  const actionDialogs = (
    <JobsActionDialogs
      meta={meta}
      pendingRedrive={pendingRedrive}
      reason={reason}
      onReason={setReason}
      redriveBusy={redriveAction.isPending}
      onCancelRedrive={() => setPendingRedrive(null)}
      onConfirmRedrive={() => {
        if (!pendingRedrive) return;
        redriveAction.mutate(
          { id: pendingRedrive.record.id, reason, requestId: pendingRedrive.requestId },
          {
          onSuccess: (result) => {
            notify(result.jobId ? 'success' : 'error', result.message);
            setPendingRedrive(null);
          },
          onError: (error: Error) => notify('error', 'Redrive failed', error.message),
        });
      }}
      pending={pending}
      plan={plan}
      planLoading={planMutation.isPending}
      actionBusy={action.isPending}
      actionError={actionError}
      planError={planError}
      onCancelAction={() => {
        planSequence.current += 1;
        setPending(null);
        setPlan(null);
        setPlanError(undefined);
        setActionError(undefined);
      }}
      onConfirmAction={runAction}
      exportWarn={exportWarn}
      available={data?.pagination.available ?? 0}
      onCancelExport={() => setExportWarn(false)}
      onConfirmExport={() => {
        setExportWarn(false);
        exportJobsCsv(exportHref);
      }}
    />
  );

  const pageRangeText = jobsPageRange(Boolean(data), pageJobs.length, firstRow, lastRow, matching);
  const detailNotFound = detailQuery.error instanceof ApiError && detailQuery.error.status === 404;
  const detailMissing = !detailQuery.isLoading && !detailQuery.data && !detailQuery.error
    || detailNotFound;

  if (jobId && detailMode === 'page') {
    return (
      <>
      <JobDetailPage
        jobId={jobId}
        job={detailQuery.data}
        loading={detailQuery.isLoading}
        busy={detailQuery.isFetching}
        missing={detailMissing}
        error={detailQuery.error?.message}
        capabilities={capabilities}
        onBack={onCloseJob}
        onOpenJob={onOpenJob}
        onAction={openAction}
        onRefresh={() => void detailQuery.refetch()}
        onNotify={notify}
        pinned={detailPinned}
        onTogglePin={onTogglePin}
        onTriggerSimilar={onTriggerSimilar}
        onShowTopicJobs={showTopicJobs}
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
        {/* The list's own heading is a count ("12 jobs · the last 24 hours"), which is not a page
            title: without this the Jobs view had no h1 at all while every other view had one. */}
        <h1 className="ajm-sr-only">Jobs</h1>

        <FeedStatus error={feed.error} onRetry={() => feed.refetch()} />
        <JobsStatus
          partial={Boolean(data?.partial)}
          warnings={data?.warnings ?? []}
          truncated={Boolean(data?.pagination.truncated && !data.partial)}
          scopeNotice={data?.notice}
          cursorReset={cursorReset}
          onShowAll={() => onFilters({ ...filters, scope: 'all', topics: [] })}
          onDismissCursor={setDismissedResetAt}
        />

        {segment === 'now' ? (<>
        {/* Fed only the pre-filter facet counts; absent counts hide the strip instead of
            mirroring the filtered summary. A zero-count window stays mounted so the strip's height
            does not collapse under an empty search and jump every control below it. */}
        {facetCounts ? <KpiStrip summary={facetCounts} /> : null}

        <div className="ajm-workspace">
          <div className="ajm-workspace__main">
            <FiltersBar
              filters={filters}
              onChange={onFilters}
              topics={data?.topics ?? meta.topics}
              capabilities={capabilities}
            />

            {/* The heading is derived from the filters that produced the rows, and the list
                says how old it is and how often it is re-read — in the same place when auto-refresh
                is off. */}
            <div className="ajm-list-head">
              <div className="ajm-list-head__title">
                <JobsHeading loaded={Boolean(data)} matching={matching} filters={filters} topics={meta.topics} />
                <Liveness generatedAt={data?.generatedAt} autoRefresh={autoRefresh} />
              </div>
              {/* The column set and the density are the operator's, per instance. */}
              <div className="ajm-table-tools">
                {/* The filtered list as CSV. Over the export cap the server truncates, so
                    the button warns with both numbers instead of refusing or staying silent.
                    With nothing to export the control is disabled rather than downloading a
                    header-only file. */}
                {exportDisabled ? (
                  <button type="button" className="ajm-button ajm-button--ghost" disabled title="No jobs to export">
                    <Download size={14} aria-hidden="true" /> Export CSV
                  </button>
                ) : (
                  <a
                    className="ajm-button ajm-button--ghost"
                    href={exportHref}
                    download=""
                    onClick={(event) => {
                      event.preventDefault();
                      if (exportAvailable > meta.limits.maxExportRows) {
                        setExportWarn(true);
                        return;
                      }
                      exportJobsCsv(exportHref);
                    }}
                  >
                    <Download size={14} aria-hidden="true" /> Export CSV
                  </a>
                )}
                <TableSettings
                  columns={columns}
                  orderedChoices={orderedColumnChoices}
                  density={density}
                  onChooseColumn={chooseColumn}
                  onMoveColumn={chooseMove}
                  onChooseDensity={chooseDensity}
                />
              </div>
            </div>

            {/* Jobs that arrived after the list opened. Only offered once the operator has
                scrolled away from the new rows; following it jumps to the top and acknowledges
                the batch, so it never counts the same arrival twice. */}
            <NewJobsPill count={tableAtTop ? 0 : feed.newSinceStart} onJump={jumpToNew} />

            <JobsTableRegion
              data={Boolean(data)}
              empty={empty}
              skeleton={skeleton}
              skeletonLeaving={skeletonLeaving}
              settling={settling}
              columns={columns}
              density={density}
              emptyList={
                <EmptyList
                  columns={columns}
                  density={density}
                  title={emptyCopy.title}
                  message={emptyCopy.message}
                  onReset={resetFilters}
                />
              }
              table={
                <JobTable
                  jobs={pageJobs}
                  capabilities={capabilities}
                  onOpen={openJob}
                  onAction={openAction}
                  available={matching}
                  rowOffset={page * pageSize}
                  onMoveColumn={chooseReorder}
                  focusJobId={restoreJobId}
                  focusToken={restoreToken}
                  columns={columns}
                  density={density}
                  sort={filters.sort}
                  order={filters.order}
                  onSort={setSort}
                />
              }
            />

            <JobsTableFooter
              text={pageRangeText}
              truncated={Boolean(data?.pagination.truncated)}
              page={page}
              hasNext={hasNextPage}
              loadingMore={feed.isLoadingMore}
              onPrevious={previousPage}
              onNext={nextPage}
            />
          </div>
        </div>

        </>) : (
          <ParkedFailures
            data={parkedQuery.data}
            loading={parkedQuery.isLoading}
            error={parkedQuery.error}
            onRefresh={() => void parkedQuery.refetch()}
            onRedrive={(record) => {
              setReason('');
              setPendingRedrive({ record, requestId: newRequestId() });
            }}
          />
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
        <JobDetailDialog
          label={detailQuery.data
            ? `Job detail: ${detailQuery.data.topicLabel || detailQuery.data.topic} · ${shortId(detailQuery.data.id)}`
            : `Job detail: ${shortId(jobId)}`}
          onClose={onCloseJob}
          onOpenFullPage={() => setDetailMode('page')}
        >
          <JobDetailPage
            jobId={jobId}
            job={detailQuery.data}
            loading={detailQuery.isLoading}
            busy={detailQuery.isFetching}
            missing={detailMissing}
            error={detailQuery.error?.message}
            capabilities={capabilities}
            onBack={onCloseJob}
            onOpenJob={onOpenJob}
            onAction={openAction}
            onRefresh={() => void detailQuery.refetch()}
            onNotify={notify}
            pinned={detailPinned}
            onTogglePin={onTogglePin}
            onTriggerSimilar={onTriggerSimilar}
            onShowTopicJobs={showTopicJobs}
            embedded
          />
        </JobDetailDialog>
      ) : null}
    </>
  );
});

/* ── the list heading, its liveness line, and its empty state ────────────────
 *
 * All three are worded from the filters that produced the rows, so none of them can contradict the
 * table: a fixed "All jobs · N matching" heading under a Failed filter claimed those N rows were
 * every job, and an empty state that said "No jobs in this window" never named the search term that
 * emptied it.
 */

/** "3 failed jobs" / "1 job" — the count with the noun the filter selects. */
function countLabel(count: number, states: StateFilter[]): string {
  const noun = count === 1 ? 'job' : 'jobs';
  if (states.length === 1) return `${count} ${stateLabel(states[0]).toLowerCase()} ${noun}`;
  return `${count} ${noun}`;
}

/** `Failed or Queued` — the states when more than one is selected (one is in the count itself). */
function statesPhrase(states: StateFilter[]): string {
  return states.map((state) => stateLabel(state).toLowerCase()).join(' or ');
}

function windowPhrase(filters: Filters): string {
  if (filters.from || filters.to) return 'the selected window';
  switch (filters.range) {
    case '1h':
      return 'the last hour';
    case '6h':
      return 'the last 6 hours';
    case '7d':
      return 'the last 7 days';
    case 'all':
      return 'all retained history';
    default:
      return 'the last 24 hours';
  }
}

function topicsPhrase(topics: string[], catalogue: Topic[]): string {
  if (topics.length === 0) return '';
  if (topics.length === 1) return catalogue.find((topic) => topic.topic === topics[0])?.label ?? topics[0];
  return `${topics.length} topics`;
}

/**
 * Every clause that narrowed the window, in the order an operator would read them. Each one can
 * empty the list, which is why the heading and the empty state are both built from this list.
 *
 * `statesInCount` drops a single state, because the count has already made it the noun
 * ("3 failed jobs"): repeating "failed" after it would be the same fact twice.
 */
function clausesFor(filters: Filters, catalogue: Topic[], statesInCount: boolean): string[] {
  const clauses: string[] = [];
  if (filters.q) clauses.push(`“${filters.q}”`);
  const states = statesPhrase(filters.states);
  if (states && !(statesInCount && filters.states.length === 1)) clauses.push(states);
  const topics = topicsPhrase(filters.topics, catalogue);
  if (topics) clauses.push(topics);
  clauses.push(windowPhrase(filters));
  return clauses;
}

/**
 * The clauses after the count in the heading. The window is always named: it is what limits the
 * count, so "12 jobs" without "the last 24 hours" is the claim that made the heading lie.
 */
function headingClauses(filters: Filters, catalogue: Topic[]): string[] {
  return clausesFor(filters, catalogue, true);
}

function emptyTitle(filters: Filters): string {
  if (filters.q) return `No jobs match “${filters.q}”`;
  if (filters.states.length === 1) return `No ${stateLabel(filters.states[0]).toLowerCase()} jobs`;
  return 'No jobs in this window';
}

/** The empty state's copy: the title names the search term, the message names everything applied. */
function emptyStateCopy(filters: Filters, catalogue: Topic[]): { title: string; message: string } {
  const term = filters.q ? `“${filters.q}”` : '';
  // The term is in the title already; the sentence carries the filters around it, so the two
  // lines read as one statement instead of quoting the same search twice.
  const scope = clausesFor(filters, catalogue, false)
    .filter((clause) => clause !== term)
    .join(' · ');
  return {
    title: emptyTitle(filters),
    // The term is in the title; the sentence names the filters around it. Quoting it twice made
    // the block read like two different messages.
    message: `${scope} — nothing matched. Widen the window or reset the filters.`,
  };
}

/**
 * `refresh in 18s` — when the next poll lands, printed instead of hidden in a tooltip. The age is
 * in the `Fetched …` title, where it can be read on demand without competing with the countdown.
 * With auto-refresh off the line says so.
 */
function livenessText(generatedAt: string | undefined, autoRefresh: number): string {
  if (!generatedAt) return '';
  const elapsed = Date.now() - Date.parse(generatedAt);
  if (!Number.isFinite(elapsed)) return '';
  if (autoRefresh <= 0) return 'auto-refresh off';
  const remaining = Math.max(0, Math.ceil(autoRefresh - elapsed / 1000));
  return `refresh in ${remaining}s`;
}

/** Past two poll intervals the rows are older than the cadence the line advertises. */
function isPastSlo(generatedAt: string | undefined, autoRefresh: number): boolean {
  if (!generatedAt || autoRefresh <= 0) return false;
  const elapsed = Date.now() - Date.parse(generatedAt);
  return Number.isFinite(elapsed) && elapsed > autoRefresh * 2500;
}

/**
 * The empty list, inside the table slot and under the real column header.
 *
 * The guidance replaces the rows instead of painting below the whole workspace (where it landed at
 * y≈936 in a 900 px viewport), and the header stays, so the columns do not vanish on a search that
 * matched nothing. The reset control sits with the sentence that explains what was searched.
 */
function EmptyList({
  columns,
  density,
  title,
  message,
  onReset,
}: Readonly<{
  columns: ColumnId[];
  density: Density;
  title: string;
  message: string;
  onReset: () => void;
}>) {
  return (
    <div
      className="ajm-table ajm-table--jobs ajm-table--empty"
      role="table"
      aria-label="Jobs"
      aria-rowcount={2}
      aria-colcount={columns.length}
      data-density={density}
      data-empty="true"
      /* The entrance hook. It is a constant, not a state flag: the element is created when the
         empty state appears and survives every later poll, so a CSS animation on this attribute
      /** runs once per appearance and never again no timer, and nothing to reset. */
      data-empty-enter="true"
      style={{ '--ajm-cols': gridFor(columns) } as CSSProperties}
    >
      <div className="ajm-table__header" role="row" aria-rowindex={1}>
        {columns.map((id) => {
          const label = columnDef(id)?.label ?? id;
          // A structural cell carries no data here (no rows to select, no actions to take), so its
          // header stays readable to a screen reader without printing a dead control.
          const structural = id === 'actions';
          return (
            <div key={id} role="columnheader" data-col={id}>
              {structural ? <span className="ajm-sr-only">{label}</span> : label}
            </div>
          );
        })}
      </div>
      <div className="ajm-table__empty" role="row" aria-rowindex={2}>
        <div role="cell" aria-colspan={columns.length}>
          <EmptyState
            title={title}
            message={message}
            action={
              <button type="button" className="ajm-button ajm-button--secondary" onClick={onReset}>
                <FilterX size={14} /> Reset filters
              </button>
            }
          />
        </div>
      </div>
    </div>
  );
}

/**
 * "refresh in 18s", with its own clock.
 *
 * The age and the countdown have to keep moving, or the line would still say "12s" hours
 * later. Ticking here rather than in `JobsPage` keeps that cost to this one text node instead of
 * re-rendering the filters, the counts and the table every second.
 */
function Liveness({
  generatedAt,
  autoRefresh,
}: Readonly<{ generatedAt?: string; autoRefresh: number }>) {
  const [, tick] = useReducer((value: number) => value + 1, 0);
    // no 1 Hz re-render while auto-refresh is off or no valid server timestamp exists.
  useEffect(() => {
    if (autoRefresh <= 0 || !generatedAt || Number.isNaN(Date.parse(generatedAt))) return undefined;
    const timer = window.setInterval(tick, 1000);
    return () => window.clearInterval(timer);
  }, [autoRefresh, generatedAt]);

  const text = livenessText(generatedAt, autoRefresh);
  if (!text) return null;
  const stale = isPastSlo(generatedAt, autoRefresh);
  return (
    <span
      className={`ajm-liveness${stale ? ' ajm-liveness--stale' : ''}`}
      data-liveness={stale ? 'stale' : 'fresh'}
      title={generatedAt ? `Fetched ${formatDate(generatedAt)}` : undefined}
    >
      {text}
    </span>
  );
}
