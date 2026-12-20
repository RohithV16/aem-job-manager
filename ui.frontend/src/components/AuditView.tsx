import { useEffect, useState } from 'react';
import { Copy, Download, RefreshCw, ShieldCheck, Trash2 } from 'lucide-react';
import type { AuditRecord, Meta } from '../api/types';
import { auditCsvUrl, downloadCsv } from '../api/client';
import { useAudit, usePurgeAudit } from '../hooks';
import { formatDate, formatDateZoned, formatDuration } from '../lib/format';
import { copyText } from '../lib/clipboard';
import {
  AUDIT_ACTIONS,
  AUDIT_OUTCOMES,
  auditActionLabel,
  auditActionTone,
  auditOutcomeLabel,
  auditOutcomeTone,
} from '../lib/auditVocabulary';
import { ConfirmDialog } from './ConfirmDialog';
import { EmptyState } from './EmptyState';

/**
 * A scrollable region has to be keyboard reachable (WCAG 2.1.1) — without focus a keyboard user
 * cannot scroll the audit table at all. The role stays rowgroup so table semantics hold; this is the
 * one case where tabIndex on a non-interactive element is the accessible choice.
 */
const SCROLL_REGION_TAB_INDEX = 0; // NOSONAR typescript:S6845 — WCAG 2.1.1 scrollable region

/**
 * The audit grid, in one place because the header and every row must resolve the same tracks.
 *
 * Two `1fr` columns size themselves from `minmax(auto, 1fr)`, so a row whose Message is long takes
 * a wider Outcome track than a row whose Message is short: 480 cells sat 32 px right of the header
 * that named them. `minmax(0, 1fr)` sizes them from the container instead. The Action track is
 * 140 px because the widest pill ("QUARANTINE_READ") measures 132 px and bled 22 px into Outcome
 * at the old 110 px.
 */


