import { Fragment, memo, useCallback, useEffect, useRef, useState } from 'react';
import type { CSSProperties, Dispatch, ReactNode, SetStateAction } from 'react';
import { useVirtualizer } from '@tanstack/react-virtual';
import { ArrowDown, ArrowRight, ArrowUp, Check, Copy } from 'lucide-react';
import { copyText } from '../lib/clipboard';
import type { Capabilities, Job, JobActionName } from '../api/types';
import { formatDate, jobDuration, relativeTime, shortId } from '../lib/format';
import { ACTION_ICON, ACTION_LABEL, canAct } from '../lib/actions';
import { isRowNavKey, nextRowIndex, rowsPerPage } from '../lib/keyboard';
import { canAnimate, MOTION_MS } from '../lib/motion';
import { diffRowMarks, stateMap } from '../lib/rowmarks';
import { ariaRowCount } from '../lib/cursor';
import {
  ROW_HEIGHT,
  columnDef,
  gridFor,
  rowHeightVar,
  type ColumnId,
  type Density,
} from '../lib/columns';
import { ProgressBar } from './ProgressBar';
import { StatusPill } from './StatusPill';

/** Exit ghosts are a visual courtesy; beyond this they are just work. */
const GHOST_CAP = 12;

/** What a cell prints when the payload had nothing to say — a dash, never an empty box. */
const DASH = '—';

/* ── F8: what the progress column may say ─────────────────────────────────── */

interface ProgressNote {
  text: string;
  title: string;
}

/**
 * The failing phase's short label — `Replication`, not `Phase 4: Replication`: the counter already
 * says where the job stopped, so the phase only has to say what it was doing.
 */
function failedPhaseLabel(job: Job): string {
  const failed = job.phases.find((phase) => phase.status === 'FAILED');
  if (!failed) return '';
  return failed.detail.trim() || failed.message.trim() || `phase ${failed.number}`;
}

/**
 * F8: the progress column stops printing a percentage once the job stops moving.
 *
 * `100%` on every success, `25%` on every failure and `0%` on every stop is a column that has
 * stopped carrying information — and a quarter-full red bar on a *finished* row reads as work in
 * flight, which is the one thing a failure is not. A terminal row prints the phase it reached
 * instead; the bar stays for the two states where something is genuinely running or waiting to
 * run, so `null` means "render the bar".
 */
function progressNote(job: Job): ProgressNote | null {
  const steps = job.progressSteps;
  const step = job.progressStep;
  const counter = steps > 0 ? `${step} of ${steps} steps` : 'no step count reported';
  switch (job.state) {
    case 'ACTIVE':
    case 'QUEUED':
      return null;
    case 'SUCCEEDED':
      return { text: steps > 0 ? `completed ${steps}/${steps}` : 'completed', title: `Finished; ${counter}` };
    case 'FAILED': {
      const label = failedPhaseLabel(job);
      const at = steps > 0 ? `failed at ${step}/${steps}` : 'failed';
      return { text: label ? `${at} · ${label}` : at, title: `Stopped by a failure; ${counter}` };
    }
    case 'STOPPED':
      return { text: steps > 0 ? `stopped at ${step}/${steps}` : 'stopped', title: `Stopped before finishing; ${counter}` };
  }
}

/* ── F17: the explanations a status cell can carry ────────────────────────── */

const SUSPENDED_COPY = 'Not processing now: the queue is suspended';
const NO_CONSUMER_COPY = 'Not processing now: no registered consumer handles this topic';
const UNKNOWN_INSTANCE = 'unknown';

/** T8.4: names the instance, and claims only what was observed — not that the pod is dead. */
function orphanExplanation(job: Job): string {
  const instance = job.targetInstance ?? job.createdInstance ?? UNKNOWN_INSTANCE;
  return `Assigned instance ${instance} is no longer registered`;
}

/**
 * Every observation the status cell is making, one sentence per fact.
 *
 * F17: these facts used to live only in a `title`, which a keyboard user never reaches. The pill
 * and the chips point at this text with `aria-describedby`; the visible labels stay as short as
 * they were.
 */
function statusExplanations(job: Job): string[] {
  const queue = job.queueState;
  const explanations: string[] = [];
  if (job.orphaned) explanations.push(orphanExplanation(job));
  if (queue?.suspended) explanations.push(queue.explanation ?? SUSPENDED_COPY);
  if (queue?.noHandler) explanations.push(queue.explanation ?? NO_CONSUMER_COPY);
  return explanations;
}

function headerAriaSort(isActiveSort: boolean, order: string): 'ascending' | 'descending' | undefined {
  if (!isActiveSort) return undefined;
  if (order === 'asc') return 'ascending';
  return 'descending';
}

function headerClassName(
  id: ColumnId,
  dragColumn: ColumnId | null,
  dropColumn: ColumnId | null,
): string | undefined {
  if (dragColumn === id) return 'is-dragging';
  if (dropColumn === id && dragColumn !== id) return 'is-drop-target';
  return undefined;
}

