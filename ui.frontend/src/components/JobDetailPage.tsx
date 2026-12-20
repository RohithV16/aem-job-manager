import { useEffect, useMemo, useRef, useState } from 'react';
import type { RefObject } from 'react';
import { AlertTriangle, ArrowLeft, ChevronDown, Copy, Download, Pin, PinOff, Play, RefreshCcw, RotateCcw, Square, Trash2 } from 'lucide-react';
import type { ActionReason, Capabilities, Job, JobActionName, Phase } from '../api/types';
import { formatDate, formatDateZoned, formatDuration, shortId, stateLabel } from '../lib/format';
import { JOB_LIST_TITLE, jobDocumentTitle } from '../lib/route';
import {
  ACTION_LABEL,
  JOB_ACTIONS,
  canAct,
  reasonFor,
} from '../lib/actions';
import { StatusPill } from './StatusPill';
import { ProgressBar } from './ProgressBar';
import { EmptyState } from './EmptyState';
import { closeOpenDisclosure, dialogIsOpen } from '../lib/keyboard';
import { copyText } from '../lib/clipboard';
import { useDismissDetails } from '../lib/useDismissDetails';
import { useMenuPlacement } from '../lib/useMenuPlacement';

type Tab = 'phases' | 'logs' | 'properties';
type Action = JobActionName;

const ACTION_ICON: Record<Action, typeof Square> = {
  STOP: Square,
  RETRY: RotateCcw,
  REQUEUE: RotateCcw,
  REMOVE: Trash2,
};

const PHASE_TONE: Record<Phase['status'], string> = {
  COMPLETED: 'success',
  IN_PROGRESS: 'active',
  FAILED: 'danger',
  PENDING: 'muted',
};

function phaseTitle(phase: Phase): string {
  return phase.detail || phase.message || `Step ${phase.number}`;
}

/**
 * F11: the one verb this state is asking for. A failed job wants Retry; a live one wants Stop;
 * anything else falls back to the first residual verb. Remove is never primary — it destroys the
 * record and only ever belongs behind the overflow.
 */
function primaryAction(job: Job, available: Action[]): Action | undefined {
  const inline = available.filter((next) => next !== 'REMOVE');
  if (job.state === 'FAILED' && inline.includes('RETRY')) return 'RETRY';
  const live = job.state === 'ACTIVE' || job.state === 'QUEUED';
  if (live && inline.includes('STOP')) return 'STOP';
  return inline[0];
}

/** Everything except the primary reads as secondary; Stop keeps its danger fill when it leads. */
function actionTone(action: Action, primary?: Action): string {
  if (action !== primary) return ' ajm-button--secondary';
  return action === 'STOP' ? ' ajm-button--danger' : ' ajm-button--primary';
}

/** The clause that explains a refusal, so the note names its subject instead of saying "this". */
function refusalClause(job: Job, reason?: ActionReason): string {
  switch (reason) {
    case 'STATE_NOT_STOPPABLE':
      return job.terminal ? 'the job has already finished' : 'the job is not running right now';
    case 'TERMINAL':
      return 'the job has to finish first';
    case 'RETRIES_EXHAUSTED':
      return 'the retry budget is spent';
    case 'OOTB_PROTECTED':
      return 'out-of-the-box jobs are protected';
    case 'READ_ONLY':
      return 'the console is in read-only mode';
    case 'ROLE_TOO_LOW':
      return 'your role is too low for it';
    case 'ACTION_DISABLED':
      return 'this console has it switched off';
    case 'RERUN_NOT_ALLOWED':
      return 're-runs are not enabled here';
    case 'QUEUE_SUSPENDED':
      return 'the queue is suspended';
    case 'UNKNOWN_STATE':
      return 'its state could not be read';
    case 'NOT_FOUND':
      return 'the job is no longer available';
    case 'TOPIC_NOT_PERMITTED':
      return 'this job is outside your topic scope';
    default:
      return 'this job does not offer it';
  }
}

/** The primary first, then the residual verbs; Remove is left for the overflow. */
function orderedInline(available: Action[], primary?: Action): Action[] {
  const inline = available.filter((next) => next !== 'REMOVE');
  if (!primary) return inline;
  const rest = inline.filter((next) => next !== primary);
  return [primary, ...rest];
}