export function AuditView({
  meta,
  notify,
  onOpenJob,
}: Readonly<{
  meta: Meta;
  notify: (tone: 'success' | 'error' | 'info' | 'warning', title: string, detail?: string) => void;
  /** #3a: jump from an audit row to the job it acted on. */
  onOpenJob?: (jobId: string) => void;
}>) {
  const today = new Date();
  const weekAgo = new Date(Date.now() - 6 * 86_400_000);
  const todayIso = isoDate(today);
  const yesterdayIso = isoDate(new Date(Date.now() - 86_400_000));
  const weekAgoIso = isoDate(weekAgo);
  const [from, setFrom] = useState(weekAgoIso);
  const [to, setTo] = useState(todayIso);
  const [action, setAction] = useState('ALL');
  const [outcome, setOutcome] = useState('ALL');
  const [actor, setActor] = useState('');
  const [jobIdFilter, setJobIdFilter] = useState('');
  const [requestIdFilter, setRequestIdFilter] = useState('');
  const [limit, setLimit] = useState(500);
  const [confirmPurge, setConfirmPurge] = useState(false);
  const [purgeError, setPurgeError] = useState<string | undefined>();
  const [debouncedActor, setDebouncedActor] = useState('');
  const [debouncedJobId, setDebouncedJobId] = useState('');
  const [debouncedRequestId, setDebouncedRequestId] = useState('');
  useEffect(() => {
    const timer = window.setTimeout(() => {
      setDebouncedActor(actor.trim());
      setDebouncedJobId(jobIdFilter.trim());
      setDebouncedRequestId(requestIdFilter.trim());
    }, 300);
    return () => window.clearTimeout(timer);
  }, [actor, jobIdFilter, requestIdFilter]);

  const params = {
    from,
    to,
    action: action === 'ALL' ? undefined : action,
    outcome: outcome === 'ALL' ? undefined : outcome,
    actor: debouncedActor || undefined,
    jobId: debouncedJobId || undefined,
    requestId: debouncedRequestId || undefined,
    limit,
  };

  const applyPreset = (preset: 'today' | '24h' | '7d' | 'mine') => {
    const now = new Date();
    if (preset === 'today') {
      setFrom(isoDate(now));
      setTo(isoDate(now));
    } else if (preset === '24h') {
      setFrom(isoDate(new Date(now.getTime() - 86_400_000)));
      setTo(isoDate(now));
    } else if (preset === '7d') {
      setFrom(isoDate(new Date(now.getTime() - 6 * 86_400_000)));
      setTo(isoDate(now));
    }
    if (preset === 'mine') {
      setActor(meta.user.id);
    }
  };

  const copyRequestId = (requestId: string) => {
    void copyText(requestId).then((ok) => {
      notify(ok ? 'success' : 'error', ok ? 'Request id copied' : 'Could not copy request id');
    });
  };
  const audit = useAudit(params, meta.capabilities.canViewAudit);
  const purge = usePurgeAudit();
  // The purge endpoint refuses a non-writable console (read-only mode / no elevation) and a role
  // without `canPurgeAudit`; the control is not offered when either would refuse it.
  const canPurge = meta.capabilities.canPurgeAudit && meta.capabilities.writable;

  if (!meta.capabilities.canViewAudit) {
    return (
      <main className="ajm-main" id="ajm-main" tabIndex={-1}>
        <EmptyState
          icon={<ShieldCheck size={28} />}
          title="Audit requires the administrator role"
          message="Audit is limited to the administrator role. Ask an administrator to add your group to adminGroups in the AEM Job Manager OSGi configuration."
        />
      </main>
    );
  }

  const runPurge = () => {
    setPurgeError(undefined);
    // H7: no `days` is sent; the server applies `auditRetentionDays`, which is the number the
    // dialog states. The response's `olderThanDays` is what was actually used.
    purge.mutate(undefined, {
      onSuccess: (result) => {
        setPurgeError(undefined);
        setConfirmPurge(false);
        notify('success', 'Audit retention applied',
          `${result.removedBuckets} day buckets older than ${result.olderThanDays} days removed.`);
      },
      onError: (error: Error) => {
        setPurgeError(error.message);
        notify('error', 'Purge failed', error.message);
      },
    });
  };

  const openPurge = () => {
    setPurgeError(undefined);
    setConfirmPurge(true);
  };

  const closePurge = () => {
    setPurgeError(undefined);
    setConfirmPurge(false);
  };

  return (
    <main className="ajm-main" id="ajm-main" tabIndex={-1}>
      <div className="ajm-page-heading">
        <div>
          <h1>Audit trail</h1>
          <p>
            Writes, refusals, elevation, purge, redrive and scheduling are appended under
            /var/aem-job-manager/audit.
          </p>
          <p className="ajm-audit-note" data-audit-note="">
            Writes and refusals are recorded; successful reads are not (configurable).
          </p>
        </div>
        <div className="ajm-page-heading__actions">
          <button type="button" className="ajm-button ajm-button--secondary" onClick={() => audit.refetch()} disabled={audit.isFetching}>
            <RefreshCw size={14} className={audit.isFetching ? 'ajm-spin' : undefined} /> Refresh
          </button>
          <a className="ajm-button ajm-button--secondary"
             href={auditCsvUrl({ from, to, action: params.action, outcome: params.outcome, actor: params.actor, jobId: params.jobId, requestId: params.requestId })}
             onClick={(event) => {
               event.preventDefault();
               const url = auditCsvUrl({
                 from, to, action: params.action, outcome: params.outcome,
                 actor: params.actor, jobId: params.jobId, requestId: params.requestId,
               });
               void Promise.resolve(downloadCsv(url, 'audit.csv')).catch((error: unknown) => {
                 notify('error', 'Export failed',
                   error instanceof Error ? error.message : 'The CSV could not be exported.');
               });
             }}
          >
            <Download size={14} /> Export CSV
          </a>
          {canPurge ? (
            <button type="button" className="ajm-button ajm-button--danger-ghost" onClick={openPurge}>
              <Trash2 size={14} /> Purge retention
            </button>
          ) : null}
        </div>
      </div>

      <section className="ajm-filters ajm-filters--audit" aria-label="Audit filters">
        <div className="ajm-audit-presets">
          <span className="ajm-field__label" id="ajm-audit-presets-label">Quick ranges</span>
          <div className="ajm-segmented" role="group" aria-labelledby="ajm-audit-presets-label">
            <button
              type="button"
              className={`ajm-segment${from === todayIso && to === todayIso ? ' ajm-segment--active' : ''}`}
              aria-pressed={from === todayIso && to === todayIso}
              onClick={() => applyPreset('today')}
            >
              Today
            </button>
            <button
              type="button"
              className={`ajm-segment${from === yesterdayIso && to === todayIso ? ' ajm-segment--active' : ''}`}
              aria-pressed={from === yesterdayIso && to === todayIso}
              onClick={() => applyPreset('24h')}
            >
              Last 24 hours
            </button>
            <button
              type="button"
              className={`ajm-segment${from === weekAgoIso && to === todayIso ? ' ajm-segment--active' : ''}`}
              aria-pressed={from === weekAgoIso && to === todayIso}
              onClick={() => applyPreset('7d')}
            >
              Last 7 days
            </button>
            <button
              type="button"
              className={`ajm-segment${actor === meta.user.id ? ' ajm-segment--active' : ''}`}
              aria-pressed={actor === meta.user.id}
              onClick={() => applyPreset('mine')}
            >
              My actions
            </button>
          </div>
        </div>
        <div className="ajm-filters__row ajm-audit-filters">
          <label className="ajm-field ajm-field--inline">
            <span className="ajm-field__label">From</span>
            <input
              type="date"
              value={from}
              aria-describedby="ajm-audit-date-hint"
              onChange={(event) => setFrom(event.target.value)}
            />
          </label>
          <label className="ajm-field ajm-field--inline">
            <span className="ajm-field__label">To</span>
            <input
              type="date"
              value={to}
              aria-describedby="ajm-audit-date-hint"
              onChange={(event) => setTo(event.target.value)}
            />
          </label>
          <label className="ajm-field ajm-field--inline">
            <span className="ajm-field__label">Action</span>
            <select value={action} onChange={(event) => setAction(event.target.value)}>
              {AUDIT_ACTIONS.map((value) => (
                <option key={value} value={value}>{auditActionLabel(value)}</option>
              ))}
            </select>
          </label>
          <label className="ajm-field ajm-field--inline">
            <span className="ajm-field__label">Outcome</span>
            <select value={outcome} onChange={(event) => setOutcome(event.target.value)}>
              {AUDIT_OUTCOMES.map((value) => (
                <option key={value} value={value}>{auditOutcomeLabel(value)}</option>
              ))}
            </select>
          </label>
          <label className="ajm-field ajm-field--inline">
            <span className="ajm-field__label">Actor</span>
            <input type="text" value={actor} placeholder="user id" onChange={(event) => setActor(event.target.value)} />
          </label>
          <label className="ajm-field ajm-field--inline">
            <span className="ajm-field__label">Job id</span>
            <input type="text" value={jobIdFilter} placeholder="exact job id" onChange={(event) => setJobIdFilter(event.target.value)} />
          </label>
          <label className="ajm-field ajm-field--inline">
            <span className="ajm-field__label">Request id</span>
            <input type="text" value={requestIdFilter} placeholder="exact request id" onChange={(event) => setRequestIdFilter(event.target.value)} />
          </label>
          <label className="ajm-field ajm-field--inline">
            <span className="ajm-field__label">Limit</span>
            <select value={limit} onChange={(event) => setLimit(Number(event.target.value))}>
              <option value={100}>100</option>
              <option value={500}>500</option>
              <option value={2000}>2000</option>
            </select>
          </label>
        </div>
        <p className="ajm-hint ajm-audit-date-hint" id="ajm-audit-date-hint">
          Dates are local calendar days; timestamps below use your display time zone.
        </p>
      </section>

      {audit.error ? (
        <div className="ajm-banner ajm-banner--error" role="alert">
          <strong>Unable to read the audit trail.</strong>
          <span>{audit.error.message}</span>
        </div>
      ) : null}

      <table
        className="ajm-table ajm-table--audit"
        aria-label="Audit trail records"
      >
        <thead>
          <tr className="ajm-table__header">
            <th scope="col">Time</th>
            <th scope="col">Action</th>
            <th scope="col">Actor</th>
            <th scope="col">Job</th>
            <th scope="col">Outcome</th>
            <th scope="col">Message</th>
            <th scope="col">Duration</th>
            <th scope="col">Request</th>
          </tr>
        </thead>
        <tbody className="ajm-table__scroll ajm-table__scroll--audit" tabIndex={SCROLL_REGION_TAB_INDEX}>
          {audit.data?.records.map((record) => (
            <AuditRow key={record.id} record={record} onOpenJob={onOpenJob} onCopyRequestId={copyRequestId} />
          ))}
        </tbody>
      </table>

      <div className="ajm-table-footer" role="status" aria-live="polite" aria-atomic="true">
        <span>{audit.data ? `${audit.data.records.length} of ${audit.data.total} records` : 'Loading audit…'}</span>
        {audit.data?.truncated ? <span className="ajm-muted">Increase the limit to see older records. The CSV export is not limited by this page size.</span> : null}
      </div>

      {canPurge ? (
        <ConfirmDialog
          open={confirmPurge}
          title="Purge audit retention"
          description={`Delete audit day buckets older than the configured retention period (${meta.limits.auditRetentionDays} days). This cannot be undone.`}
          confirmLabel="Purge"
          tone="danger"
          reason=""
          onReason={() => undefined}
          requireReason={false}
          busy={purge.isPending}
          error={purgeError}
          onCancel={closePurge}
          onConfirm={runPurge}
        />
      ) : null}
    </main>
  );
}