function nextSortOrder(
  isActiveSort: boolean,
  order: string,
  defaultOrder: 'asc' | 'desc',
): 'asc' | 'desc' {
  if (!isActiveSort) return defaultOrder;
  if (order === 'asc') return 'desc';
  return 'asc';
}

interface TableHeaderProps {
  id: ColumnId;
  index: number;
  dragColumn: ColumnId | null;
  dropColumn: ColumnId | null;
  setDragColumn: Dispatch<SetStateAction<ColumnId | null>>;
  setDropColumn: Dispatch<SetStateAction<ColumnId | null>>;
  onMoveColumn?: (from: ColumnId, to: ColumnId) => void;
  sort?: string;
  order?: string;
  onSort?: (sort: string, order: 'asc' | 'desc') => void;
}

function SortableHeaderButton({
  columnLabel,
  sortKey,
  isActiveSort,
  order,
  defaultOrder,
  onSort,
}: Readonly<{
  columnLabel: string;
  sortKey: string;
  isActiveSort: boolean;
  order: string;
  defaultOrder: 'asc' | 'desc';
  onSort: (sort: string, order: 'asc' | 'desc') => void;
}>) {
  const direction = order === 'asc' ? 'ascending' : 'descending';
  const suffix = isActiveSort ? ` (${direction})` : '';
  const nextOrder = nextSortOrder(isActiveSort, order, defaultOrder);
  let sortIcon: ReactNode = null;
  if (isActiveSort) {
    if (order === 'asc') {
      sortIcon = <ArrowUp size={12} aria-hidden="true" />;
    } else {
      sortIcon = <ArrowDown size={12} aria-hidden="true" />;
    }
  }

  return (
    <button
      type="button"
      className="ajm-table__sort"
      title={`Sort by ${columnLabel}${suffix}`}
      aria-label={`Sort by ${columnLabel}${suffix}`}
      onMouseDown={(event) => event.stopPropagation()}
      onClick={() => onSort(sortKey, nextOrder)}
    >
      {columnLabel}
      {sortIcon}
    </button>
  );
}

function TableHeader({
  id,
  index,
  dragColumn,
  dropColumn,
  setDragColumn,
  setDropColumn,
  onMoveColumn,
  sort,
  order,
  onSort,
}: Readonly<TableHeaderProps>) {
  const column = columnDef(id);
  if (!column) return null;
  const reorderable = Boolean(onMoveColumn) && id !== 'actions';
  const sortable = Boolean(column.sort && onSort);
  const isActiveSort = Boolean(sortable && sort === column.sort?.key);
  const activeOrder = order ?? 'desc';
  let headerContent: ReactNode = column.label;
  if (id === 'actions') {
    headerContent = <span className="ajm-sr-only">{column.label}</span>;
  } else if (sortable && column.sort && onSort) {
    headerContent = (
      <SortableHeaderButton
        columnLabel={column.label}
        sortKey={column.sort.key}
        isActiveSort={isActiveSort}
        order={activeOrder}
        defaultOrder={column.sort.order ?? 'desc'}
        onSort={onSort}
      />
    );
  }

  return (
    <div
      key={id}
      role="columnheader"
      aria-colindex={index + 1}
      aria-sort={headerAriaSort(isActiveSort, activeOrder)}
      data-col={id}
      draggable={reorderable}
      title={reorderable ? `Drag ${column.label} to reorder columns` : undefined}
      className={headerClassName(id, dragColumn, dropColumn)}
      onDragStart={(event) => {
        if (!reorderable) return;
        setDragColumn(id);
        event.dataTransfer.effectAllowed = 'move';
        event.dataTransfer.setData('text/plain', id);
      }}
      onDragOver={(event) => {
        if (!dragColumn || dragColumn === id || !reorderable) return;
        event.preventDefault();
        event.dataTransfer.dropEffect = 'move';
        setDropColumn(id);
      }}
      onDragLeave={() => {
        if (dropColumn === id) setDropColumn(null);
      }}
      onDrop={(event) => {
        event.preventDefault();
        if (dragColumn && dragColumn !== id && reorderable) onMoveColumn?.(dragColumn, id);
        setDragColumn(null);
        setDropColumn(null);
      }}
      onDragEnd={() => {
        setDragColumn(null);
        setDropColumn(null);
      }}
    >
      {headerContent}
    </div>
  );
}

interface CellRenderContext {
  job: Job;
  rowIndex: number;
  index: number;
  isActive: boolean;
  copied: boolean;
  copyJobId: (id: string) => void;
  onOpen: (job: Job) => void;
  onAction: (job: Job, action: JobActionName) => void;
  capabilities: Capabilities;
}

function cellProps(id: ColumnId, index: number) {
  return {
    role: 'gridcell' as const,
    'aria-colindex': index + 1,
    'data-col': id,
  };
}