/** "Stop isn't available — the job has already finished": subject, verdict, reason. */
function refusalText(job: Job, action: Action, reason?: ActionReason): string {
  return `${ACTION_LABEL[action]} isn't available — ${refusalClause(job, reason)}`;
}

/**
 * Why the action bar has no verbs. In read-only mode every verb is refused for the same reason, and
 * a bar that offers only "Back" and "More" reads as broken until someone opens the menu to find out
 * the console is simply not writable — so say it where the buttons would have been.
 */
function noticeText(readOnlyOnly: boolean): string {
  return readOnlyOnly
    ? 'Read-only mode — actions unavailable'
    : 'No actions available for this job';
}

function missingMessage(jobId: string | undefined, error: string | undefined): string {
  const errorDetail = error ? ` (${error})` : '';
  if (jobId) {
    return `Nothing in the job history matches “${shortId(jobId)}”. It may have been removed, or it has fallen outside the retained window.${errorDetail}`;
  }
  return `The linked job could not be opened.${errorDetail}`;
}

function progressText(job: Job): string {
  if (job.progressSteps > 0) return `${job.progressStep} of ${job.progressSteps} steps`;
  if (job.state === 'ACTIVE') return 'No step count reported by this job';
  return stateLabel(job.state);
}

function detailTabTarget(key: string, eventKey: string): Tab | null {
  const order: Tab[] = ['phases', 'logs', 'properties'];
  const index = order.indexOf(key as Tab);
  if (eventKey === 'ArrowRight') return order[(index + 1) % order.length];
  if (eventKey === 'ArrowLeft') return order[(index - 1 + order.length) % order.length];
  if (eventKey === 'Home') return order[0];
  if (eventKey === 'End') return order.at(-1) ?? null;
  return null;
}

function JobMissingState({
  job,
  loading,
  missing,
  jobId,
  error,
  busy,
  onBack,
  onRefresh,
}: Readonly<{
  job: Job | undefined;
  loading: boolean;
  missing: boolean | undefined;
  jobId: string | undefined;
  error: string | undefined;
  busy: boolean | undefined;
  onBack: () => void;
  onRefresh: () => void;
}>) {
  if (job) return null;
  if (loading) {
    return <p className="ajm-jobdetail__loading">Loading job…</p>;
  }
  if (missing) {
    return (
      <EmptyState
        icon={<AlertTriangle size={22} aria-hidden />}
        title="This job is no longer available"
        message={missingMessage(jobId, error)}
        action={
          <>
            <button type="button" className="ajm-button ajm-button--primary" onClick={onBack}>
              <ArrowLeft size={14} aria-hidden /> Back to jobs
            </button>
            <button
              type="button"
              className="ajm-button ajm-button--ghost"
              onClick={onRefresh}
              disabled={busy}
            >
              <RefreshCcw size={14} aria-hidden /> {busy ? 'Retrying…' : 'Retry'}
            </button>
          </>
        }
      />
    );
  }
  if (error) {
    return (
      <EmptyState
        icon={<AlertTriangle size={22} aria-hidden />}
        title="Job details could not be loaded"
        message={error}
        action={
          <>
            <button type="button" className="ajm-button ajm-button--primary" onClick={onRefresh}
              disabled={busy}>
              <RefreshCcw size={14} aria-hidden /> {busy ? 'Retrying…' : 'Retry'}
            </button>
            <button type="button" className="ajm-button ajm-button--ghost" onClick={onBack}>
              <ArrowLeft size={14} aria-hidden /> Back to jobs
            </button>
          </>
        }
      />
    );
  }
  return null;
}

function JobPinButton({
  job,
  pinned,
  onTogglePin,
}: Readonly<{
  job: Job | undefined;
  pinned: boolean;
  onTogglePin?: (job: Job) => void;
}>) {
  if (!job || !onTogglePin) return null;
  return (
    <button
      type="button"
      className="ajm-icon-button"
      aria-pressed={pinned}
      aria-label={pinned ? `Unpin ${job.topicLabel}` : `Pin ${job.topicLabel}`}
      title={pinned ? 'Unpin this job (this browser)' : 'Pin this job (this browser)'}
      onClick={() => onTogglePin(job)}
    >
      {pinned ? <PinOff size={15} aria-hidden /> : <Pin size={15} aria-hidden />}
    </button>
  );
}