function AuditRow({ record, onOpenJob, onCopyRequestId }: Readonly<{
  record: AuditRecord;
  onOpenJob?: (jobId: string) => void;
  onCopyRequestId?: (requestId: string) => void;
}>) {
  const created = formatDate(record.created);
  const duration = formatDuration(record.durationMs);
  const requestId = record.metadata?.requestId;
  const actionLabel = auditActionLabel(record.action);
  const actionTone = auditActionTone(record.action);
  const outcomeLabel = auditOutcomeLabel(record.outcome);
  const outcomeTone = auditOutcomeTone(record.outcome);
  return (
    <tr className="ajm-table__row ajm-table__row--static">
      <td data-col="time" title={formatDateZoned(record.created)} aria-label={`Audit time: ${created}`}>{created}</td>
      <td data-col="action" aria-label={`Audit action: ${actionLabel}`}>
        <span
          className={`ajm-action ajm-action--${record.action.toLowerCase()} ajm-action--tone-${actionTone}`}
          title={record.action}
        >
          {actionLabel}
        </span>
      </td>
      <td data-col="actor" aria-label={`Audit actor: ${record.actor}`}>{record.actor}</td>
      <td data-col="job" className="ajm-mono" aria-label={`Audit job: ${record.jobId ?? 'not recorded'}`} title={record.jobId}>
        {record.jobId && onOpenJob ? (
          <button
            type="button"
            className="ajm-link ajm-mono"
            aria-label={`Open job ${record.jobId}`}
            onClick={() => onOpenJob(record.jobId as string)}
          >
            {record.jobId}
          </button>
        ) : (
          record.jobId ?? '—'
        )}
      </td>
      <td data-col="outcome" aria-label={`Audit outcome: ${outcomeLabel}`}>
        <span
          className={`ajm-outcome ajm-outcome--${record.outcome.toLowerCase()} ajm-outcome--tone-${outcomeTone}`}
          title={record.outcome}
        >
          {outcomeLabel}
        </span>
      </td>
      <td data-col="message" aria-label={`Audit message: ${record.message ?? 'none'}`} title={record.message}>
        {record.message ?? '—'}
      </td>
      <td data-col="duration" className="ajm-mono" aria-label={`Audit duration: ${duration}`}>{duration}</td>
      {/* F6.2: the same id as the access log line, so a screenshot and a log grep agree. */}
      <td data-col="request" className="ajm-mono"
        aria-label={`Audit request id: ${requestId ?? 'not recorded'}`}
        data-request-id={requestId ?? undefined}
        title={requestId ?? 'No correlation id on this record'}>
        {requestId && onCopyRequestId ? (
          <>
            {requestId}{' '}
            <button
              type="button"
              className="ajm-icon-button"
              aria-label={`Copy request id ${requestId}`}
              title="Copy request id"
              onClick={() => onCopyRequestId(requestId)}
            >
              <Copy size={12} aria-hidden="true" />
            </button>
          </>
        ) : (
          requestId ?? '—'
        )}
      </td>
    </tr>
  );
}

function isoDate(date: Date): string {
  // Local calendar date: toISOString() is UTC and lands on "yesterday" for IST before 05:30.
  const year = date.getFullYear();
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${year}-${month}-${day}`;
}
