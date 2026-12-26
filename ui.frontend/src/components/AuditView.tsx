import { useEffect, useState } from 'react';
import { Copy, Download, RefreshCw, ShieldCheck } from 'lucide-react';
import type { AuditRecord, Meta } from '../api/types';
import { auditCsvUrl, downloadCsv } from '../api/client';
import { useAudit } from '../hooks';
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
 * 140 px because the widest action pill measured 132 px and bled 22 px into Outcome
 * at the old 110 px.
 */


export function AuditView({
  meta,
  notify,
  onOpenJob,
}: Readonly<{
  meta: Meta;
  notify: (tone: 'success' | 'error' | 'info' | 'warning', title: string, detail?: string) => void;
/** jump from an audit row to the job it acted on. */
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
  const [user, setUser] = useState('');
  const [jobIdFilter, setJobIdFilter] = useState('');
  const [requestIdFilter, setRequestIdFilter] = useState('');
  const [limit, setLimit] = useState(500);
  /** render at most AUDIT_PAGE_SIZE rows at once even when the API returns up to 2000. */
  const AUDIT_PAGE_SIZE = 50;
  const [auditPage, setAuditPage] = useState(0);
  const [debouncedUser, setDebouncedUser] = useState('');
  const [debouncedJobId, setDebouncedJobId] = useState('');
  const [debouncedRequestId, setDebouncedRequestId] = useState('');
  useEffect(() => {
    const timer = window.setTimeout(() => {
      setDebouncedUser(user.trim());
      setDebouncedJobId(jobIdFilter.trim());
      setDebouncedRequestId(requestIdFilter.trim());
    }, 300);
    return () => window.clearTimeout(timer);
  }, [user, jobIdFilter, requestIdFilter]);

  const params = {
    from,
    to,
    action: action === 'ALL' ? undefined : action,
    outcome: outcome === 'ALL' ? undefined : outcome,
    user: debouncedUser || undefined,
    jobId: debouncedJobId || undefined,
    requestId: debouncedRequestId || undefined,
    limit,
  };
  const paramsKey = JSON.stringify(params);
  const audit = useAudit(params, meta.capabilities.canViewAudit);
  useEffect(() => {
    setAuditPage(0);
  }, [paramsKey]);
  const auditRecords = audit.data?.records ?? [];
  const auditPageCount = Math.max(1, Math.ceil(auditRecords.length / AUDIT_PAGE_SIZE));
  const currentAuditPage = Math.min(auditPage, auditPageCount - 1);
  const visibleRecords = auditRecords.slice(
    currentAuditPage * AUDIT_PAGE_SIZE,
    (currentAuditPage + 1) * AUDIT_PAGE_SIZE,
  );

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
      setUser((current) => (current === meta.user.id ? '' : meta.user.id));
    }
  };

  const copyRequestId = (requestId: string) => {
    void copyText(requestId).then((ok) => {
      notify(ok ? 'success' : 'error', ok ? 'Request id copied' : 'Could not copy request id');
    });
  };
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

  return (
    <main className="ajm-main" id="ajm-main" tabIndex={-1}>
      <div className="ajm-page-heading">
        <div>
          <h1>Audit trail</h1>
          <p>
            Writes, refusals, elevation, purge, redrive and scheduling are appended under
            /var/aem-job-manager/audit. Retention is purged only by the nightly scheduled job.
          </p>
          <p className="ajm-audit-note" data-audit-note="">
            Writes that pass the gateway and job-action refusals are recorded; pre-audit gateway refusals and successful reads are not.
          </p>
        </div>
        <div className="ajm-page-heading__actions">
          <button type="button" className="ajm-button ajm-button--secondary" onClick={() => audit.refetch()} disabled={audit.isFetching}>
            <RefreshCw size={14} className={audit.isFetching ? 'ajm-spin' : undefined} /> Refresh
          </button>
          <a className="ajm-button ajm-button--secondary"
             href={auditCsvUrl({ from, to, action: params.action, outcome: params.outcome, user: params.user, jobId: params.jobId, requestId: params.requestId })}
             onClick={(event) => {
               event.preventDefault();
               const url = auditCsvUrl({
                 from, to, action: params.action, outcome: params.outcome,
                 user: params.user, jobId: params.jobId, requestId: params.requestId,
               });
               void Promise.resolve(downloadCsv(url, 'audit.csv')).catch((error: unknown) => {
                 notify('error', 'Export failed',
                   error instanceof Error ? error.message : 'The CSV could not be exported.');
               });
             }}
          >
            <Download size={14} /> Export CSV
          </a>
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
              className={`ajm-segment${user === meta.user.id ? ' ajm-segment--active' : ''}`}
              aria-pressed={user === meta.user.id}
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
            <span className="ajm-field__label">User</span>
            <input type="text" value={user} placeholder="user id" onChange={(event) => setUser(event.target.value)} />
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
          Dates filter UTC calendar days to match the audit buckets; timestamps below use your display time zone.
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
            <th scope="col">User</th>
            <th scope="col">Job</th>
            <th scope="col">Outcome</th>
            <th scope="col">Message</th>
            <th scope="col">Duration</th>
            <th scope="col">Request</th>
          </tr>
        </thead>
        <tbody className="ajm-table__scroll ajm-table__scroll--audit" tabIndex={SCROLL_REGION_TAB_INDEX}>
          {visibleRecords.map((record) => (
            <AuditRow key={record.id} record={record} onOpenJob={onOpenJob} onCopyRequestId={copyRequestId} />
          ))}
        </tbody>
      </table>

      <div className="ajm-table-footer" role="status" aria-live="polite" aria-atomic="true">
        <span>
          {audit.data
            ? auditPageCount === 1
              ? `${visibleRecords.length} of ${audit.data.total} records`
              : `${currentAuditPage * AUDIT_PAGE_SIZE + 1}–${currentAuditPage * AUDIT_PAGE_SIZE + visibleRecords.length} of ${audit.data.total} records`
            : 'Loading audit…'}
        </span>
        {audit.data?.truncated ? <span className="ajm-muted">Increase the limit to see older records. The CSV export is not limited by this page size.</span> : null}
        {auditPageCount > 1 ? (
          <div className="ajm-table-footer__actions">
            <button
              type="button"
              className="ajm-button ajm-button--ghost"
              disabled={currentAuditPage === 0}
              onClick={() => setAuditPage(Math.max(0, currentAuditPage - 1))}
            >
              Previous
            </button>
            <button
              type="button"
              className="ajm-button ajm-button--ghost"
              disabled={currentAuditPage >= auditPageCount - 1}
              onClick={() => setAuditPage(Math.min(auditPageCount - 1, currentAuditPage + 1))}
            >
              Next
            </button>
          </div>
        ) : null}
      </div>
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
      <td data-col="user" aria-label={`Audit user: ${record.user}`}>{record.user}</td>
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
      {/* The same id as the access log line, so a screenshot and a log grep agree. */}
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
  // UTC calendar date: the audit trail buckets every row by its creation day in UTC
  // (AuditDates.zone()). Local dates in IST can be a day ahead of the bucket being queried.
  return date.toISOString().slice(0, 10);
}