function JobInlineActions({
  job,
  inlineActions,
  primary,
  onAction,
}: Readonly<{
  job: Job | undefined;
  inlineActions: Action[];
  primary: Action | undefined;
  onAction: (job: Job, action: Action) => void;
}>) {
  return (
    <>
      {inlineActions.map((next) => {
        const Icon = ACTION_ICON[next];
        return (
          <button
            key={next}
            type="button"
            className={`ajm-button${actionTone(next, primary)}`}
            data-action={next}
            data-primary={next === primary ? 'true' : undefined}
            title={`${ACTION_LABEL[next]} this job`}
            onClick={() => job && onAction(job, next)}
          >
            <Icon size={14} aria-hidden /> {ACTION_LABEL[next]}
          </button>
        );
      })}
    </>
  );
}

function JobOverflowMenu({
  job,
  hiddenCount,
  refusals,
  overflowActions,
  moreRef,
  onTriggerSimilar,
  onAction,
}: Readonly<{
  job: Job | undefined;
  hiddenCount: number;
  refusals: Array<{ action: Action; reason?: ActionReason; text: string }>;
  overflowActions: Action[];
  moreRef: RefObject<HTMLDetailsElement | null>;
  onTriggerSimilar?: (jobId: string) => void;
  onAction: (job: Job, action: Action) => void;
}>) {
  if (hiddenCount === 0) return null;
  return (
    <details className="ajm-menu ajm-jobdetail__more" data-blocked-actions={refusals.map((item) => item.action).join(',')} ref={moreRef}>
      <summary className="ajm-menu__summary" aria-label={`More actions (${hiddenCount})`}>
        More <ChevronDown size={14} className="ajm-chevron" aria-hidden />
      </summary>
      <div className="ajm-menu__body ajm-jobdetail__more-body">
        <div className="ajm-jobdetail__more-body-actions">
          {job && onTriggerSimilar ? (
            <button
              type="button"
              className="ajm-button ajm-button--ghost"
              data-action="TRIGGER_SIMILAR"
              title="Open the Trigger dashboard with this job's parameters"
              onClick={() => onTriggerSimilar(job.id)}
            >
              <Play size={14} aria-hidden /> Trigger new job with same params
            </button>
          ) : null}
          {overflowActions.map((next) => {
            const Icon = ACTION_ICON[next];
            return (
              <button
                key={next}
                type="button"
                className="ajm-button ajm-button--danger-ghost"
                data-action={next}
                title={`${ACTION_LABEL[next]} this job`}
                onClick={() => job && onAction(job, next)}
              >
                <Icon size={14} aria-hidden /> {ACTION_LABEL[next]}
              </button>
            );
          })}
        </div>
        {refusals.length > 0 ? (
          <div className="ajm-jobdetail__refusals">
            {refusals.map((item) => (
              <p key={item.action} className="ajm-jobdetail__refusal" data-blocked-action={item.action}>
                {item.text}
              </p>
            ))}
          </div>
        ) : null}
      </div>
    </details>
  );
}