function renderJobCell(context: Readonly<CellRenderContext>): ReactNode {
  const { job, index, isActive, copied, copyJobId, onOpen } = context;
  return (
    <div {...cellProps('job', index)} className="ajm-table__topic">
      <div className="ajm-table__topicline">
        <button
          type="button"
          className="ajm-table__open"
          tabIndex={isActive ? 0 : -1}
          aria-label={`${job.topicLabel} ${job.id}`}
          title={`${job.topicLabel} ${job.id}`}
          onClick={(event) => {
            event.stopPropagation();
            onOpen(job);
          }}
        >
          <strong title={job.topicLabel}>{job.topicLabel}</strong>{' '}
          <span className="ajm-mono ajm-jobid" title={job.id}>
            <span className="ajm-jobid__full">{job.id}</span>
          </span>
        </button>
        <button
          type="button"
          className="ajm-icon-button ajm-table__copyid"
          tabIndex={isActive ? 0 : -1}
          aria-label={`Copy job id ${job.id}`}
          title="Copy job id"
          onClick={(event) => {
            event.stopPropagation();
            copyJobId(job.id);
          }}
        >
          {copied
            ? <Check size={12} aria-hidden="true" />
            : <Copy size={12} aria-hidden="true" />}
        </button>
      </div>
    </div>
  );
}

function renderCreatedCell(context: Readonly<CellRenderContext>): ReactNode {
  const { job, index } = context;
  return (
    <div
      {...cellProps('created', index)}
      className="ajm-table__time"
      title={formatDate(job.created)}
      aria-label={`Created: ${relativeTime(job.created)}, ${formatDate(job.created)}`}
    >
      <span>{relativeTime(job.created)}</span>
    </div>
  );
}

function renderStatusCell(context: Readonly<CellRenderContext>): ReactNode {
  const { job, index, isActive } = context;
  const notes = statusExplanations(job);
  const noteId = notes.length ? `ajm-status-notes-${job.id}` : undefined;
  const noteTabIndex = isActive ? 0 : -1;

  // No aria-label: the visible pills already name the cell in order, so an override can disagree
  // with the visible text (WCAG 2.5.3 / axe label-content-name-mismatch). The sentence for each
  // annotation stays in the visually hidden span and is referenced with aria-describedby.
  return (
    <div {...cellProps('status', index)}>
      <StatusPill state={job.state} />
      {job.orphaned ? (
        <span
          className="ajm-table__note"
          tabIndex={noteTabIndex}
          aria-describedby={noteId}
          data-note="orphan"
        >
          <StatusPill state="ORPHAN" compact title={orphanExplanation(job)} />
        </span>
      ) : null}
      {job.queueState?.suspended ? (
        <span
          className="ajm-chip ajm-chip--warn ajm-table__note"
          tabIndex={noteTabIndex}
          aria-describedby={noteId}
          data-note="suspended"
          title={job.queueState.explanation ?? SUSPENDED_COPY}
        >
          queued · suspended
        </span>
      ) : null}
      {job.queueState?.noHandler ? (
        <span
          className="ajm-chip ajm-chip--warn ajm-table__note"
          tabIndex={noteTabIndex}
          aria-describedby={noteId}
          data-note="no-consumer"
          title={job.queueState.explanation ?? NO_CONSUMER_COPY}
        >
          no consumer
        </span>
      ) : null}
      {noteId ? <span id={noteId} className="ajm-sr-only">{notes.join(' ')}</span> : null}
    </div>
  );
}

function renderSlingCell(context: Readonly<CellRenderContext>): ReactNode {
  const { job, index } = context;
  const slingDiffers = Boolean(job.slingState && job.slingState !== job.state);
  const slingLabel = slingDiffers ? job.slingState : 'same as status';

  return (
    <div
      {...cellProps('sling', index)}
      aria-label={`Sling state: ${slingLabel}`}
    >
      {slingDiffers ? (
        <span className="ajm-chip ajm-chip--rawstate" title={`Raw Sling state ${job.slingState}`}>
          {job.slingState}
        </span>
      ) : (
        <span className="ajm-muted">{DASH}</span>
      )}
    </div>
  );
}

function renderTopicCell(context: Readonly<CellRenderContext>): ReactNode {
  const { job, index } = context;
  return (
    <div {...cellProps('topic', index)} aria-label={`Topic: ${job.topic}`}>
      <span className="ajm-mono" title={job.topic}>{job.topic}</span>
    </div>
  );
}

function renderQueueCell(context: Readonly<CellRenderContext>): ReactNode {
  const { job, index } = context;
  return (
    <div
      {...cellProps('queue', index)}
      className="ajm-mono ajm-muted"
      aria-label={`Queue: ${job.queue ?? 'not reported'}`}
    >
      {job.queue ?? DASH}
    </div>
  );
}

function renderDurationCell(context: Readonly<CellRenderContext>): ReactNode {
  const { job, index } = context;
  const label = jobDuration(job);
  return (
    <div
      {...cellProps('duration', index)}
      className="ajm-mono ajm-table__time"
      title={job.duration ?? undefined}
      aria-label={`Duration: ${label ?? 'not reported'}`}
    >
      {label ?? DASH}
    </div>
  );
}

function renderRetriesCell(context: Readonly<CellRenderContext>): ReactNode {
  const { job, index } = context;
  return (
    <div
      {...cellProps('retries', index)}
      className="ajm-mono"
      aria-label={`Retries: ${job.retryCount}/${job.numberOfRetries}`}
    >
      {job.retryCount > 0 ? `${job.retryCount}/${job.numberOfRetries}` : <span className="ajm-muted">{DASH}</span>}
    </div>
  );
}

function renderProgressCell(context: Readonly<CellRenderContext>): ReactNode {
  const { job, index } = context;
  const note = progressNote(job);
  if (!note) {
    return (
      <div {...cellProps('progress', index)}>
        <ProgressBar
          step={job.progressStep}
          steps={job.progressSteps}
          percent={job.progressPercent}
          state={job.state}
        />
      </div>
    );
  }
  return (
    <div {...cellProps('progress', index)} aria-label={`Progress: ${note.text}`}>
      <span
        className="ajm-progress-note"
        data-state={job.state}
        title={note.title}
      >
        {note.text}
      </span>
    </div>
  );
}

function ActionsCell({ context }: Readonly<{ context: Readonly<CellRenderContext> }>): ReactNode {
  const { job, index, isActive, onAction, onOpen, capabilities } = context;
  const actionTabIndex = isActive ? 0 : -1;
  const StopIcon = ACTION_ICON.STOP;
  const RetryIcon = ACTION_ICON.RETRY;
  return (
    <div {...cellProps('actions', index)} className="ajm-table__actions">
      <div className="ajm-table__actions-group" role="group" aria-label={`Actions for ${job.topicLabel}`}>
        {canAct(job, 'STOP', capabilities) ? (
          <button
            type="button"
            className="ajm-icon-button"
            tabIndex={actionTabIndex}
            data-action="STOP"
            title="Stop job"
            aria-label={`${ACTION_LABEL.STOP} ${job.topicLabel} ${shortId(job.id)}`}
            onClick={(event) => {
              event.stopPropagation();
              onAction(job, 'STOP');
            }}
          >
            <StopIcon size={14} aria-hidden="true" />
          </button>
        ) : null}
        {canAct(job, 'RETRY', capabilities) ? (
          <button
            type="button"
            className="ajm-icon-button"
            tabIndex={actionTabIndex}
            data-action="RETRY"
            title="Retry job"
            aria-label={`${ACTION_LABEL.RETRY} ${job.topicLabel} ${shortId(job.id)}`}
            onClick={(event) => {
              event.stopPropagation();
              onAction(job, 'RETRY');
            }}
          >
            <RetryIcon size={14} aria-hidden="true" />
          </button>
        ) : null}
        <button
          type="button"
          className="ajm-icon-button"
          tabIndex={actionTabIndex}
          title="Open details"
          aria-label={`Open ${job.topicLabel} ${shortId(job.id)}`}
          onClick={(event) => {
            event.stopPropagation();
            onOpen(job);
          }}
        >
          <ArrowRight size={14} aria-hidden="true" />
        </button>
      </div>
    </div>
  );
}

function renderActionsCell(context: Readonly<CellRenderContext>): ReactNode {
  return <ActionsCell context={context} />;
}

function renderCell(id: ColumnId, context: Readonly<CellRenderContext>): ReactNode {
  switch (id) {
    case 'job':
      return renderJobCell(context);
    case 'created':
      return renderCreatedCell(context);
    case 'status':
      return renderStatusCell(context);
    case 'sling':
      return renderSlingCell(context);
    case 'topic':
      return renderTopicCell(context);
    case 'queue':
      return renderQueueCell(context);
    case 'duration':
      return renderDurationCell(context);
    case 'retries':
      return renderRetriesCell(context);
    case 'progress':
      return renderProgressCell(context);
    case 'actions':
      return renderActionsCell(context);
  }
}

interface Ghost {
  id: string;
  state: Job['state'];
  start: number;
  height: number;
}

/**
 * One virtualized row, memoized so moving focus (the active row's roving tabindex), copying an
 * id, or another unrelated table state change does not re-render every row on screen.
 */