function JobActionBar({
  job,
  loading,
  pinned,
  inlineActions,
  overflowActions,
  refusals,
  hiddenCount,
  readOnlyOnly,
  primary,
  moreRef,
  onBack,
  onTogglePin,
  onRefresh,
  onAction,
  onTriggerSimilar,
}: Readonly<{
  job: Job | undefined;
  loading: boolean;
  pinned: boolean;
  inlineActions: Action[];
  overflowActions: Action[];
  refusals: Array<{ action: Action; reason?: ActionReason; text: string }>;
  hiddenCount: number;
  readOnlyOnly: boolean;
  primary: Action | undefined;
  moreRef: RefObject<HTMLDetailsElement | null>;
  onBack: () => void;
  onTogglePin?: (job: Job) => void;
  onRefresh: () => void;
  onAction: (job: Job, action: Action) => void;
  onTriggerSimilar?: (jobId: string) => void;
}>) {
  return (
    <div className="ajm-jobdetail__bar">
      <button type="button" className="ajm-button ajm-button--ghost" onClick={onBack} data-autofocus>
        <ArrowLeft size={15} aria-hidden /> Back to jobs
      </button>
      <div className="ajm-jobdetail__bar-actions">
        {inlineActions.length === 0 && refusals.length > 0 ? (
          <span
            className="ajm-readonly ajm-jobdetail__notice"
            data-actions-unavailable={readOnlyOnly ? 'read-only' : 'blocked'}
          >
            {noticeText(readOnlyOnly)}
          </span>
        ) : null}
        <JobPinButton job={job} pinned={pinned} onTogglePin={onTogglePin} />
        <button
          type="button"
          className={`ajm-icon-button${loading ? ' ajm-icon-button--spin' : ''}`}
          onClick={onRefresh}
          disabled={loading}
          aria-label={loading ? 'Refreshing job' : 'Refresh job'}
          title={loading ? 'Refreshing…' : 'Refresh job'}
        >
          <RefreshCcw size={15} aria-hidden />
        </button>
        <JobInlineActions job={job} inlineActions={inlineActions} primary={primary} onAction={onAction} />
        <JobOverflowMenu
          job={job}
          hiddenCount={hiddenCount}
          refusals={refusals}
          overflowActions={overflowActions}
          moreRef={moreRef}
          onTriggerSimilar={onTriggerSimilar}
          onAction={onAction}
        />
      </div>
    </div>
  );
}

function JobDetailHeader({
  job,
  embedded,
  onOpenJob,
  copy,
}: Readonly<{
  job: Job;
  embedded: boolean;
  onOpenJob: (jobId: string) => void;
  copy: (value: string, what: string) => Promise<void>;
}>) {
  const Head = embedded ? 'div' : 'header';
  return (
    <Head className="ajm-jobdetail__head">
        <div className="ajm-jobdetail__eyebrow">
          <StatusPill state={job.state} />
          {job.slingState && job.slingState !== job.state ? (
            <span className="ajm-chip ajm-chip--rawstate" title={`Raw Sling state ${job.slingState}`}>
              Sling · {stateLabel(job.slingState)}
            </span>
          ) : null}
          <button
            type="button"
            className="ajm-jobdetail__id"
            title={`Copy job id ${job.id}`}
            onClick={() => copy(job.id, 'Job id')}
          >
            {shortId(job.id)} <Copy size={12} aria-hidden />
          </button>
        </div>
        <h1>{job.topicLabel || job.topic}</h1>
        <p className="ajm-jobdetail__topic ajm-mono">{job.topic}</p>
        <p className="ajm-jobdetail__instances ajm-mono ajm-muted" data-instances="">
          created on {job.createdInstance ?? 'an unrecorded instance'}
          {job.targetInstance
            ? ` · assigned to ${job.targetInstance}`
            : ' · not pinned to an instance'}
        </p>
        {job.orphaned ? (
          <div className="ajm-banner ajm-banner--warning" role="status" aria-live="polite" data-orphaned="true">
            <AlertTriangle size={16} />
            <div>
              <strong>This job&apos;s instance is no longer registered</strong>
              <span>
                {job.targetInstance ?? job.createdInstance} has not written a heartbeat in the last
                30 minutes. Sling will reassign the job; this flag is an observation, not an action.
              </span>
            </div>
          </div>
        ) : null}
        {job.requeuedFrom ? (
          <p className="ajm-jobdetail__lineage">
            Requeued from{' '}
            <button type="button" className="ajm-link ajm-mono" onClick={() => onOpenJob(job.requeuedFrom as string)}>
              {shortId(job.requeuedFrom)}
            </button>
            {job.requeuedBy ? ` by ${job.requeuedBy}` : ''}
            {job.requeuedAt ? ` · ${formatDate(job.requeuedAt)}` : ''}
            {job.rootJobId && job.rootJobId !== job.requeuedFrom ? (
              <>
                {' '}· root{' '}
                <button type="button" className="ajm-link ajm-mono" onClick={() => onOpenJob(job.rootJobId as string)}>
                  {shortId(job.rootJobId)}
                </button>
              </>
            ) : null}
          </p>
        ) : null}
        {job.requeuedAs ? (
          <p className="ajm-jobdetail__lineage">
            Requeued as{' '}
            <button type="button" className="ajm-link ajm-mono" onClick={() => onOpenJob(job.requeuedAs as string)}>
              {shortId(job.requeuedAs)}
            </button>
          </p>
        ) : null}
    </Head>
  );
}