const JobRow = memo(function JobRow({
  job,
  rowIndex,
  active,
  start,
  columns,
  capabilities,
  entering,
  changedState,
  copied,
  copyJobId,
  onOpen,
  onAction,
  onActivate,
  onKeyDown,
  measureRef,
}: Readonly<{
  job: Job;
  rowIndex: number;
  active: boolean;
  start: number;
  columns: ColumnId[];
  capabilities: Capabilities;
  entering: boolean;
  changedState: Job['state'] | undefined;
  copied: boolean;
  copyJobId: (id: string) => void;
  onOpen: (job: Job) => void;
  onAction: (job: Job, action: JobActionName) => void;
  onActivate: (rowIndex: number) => void;
  onKeyDown: (event: React.KeyboardEvent<HTMLDivElement>, index: number, job: Job) => void;
  measureRef: (node: HTMLDivElement | null) => void;
}>) {
  return (
    <div
      ref={measureRef}
      data-index={rowIndex}
      data-row-index={rowIndex}
      data-job-id={job.id}
      data-state={job.state}
      data-enter={entering ? 'true' : undefined}
      data-changed-state={changedState}
      className={[
        'ajm-table__row',
        entering ? 'ajm-table__row--enter' : '',
        changedState ? 'ajm-table__row--changed' : '',
      ].filter(Boolean).join(' ')}
      role="row"
      aria-rowindex={rowIndex + 2}
      tabIndex={active ? 0 : -1}
      style={{ transform: `translateY(${start}px)` }}
      onClick={(event) => {
        const target = event.target as HTMLElement;
        if (target.closest('[data-col="actions"]')) return;
        onOpen(job);
      }}
      onFocus={() => onActivate(rowIndex)}
      onKeyDown={(event) => onKeyDown(event, rowIndex, job)}
      aria-label={`${job.topicLabel}, ${job.state}, ${relativeTime(job.created)}`}
    >
      {columns.map((id, index) => (
        <Fragment key={id}>
          {renderCell(id, {
            job,
            rowIndex,
            index,
            isActive: active,
            copied,
            copyJobId,
            onOpen,
            onAction,
            capabilities,
          })}
        </Fragment>
      ))}
      {/* Card mode only: a zero-height line break. In grid mode it is display:none, so it never
          occupies a track and never disturbs aria-colcount. */}
      <div data-col="break" aria-hidden="true" />
    </div>
  );
});

/**
 * The job table (F3.3, F3.4, F3.5, F3.8, F4.3, F4.4).
 *
 * - The grid template is a CSS custom property built from the visible columns, so a hidden
 *   column leaves no gap. A container query collapses the row to a card below 1020 px: the job
 *   and its actions on the first line, the topic path on the second, and state/queue/updated/
 *   retries/progress on the last. The column header row is hidden there, but the grid role and
 *   a per-cell `aria-label` stay.
 * - Exactly one row element is in the tab order (roving tabindex); arrows/Home/End/PageUp/PageDown
 *   move both the active index and DOM focus, scrolling the virtualizer so the row is rendered
 *   first. Enter opens the focused row; the row's own action buttons are reachable with Tab.
 * - Rows are measured from the DOM (`measureElement`), which is what makes density and the
 *   narrow card layout re-measure instead of overlapping.
 * - A row that appears animates in; a row that leaves fades as an absolutely positioned ghost
 *   so the list never jumps; a row whose *state* changed pulses once. All three are skipped
 *   when motion is off, subtle, or the OS asked for reduced motion, and nothing animates on
 *   the first paint or on a poll that changed nothing.
 */