function QueueWarning({ job }: Readonly<{ job: Job }>) {
  if (job.terminal || job.state !== 'QUEUED' || !job.queueState) return null;
  if (!job.queueState.suspended && !job.queueState.noHandler && !job.queueState.explanation) return null;
  return (
    <div className="ajm-banner ajm-banner--warning" role="status" aria-live="polite" data-queue-state={job.queueState.name}>
      <AlertTriangle size={16} />
      <div>
        <strong>Not processing now</strong>
        <span>{job.queueState.explanation ?? 'The queue is not processing this job.'}</span>
        <span className="ajm-muted">
          Queue {job.queueState.name} · {job.queueState.pending} pending · {job.queueState.active} active
          {job.queueState.maxParallel ? ` · max ${job.queueState.maxParallel} parallel` : ''}
          {job.queueState.maxRetries ? ` · ${job.queueState.maxRetries} retries` : ''}
          {job.targetInstance ? ` · assigned to ${job.targetInstance}` : ''}
        </span>
      </div>
    </div>
  );
}

function JobProgress({ job }: Readonly<{ job: Job }>) {
  return (
    <div className="ajm-jobdetail__progress">
      <ProgressBar step={job.progressStep} steps={job.progressSteps} percent={job.progressPercent} state={job.state} label="Job progress" />
      <span className="ajm-muted">{progressText(job)}</span>
      {job.progressEta ? <span className="ajm-muted">ETA {formatDate(job.progressEta)}</span> : null}
    </div>
  );
}

function PhasesTabPanel({ phases }: Readonly<{ phases: Phase[] }>) {
  if (phases.length === 0) {
    return (
      <EmptyState
        title="No phases recorded"
        message="This job does not report a progress step count or Phase N: markers, so there is nothing to break down."
      />
    );
  }
  return (
    <ol className="ajm-phase-cards">
      {phases.map((phase) => (
        <li key={phase.number} className={`ajm-phase-card ajm-phase-card--${PHASE_TONE[phase.status]}`}>
          <span className="ajm-phase-card__index">{phase.number}</span>
          <div className="ajm-phase-card__body">
            <strong>{phaseTitle(phase)}</strong>
            {phase.message && phase.message !== phaseTitle(phase) ? (
              <span className="ajm-phase-card__message">{phase.message}</span>
            ) : null}
          </div>
          <span className={`ajm-phase-card__status ajm-phase-card__status--${PHASE_TONE[phase.status]}`}>
            {phase.status.replace('_', ' ').toLowerCase()}
          </span>
        </li>
      ))}
    </ol>
  );
}

function LogsTabPanel({
  logs,
  downloadLog,
  copy,
}: Readonly<{
  logs: string[];
  downloadLog: () => void;
  copy: (value: string, what: string) => Promise<void>;
}>) {
  if (logs.length === 0) {
    return <EmptyState title="No progress log" message="This job did not write any progress log lines." />;
  }
  return (
    <>
      <div className="ajm-jobdetail__panel-actions">
        <button type="button" className="ajm-button ajm-button--ghost" onClick={downloadLog}>
          <Download size={14} aria-hidden /> Download log
        </button>
        <button
          type="button"
          className="ajm-button ajm-button--ghost"
          onClick={() => copy(logs.join('\n'), 'Log')}
        >
          <Copy size={14} aria-hidden /> Copy log
        </button>
      </div>
      <pre className="ajm-logbox ajm-logbox--tall">{logs.join('\n')}</pre>
    </>
  );
}