export const JobTable = memo(function JobTable({
  jobs,
  capabilities,
  onOpen,
  onAction,
  available,
  hasMore,
  isLoadingMore,
  onLoadMore,
  onMoveColumn,
  focusJobId,
  focusToken,
  columns,
  density,
  sort,
  order,
  onSort,
}: Readonly<{
  jobs: Job[];
  capabilities: Capabilities;
  onOpen: (job: Job) => void;
  onAction: (job: Job, action: JobActionName) => void;
  /** The server's total for the current filters — what `aria-rowcount` reports. */
  available?: number;
  hasMore?: boolean;
  isLoadingMore?: boolean;
  onLoadMore?: () => void;
  /** Reorder a middle column by dropping its header on another column's header. */
  onMoveColumn?: (from: ColumnId, to: ColumnId) => void;
  /** A row to focus (the one that was open, on the way back from a job). */
  focusJobId?: string | null;
  /**
   * Bumped by the caller on every focus request, so reopening the *same* job twice still runs the
   * repair (L2). Without it, `setRestoreJobId('A')` twice is a no-op and focus lands on `<body>`.
   */
  focusToken?: number;
  columns: ColumnId[];
  density: Density;
  /** #4: the active server sort, mirrored onto sortable headers with `aria-sort`. */
  sort?: string;
  order?: string;
  onSort?: (sort: string, order: 'asc' | 'desc') => void;
}>) {
  const scrollRef = useRef<HTMLDivElement>(null);
  const sentinelRef = useRef<HTMLDivElement>(null);
  const [activeRow, setActiveRow] = useState(0);
  const rowHeight = ROW_HEIGHT[density];
  const virtualizer = useVirtualizer({
    count: jobs.length,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => rowHeight,
    overscan: 12,
    getItemKey: (index) => jobs[index]?.id ?? index,
  });
  const grid = gridFor(columns);
  const active = jobs.length ? Math.min(activeRow, jobs.length - 1) : -1;

  /* ── F4.3/F4.4: enter, exit and state-change marks ───────────────────────── */

  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [entering, setEntering] = useState<Set<string>>(new Set());
  const [pulsing, setPulsing] = useState<Map<string, Job['state']>>(new Map());
  const [ghosts, setGhosts] = useState<Ghost[]>([]);
  const prevStates = useRef<Map<string, Job['state']> | null>(null);
  const prevIds = useRef<Set<string> | null>(null);
  /** Last rendered geometry per row, so a departing row can fade where it stood. */
  const geometry = useRef<Map<string, { start: number; height: number }>>(new Map());
  const timers = useRef<Set<number>>(new Set());
  const copyTimer = useRef<number | null>(null);

  useEffect(() => () => {
    timers.current.forEach((timer) => window.clearTimeout(timer));
    timers.current.clear();
    copyTimer.current = null;
  }, []);

  const after = (delay: number, run: () => void) => {
    let id = 0;
    id = window.setTimeout(() => {
      timers.current.delete(id);
      run();
    }, delay);
    timers.current.add(id);
  };

  useEffect(() => {
    const states = stateMap(jobs);
    const ids = new Set(states.keys());
    const before = prevStates.current;
    const beforeIds = prevIds.current;
    prevStates.current = states;
    prevIds.current = ids;
    // The first paint is not a change: nothing may flash, enter or leave.
    if (!before || !beforeIds) return;

    // Motion is decided by the resolved level, not by a prop: `data-motion` is the truth.
    if (!canAnimate()) {
      setEntering((current) => (current.size ? new Set() : current));
      setPulsing((current) => (current.size ? new Map() : current));
      setGhosts((current) => (current.length ? [] : current));
      return;
    }

    // Keyed by id *and* state, and capped: see `lib/rowmarks.ts`.
    const marks = diffRowMarks(before, jobs);
    const appeared = new Set(marks.entered);
    const changed = marks.changed;

    const departed: Ghost[] = [];
    beforeIds.forEach((id) => {
      if (ids.has(id)) return;
      const box = geometry.current.get(id);
      if (!box) return;
      const previous = before.get(id);
      if (previous !== undefined) departed.push({ id, state: previous, start: box.start, height: box.height });
    });
    // The geometry map is a cache for departing rows only; drop what is gone.
    departed.forEach((ghost) => geometry.current.delete(ghost.id));

    if (appeared.size) {
      setEntering(appeared);
      after(MOTION_MS.rowEnter, () => setEntering(new Set()));
    }
    if (changed.size) {
      // `diffRowMarks` has already dropped a batch above PULSE_CAP: fifty rows changing at once
      // is a batch transition, and the live region announces it once instead of strobing.
      setPulsing(changed);
      after(MOTION_MS.flash, () => setPulsing(new Map()));
    }
    if (departed.length) {
      setGhosts(departed.slice(0, GHOST_CAP));
      after(MOTION_MS.rowExit, () => setGhosts([]));
    }
    // `jobs` is a fresh array on every poll; the diff above is what makes that harmless.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [jobs]);

  /**
   * Reset the virtualizer's cached heights and immediately re-read the rows already on screen.
   *
   * `measure()` empties the item-size cache and re-seeds the list from `estimateSize` (56 px) —
   * it does not itself re-measure anything. The per-row `ResizeObserver` only fires when a box
   * *changes*, so rows that were already measured never report again and keep the estimate. In
   * the card layout a row is 68–104 px tall, so they overlap the rows below. Re-reading the
   * mounted rows in the same turn restores every real height before paint.
   */
  const remeasure = useCallback(() => {
    virtualizer.measure();
    const rows = scrollRef.current?.querySelectorAll<HTMLElement>('.ajm-table__row');
    rows?.forEach((row) => virtualizer.measureElement(row));
  }, [virtualizer]);

  // Density and column changes alter the real row height: re-measure rather than trust the
  // estimate. The mounting render's refs already measured every row, so skip that first pass.
  const layoutKey = useRef<string | null>(null);
  useEffect(() => {
    const next = `${columns.join(',')}|${density}`;
    if (layoutKey.current === null) {
      layoutKey.current = next;
      return;
    }
    if (layoutKey.current === next) return;
    layoutKey.current = next;
    remeasure();
  }, [columns, density, remeasure]);

  // A container resize (window, sidebar, zoom) changes the row height under the card layout.
  useEffect(() => {
    const element = scrollRef.current;
    if (!element || typeof ResizeObserver === 'undefined') return undefined;
    // One measure per frame, not one per observation: the rail's width transition fires the
    // observer on every frame, and each remeasure re-reads the whole list.
    let frame = 0;
    const observer = new ResizeObserver(() => {
      if (frame) return;
      frame = window.requestAnimationFrame(() => {
        frame = 0;
        remeasure();
      });
    });
    observer.observe(element);
    return () => {
      if (frame) window.cancelAnimationFrame(frame);
      observer.disconnect();
    };
  }, [remeasure]);

  /**
   * H1 — the sentinel.
   *
   * One `IntersectionObserver` is created for the life of the container. The loader lives in a
   * ref, so a poll that re-renders the table cannot re-arm the observer, and the sentinel is
   * observed only while there is a next page and no fetch is in flight. It fires at most once per
   * approach: it has to be *armed by a real scroll* (an observer created over a short list reports
   * an already-intersecting target immediately, which is how the whole cursor chain used to load
   * unattended), and it unobserves itself after firing.
   */
  const sentinelState = useRef({ hasMore: Boolean(hasMore), loading: Boolean(isLoadingMore), load: onLoadMore });
  sentinelState.current = { hasMore: Boolean(hasMore), loading: Boolean(isLoadingMore), load: onLoadMore };
  const armed = useRef(false);
  const observerRef = useRef<IntersectionObserver | null>(null);

  useEffect(() => {
    const sentinel = sentinelRef.current;
    const root = scrollRef.current;
    if (!sentinel || !root || typeof IntersectionObserver === 'undefined') return undefined;
    const tryLoad = () => {
      const state = sentinelState.current;
      if (!armed.current || !state.hasMore || state.loading || !state.load) return;
      armed.current = false;
      observer.unobserve(sentinel);
      state.load();
    };
    // The observer's own answer, remembered: the scroll handler needs to know whether the sentinel
    // is inside the trigger zone, and measuring it there cost two forced reflows per scroll event.
    let sentinelInZone = false;
    const observer = new IntersectionObserver(
      (entries) => {
        const entry = entries.at(-1);
        if (!entry) return;
        sentinelInZone = entry.isIntersecting;
        if (!entry.isIntersecting) {
          // Left the trigger zone: the next approach may load again.
          armed.current = true;
          return;
        }
        tryLoad();
      },
      { root, rootMargin: '200px 0px' },
    );
    observerRef.current = observer;
    const onScroll = () => {
      // A real scroll is what arms the sentinel: a mutation or a re-observe must not load a page
      // the operator did not ask for. This used to also read two `getBoundingClientRect`s per
      // scroll event — 50 forced reflows over 25 wheel steps in the 402-row trace — to decide the
      // same thing the observer's 200 px rootMargin already decides. The observer reports the
      // crossing; the scroll only arms it.
      armed.current = true;
      // A short list is already inside the trigger zone when it mounts, so the observer never
      // reports a crossing; the scroll itself is the only event that can load the next page.
      if (sentinelInZone) tryLoad();
    };
    root.addEventListener('scroll', onScroll, { passive: true });
    return () => {
      root.removeEventListener('scroll', onScroll);
      observer.disconnect();
      observerRef.current = null;
    };
  }, []);

  // Observe only while a next page exists and none is loading; never re-create the observer.
  const wantsSentinel = Boolean(hasMore) && !isLoadingMore;
  useEffect(() => {
    const observer = observerRef.current;
    const sentinel = sentinelRef.current;
    if (!observer || !sentinel) return;
    if (wantsSentinel) observer.observe(sentinel);
    else observer.unobserve(sentinel);
  }, [wantsSentinel]);

  /** Focus the row at `index`, scrolling the virtualizer so it is rendered first. */
  const focusRow = useCallback(
    (index: number) => {
      if (index < 0 || index >= jobs.length) return;
      setActiveRow(index);
      virtualizer.scrollToIndex(index, { align: 'auto' });
      window.requestAnimationFrame(() => {
        const row = scrollRef.current?.querySelector<HTMLElement>(`[data-row-index="${index}"]`);
        row?.focus({ preventScroll: true });
      });
    },
    [jobs.length, virtualizer],
  );

  // Focus repair (F3.7): the originating row gets focus back after Back, and the table's
  // roving tabindex moves with it so the next Tab leaves from that row.
  useEffect(() => {
    if (!focusJobId) return undefined;
    const index = jobs.findIndex((job) => job.id === focusJobId);
    if (index < 0) return undefined;
    setActiveRow(index);
    virtualizer.scrollToIndex(index, { align: 'auto' });
    // The list mounts fresh after the detail page, and the virtualizer needs a frame or two
    // before the row exists in the DOM. Retry briefly rather than focusing nothing.
    let frames = 0;
    let frame = 0;
    const attempt = () => {
      const row = scrollRef.current?.querySelector<HTMLElement>(`[data-row-index="${index}"]`);
      if (row) {
        row.focus({ preventScroll: true });
        return;
      }
      frames += 1;
      if (frames < 24) frame = window.requestAnimationFrame(attempt);
    };
    frame = window.requestAnimationFrame(attempt);
    return () => window.cancelAnimationFrame(frame);
    // Only react to the requested id, not to every poll that re-sends the list.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [focusJobId, focusToken]);

  // Keep the active index inside the list when a filter, a poll or a page load changes its length.
  useEffect(() => {
    if (activeRow > jobs.length - 1) setActiveRow(Math.max(0, jobs.length - 1));
  }, [activeRow, jobs.length]);

  const onRowKeyDown = useCallback((event: React.KeyboardEvent<HTMLDivElement>, index: number, job: Job) => {
    // Nested controls own their keys: Enter/Space on the open button or action buttons must not be
    // hijacked by the row shortcut.
    if (event.target !== event.currentTarget) return;
    if (isRowNavKey(event.key)) {
      const viewport = scrollRef.current?.clientHeight ?? 0;
      const next = nextRowIndex(event.key, index, jobs.length, rowsPerPage(viewport, rowHeight));
      if (next === null) return;
      event.preventDefault();
      focusRow(next);
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      onOpen(job);
    }
  }, [focusRow, jobs.length, onOpen, rowHeight]);

  const [dragColumn, setDragColumn] = useState<ColumnId | null>(null);
  const [dropColumn, setDropColumn] = useState<ColumnId | null>(null);

  const copyJobId = useCallback((id: string) => {
    void copyText(id).then((ok) => {
      if (ok) {
        setCopiedId(id);
        if (copyTimer.current !== null) {
          window.clearTimeout(copyTimer.current);
          timers.current.delete(copyTimer.current);
        }
        let timer = 0;
        timer = window.setTimeout(() => {
          timers.current.delete(timer);
          if (copyTimer.current === timer) {
            copyTimer.current = null;
            setCopiedId(null);
          }
        }, 1600);
        copyTimer.current = timer;
        timers.current.add(timer);
      }
    });
  }, []);

  const measureRow = useCallback((node: HTMLDivElement | null) => {
    virtualizer.measureElement(node);
  }, [virtualizer]);

  // H2: the header row is part of the row sequence (aria-rowindex=1), so the count includes it and
  // can never be smaller than the highest rendered index.
  const rowCount = ariaRowCount(available, jobs.length);

  return (
    <div
      id="ajm-jobs-table"
      className="ajm-table ajm-table--jobs ajm-table--reflow"
      role="grid"
      aria-label="Jobs"
      aria-rowcount={rowCount}
      aria-colcount={columns.length}
      data-density={density}
      tabIndex={-1}
      style={{ '--ajm-cols': grid, '--ajm-row-h': rowHeightVar(density) } as CSSProperties}
    >
      {/* The header lives INSIDE the scroller: the row grid is wider than the column at most
          widths once the operator picks columns, so header and body have to travel together
          horizontally — outside the scroller the header stayed put while the body slid away. */}
      <div className="ajm-table__scroll" ref={scrollRef}>
        <div className="ajm-table__header" role="row" aria-rowindex={1}>
          {columns.map((id, index) => (
            <TableHeader
              key={id}
              id={id}
              index={index}
              dragColumn={dragColumn}
              dropColumn={dropColumn}
              setDragColumn={setDragColumn}
              setDropColumn={setDropColumn}
              onMoveColumn={onMoveColumn}
              sort={sort}
              order={order}
              onSort={onSort}
            />
          ))}
        </div>
        {/* L8: `row` ownership. The scroller is presentational and the body is the row group, so a
            real AT associates aria-rowindex/aria-rowcount with the table instead of losing the rows
            inside two generic divs. */}
        <div className="ajm-table__body" role="rowgroup" style={{ height: `${virtualizer.getTotalSize()}px` }}>
          {virtualizer.getVirtualItems().map((virtualRow) => {
            const job = jobs[virtualRow.index];
            const rowIndex = virtualRow.index;
            geometry.current.set(job.id, { start: virtualRow.start, height: virtualRow.size });
            return (
              <JobRow
                key={job.id}
                job={job}
                rowIndex={rowIndex}
                active={rowIndex === active}
                start={virtualRow.start}
                columns={columns}
                capabilities={capabilities}
                entering={entering.has(job.id)}
                changedState={pulsing.get(job.id)}
                copied={copiedId === job.id}
                copyJobId={copyJobId}
                onOpen={onOpen}
                onAction={onAction}
                onActivate={setActiveRow}
                onKeyDown={onRowKeyDown}
                measureRef={measureRow}
              />
            );
          })}

          {/* F4.3: rows that left the list fade out where they stood. Absolutely positioned,
              aria-hidden and inert, so they cost no layout and are never announced. */}
          {ghosts.map((ghost) => (
            <div
              key={`ghost-${ghost.id}`}
              className="ajm-table__ghost"
              aria-hidden="true"
              data-ghost-id={ghost.id}
              style={{ transform: `translateY(${ghost.start}px)`, height: `${ghost.height}px` }}
            >
              <span className="ajm-table__ghost-title">{shortId(ghost.id)}</span>
              <StatusPill state={ghost.state} />
            </div>
          ))}
        </div>
        {/* Below the last row: the infinite-scroll trigger. Never focusable, never announced. */}
        <div ref={sentinelRef} className="ajm-table__sentinel" aria-hidden="true" />
        {isLoadingMore ? (
          <div className="ajm-table__loading" role="status" aria-live="polite">
            Loading more jobs…
          </div>
        ) : null}
      </div>
    </div>
  );
});