function PropertiesTabPanel({ properties }: Readonly<{ properties: Array<[string, string]> }>) {
  if (properties.length === 0) {
    return <EmptyState title="No properties" message="This job carries no readable properties." />;
  }
  return (
    <table className="ajm-props">
      <tbody>
        {properties.map(([key, value]) => (
          <tr key={key}>
            <th scope="row">{key}</th>
            <td className="ajm-mono">{value}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

function JobTabPanel({
  tab,
  phases,
  logs,
  properties,
  downloadLog,
  copy,
}: Readonly<{
  tab: Tab;
  phases: Phase[];
  logs: string[];
  properties: Array<[string, string]>;
  downloadLog: () => void;
  copy: (value: string, what: string) => Promise<void>;
}>) {
  if (tab === 'phases') return <PhasesTabPanel phases={phases} />;
  if (tab === 'logs') return <LogsTabPanel logs={logs} downloadLog={downloadLog} copy={copy} />;
  return <PropertiesTabPanel properties={properties} />;
}

function JobDetailTabs({
  tab,
  setTab,
  phases,
  logs,
  properties,
  downloadLog,
  copy,
}: Readonly<{
  tab: Tab;
  setTab: (tab: Tab) => void;
  phases: Phase[];
  logs: string[];
  properties: Array<[string, string]>;
  downloadLog: () => void;
  copy: (value: string, what: string) => Promise<void>;
}>) {
  return (
    <section className="ajm-jobdetail__main" aria-label="Job details">
      <div className="ajm-tabs ajm-tabs--detail" role="tablist" aria-label="Job detail sections">
        {(
          [
            ['phases', 'Phases', phases.length],
            ['logs', 'Logs', logs.length],
            ['properties', 'Properties', properties.length],
          ] as Array<[Tab, string, number]>
        ).map(([key, label, count]) => (
          <button
            key={key}
            type="button"
            role="tab"
            id={`ajm-detail-tab-${key}`}
            aria-selected={tab === key}
            aria-controls={tab === key ? `ajm-detail-panel-${key}` : undefined}
            tabIndex={tab === key ? 0 : -1}
            className={`ajm-tab${tab === key ? ' ajm-tab--active' : ''}`}
            onClick={() => setTab(key)}
            onKeyDown={(event) => {
              const target = detailTabTarget(key, event.key);
              if (!target) return;
              event.preventDefault();
              setTab(target);
              document.getElementById(`ajm-detail-tab-${target}`)?.focus();
            }}
          >
            {label} <span className="ajm-tab__count">{count}</span>
          </button>
        ))}
      </div>

      <div
        className="ajm-jobdetail__panel"
        role="tabpanel"
        id={`ajm-detail-panel-${tab}`}
        aria-labelledby={`ajm-detail-tab-${tab}`}
      >
        <JobTabPanel
          tab={tab}
          phases={phases}
          logs={logs}
          properties={properties}
          downloadLog={downloadLog}
          copy={copy}
        />
      </div>
    </section>
  );
}

function JobMetadata({
  job,
  onShowTopicJobs,
}: Readonly<{
  job: Job;
  onShowTopicJobs?: (topic: string, succeededOnly: boolean) => void;
}>) {
  const progressTextValue = job.progressPercent === undefined || job.progressPercent === null
    ? '—'
    : `${job.progressPercent}%`;
  return (
    <aside className="ajm-jobdetail__side" aria-label="Job metadata">
      <h2>Metadata</h2>
      <dl className="ajm-kv">
        <div><dt>State</dt><dd>{stateLabel(job.state)}</dd></div>
        <div><dt>Queue</dt><dd>{job.queue || '—'}</dd></div>
        <div><dt>Created</dt><dd title={formatDateZoned(job.created)}>{formatDate(job.created)}</dd></div>
        <div><dt>Started</dt><dd title={formatDateZoned(job.started)}>{formatDate(job.started)}</dd></div>
        <div><dt>Finished</dt><dd title={formatDateZoned(job.finished)}>{formatDate(job.finished)}</dd></div>
        <div><dt>Duration</dt><dd>{job.duration || formatDuration(job.durationMs)}</dd></div>
        <div><dt>Retries</dt><dd>{job.retryCount} of {job.numberOfRetries}</dd></div>
        <div><dt>Progress</dt><dd>{progressTextValue}</dd></div>
        <div><dt>Job id</dt><dd className="ajm-mono ajm-jobdetail__jid" title={job.id}>{shortId(job.id)}</dd></div>
      </dl>
      {job.resultMessage ? (
        <>
          <h2>Result</h2>
          <p className="ajm-jobdetail__result">{job.resultMessage}</p>
        </>
      ) : null}
      {onShowTopicJobs && job.topic ? (
        <>
          <h2>Related</h2>
          <div className="ajm-jobdetail__related">
            <button
              type="button"
              className="ajm-link"
              onClick={() => onShowTopicJobs(job.topic, false)}
            >
              Recent jobs on this topic
            </button>
            <button
              type="button"
              className="ajm-link"
              onClick={() => onShowTopicJobs(job.topic, true)}
            >
              Last successful run on this topic
            </button>
            <p className="ajm-muted">Within the retained history window.</p>
          </div>
        </>
      ) : null}
    </aside>
  );
}

export function JobDetailPage({
  jobId,
  job,
  loading,
  busy,
  missing,
  error,
  capabilities,
  onBack,
  onOpenJob,
  onAction,
  onRefresh,
  onNotify,
  pinned = false,
  onTogglePin,
  onTriggerSimilar,
  onShowTopicJobs,
  embedded = false,
}: Readonly<{
  /** The id from the route (`?job=`); shown when the job cannot be resolved. */
  jobId?: string;
  job?: Job;
  loading: boolean;
  /** A refresh is in flight (the retry button reports it). */
  busy?: boolean;
  /** The query settled without a job: unknown, expired or removed. */
  missing?: boolean;
  error?: string;
  capabilities: Capabilities;
  onBack: () => void;
  /** F2.1: open the other end of a lineage link without leaving the console. */
  onOpenJob: (jobId: string) => void;
  onAction: (job: Job, action: Action) => void;
  onRefresh: () => void;
  onNotify: (tone: 'success' | 'error' | 'info', title: string, detail?: string) => void;
  /** #10: whether this job is pinned on this browser, and the toggle for it. */
  pinned?: boolean;
  onTogglePin?: (job: Job) => void;
  /** #13: leave for the Trigger dashboard prefilled from this job's parameters. */
  onTriggerSimilar?: (jobId: string) => void;
  /** #6a: land on the list filtered to this job's topic (optionally only its successes). */
  onShowTopicJobs?: (topic: string, succeededOnly: boolean) => void;
  /**
   * Rendered inside the popup rather than as the route's page. A `<main>` cannot be nested in the
   * list's `<main>`, and there is already a page landmark on screen.
   */
  embedded?: boolean;
}>) {
  const [tab, setTab] = useState<Tab>('phases');
  /** A `<main>` cannot nest inside the list's `<main>`; the popup gets a plain container. */
  const Wrapper = (embedded ? 'div' : 'main') as 'div';
  /**
   * The list's title, captured on the way in and put back on the way out.
   */
  const previousTitle = useRef(document.title);
  /** The "More actions" menu: a click outside it dismisses it, like the topbar popovers. */
  const moreRef = useRef<HTMLDetailsElement>(null);
  useDismissDetails(moreRef);
  // Inside the dialog the panel can still overhang a phone viewport; pin it like the topbar menus.
  useMenuPlacement(moreRef);

  useEffect(() => () => {
    document.title = previousTitle.current;
  }, []);

  // Entering the detail moves focus to the way out, so a keyboard user is never
  // left on the list the route has just replaced. The button carries `data-autofocus`.
  useEffect(() => {
    const back = document.querySelector<HTMLElement>('.ajm-jobdetail [data-autofocus]');
    back?.focus({ preventScroll: true });
  }, [jobId]);

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      // Capture, not bubble: the AEM shell binds a body-level keydown handler that stops the
      // event before it reaches `document`, so a bubble-bound listener never fired and Escape
      // did nothing on this page. Capture runs ahead of the shell, so anything already open has
      // to be checked first: a confirm dialog, the job popup, the command palette, or the shell's
      // own Coral dialog (mounted permanently — only `open` means it is showing).
      if (dialogIsOpen()) return;
      // A menu opened inside the detail is shallower than the detail itself: close it and keep the
      // page. Claim the key so the popup's own handler does not close on the same press.
      if (closeOpenDisclosure(document.querySelector('.ajm-jobdetail'))) {
        event.preventDefault();
        event.stopPropagation();
        return;
      }
      onBack();
    };
    document.addEventListener('keydown', onKey, true);
    return () => document.removeEventListener('keydown', onKey, true);
  }, [onBack]);

  useEffect(() => {
    if (job?.topicLabel) document.title = jobDocumentTitle(job.topicLabel);
    else if (missing) document.title = 'Job not available · AEM Job Manager';
    else document.title = JOB_LIST_TITLE;
  }, [job?.topicLabel, missing]);

  const phases = job?.phases ?? [];
  const logs = job?.progressLog ?? [];
  const properties = useMemo(
    () => Object.entries(job?.properties ?? {}).sort(([a], [b]) => a.localeCompare(b)),
    [job?.properties],
  );

  // Every affordance comes from the server's matrix; the capability check stays as the second
  // gate so a viewer never sees a button their request would be refused for.
  const available = job ? JOB_ACTIONS.filter((next) => canAct(job, next, capabilities)) : [];
  const blocked = job ? JOB_ACTIONS.filter((next) => !canAct(job, next, capabilities)) : [];
  const primary = job ? primaryAction(job, available) : undefined;
  const inlineActions = orderedInline(available, primary);
  const overflowActions = available.filter((next) => next === 'REMOVE');
  // F12: every refusal names the verb it belongs to, and sits in the menu that would have held
  // that verb — never as a subjectless grey note under a row of enabled buttons.
  const refusals = job
    ? blocked.map((next) => {
        const reason = reasonFor(job, next, capabilities);
        return { action: next, reason, text: refusalText(job, next, reason) };
      })
    : [];
  const hiddenCount = overflowActions.length + refusals.length
    + (onTriggerSimilar && job ? 1 : 0);
  // Every verb refused for the same single cause; the bar can then name the cause instead of
  // making the operator open the menu to discover it.
  const readOnlyOnly = refusals.length > 0 && refusals.every((item) => item.reason === 'READ_ONLY');

  const copy = async (value: string, what: string) => {
    const ok = await copyText(value);
    onNotify(ok ? 'success' : 'error', ok ? `${what} copied` : `Could not copy ${what.toLowerCase()}`);
  };

  const downloadLog = () => {
    if (!job) return;
    const blob = new Blob([logs.join('\n')], { type: 'text/plain' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = `job-${shortId(job.id)}-log.txt`;
    link.click();
    URL.revokeObjectURL(url);
  };

  return (
    <Wrapper
      className="ajm-main ajm-jobdetail"
      id={embedded ? undefined : 'ajm-main'}
      tabIndex={-1}
      data-surface={embedded ? 'popup' : 'page'}
    >
      <JobActionBar
        job={job}
        loading={loading}
        pinned={pinned}
        inlineActions={inlineActions}
        overflowActions={overflowActions}
        refusals={refusals}
        hiddenCount={hiddenCount}
        readOnlyOnly={readOnlyOnly}
        primary={primary}
        moreRef={moreRef}
        onBack={onBack}
        onTogglePin={onTogglePin}
        onRefresh={onRefresh}
        onAction={onAction}
        onTriggerSimilar={onTriggerSimilar}
      />
      {error && job ? (
        <div className="ajm-banner ajm-banner--error" role="alert">
          {error}
        </div>
      ) : null}

      <JobMissingState
        job={job}
        loading={loading}
        missing={missing}
        jobId={jobId}
        error={error}
        busy={busy}
        onBack={onBack}
        onRefresh={onRefresh}
      />
      {job ? (
        <>
          <JobDetailHeader
            job={job}
            embedded={embedded}
            onOpenJob={onOpenJob}
            copy={copy}
          />


          <QueueWarning job={job} />
          <JobProgress job={job} />
          <div className="ajm-jobdetail__layout">
            <JobDetailTabs
              tab={tab}
              setTab={setTab}
              phases={phases}
              logs={logs}
              properties={properties}
              downloadLog={downloadLog}
              copy={copy}
            />


            <JobMetadata job={job} onShowTopicJobs={onShowTopicJobs} />

          </div>
        </>
      ) : null}
    </Wrapper>
  );
}
