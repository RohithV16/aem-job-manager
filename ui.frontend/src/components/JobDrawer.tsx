import { useEffect, useMemo, useRef, useState } from 'react';
import { Copy, Download, RotateCcw, Square, Trash2, X, RefreshCcw } from 'lucide-react';
import type { Capabilities, Job } from '../api/types';
import { formatDate, shortId } from '../lib/format';
import { StatusPill } from './StatusPill';
import { ProgressBar } from './ProgressBar';
import { EmptyState } from './EmptyState';

type Tab = 'summary' | 'phases' | 'logs' | 'properties';

export function JobDrawer({
  job,
  loading,
  error,
  capabilities,
  onClose,
  onAction,
  onRefresh,
  onNotify,
}: {
  job?: Job;
  loading: boolean;
  error?: string;
  capabilities: Capabilities;
  onClose: () => void;
  onAction: (job: Job, action: 'STOP' | 'RETRY' | 'REQUEUE' | 'REMOVE') => void;
  onRefresh: () => void;
  onNotify: (tone: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}) {
  const [tab, setTab] = useState<Tab>('summary');
  const logRef = useRef<HTMLPreElement>(null);
  const drawerRef = useRef<HTMLElement>(null);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  useEffect(() => {
    const root = drawerRef.current;
    if (!root) return;
    const previous = document.activeElement as HTMLElement | null;
    const focusable = () => Array.from(root.querySelectorAll<HTMLElement>(
      'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])',
    )).filter((element) => element.offsetParent !== null);
    const first = root.querySelector<HTMLElement>('[data-autofocus]') ?? focusable()[0];
    first?.focus();
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        onCloseRef.current();
        return;
      }
      if (event.key !== 'Tab') return;
      const nodes = focusable();
      if (!nodes.length) {
        event.preventDefault();
        root.focus();
        return;
      }
      const firstNode = nodes[0];
      const lastNode = nodes[nodes.length - 1];
      if (event.shiftKey && document.activeElement === firstNode) {
        event.preventDefault();
        lastNode.focus();
      } else if (!event.shiftKey && document.activeElement === lastNode) {
        event.preventDefault();
        firstNode.focus();
      }
    };
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('keydown', onKey);
      previous?.focus();
    };
  }, []);

  useEffect(() => {
    if (tab === 'logs' && logRef.current) {
      logRef.current.scrollTop = logRef.current.scrollHeight;
    }
  }, [tab, job?.progressLog]);

  const logText = useMemo(() => (job?.progressLog ?? []).join('\n'), [job?.progressLog]);

  const copyLogs = async () => {
    try {
      await navigator.clipboard.writeText(logText || 'No execution log available.');
      onNotify('success', 'Logs copied');
    } catch {
      onNotify('error', 'Could not copy logs', 'The browser blocked clipboard access.');
    }
  };

  const downloadLogs = () => {
    if (!job) return;
    const blob = new Blob([logText || 'No execution log available.'], { type: 'text/plain' });
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = `${job.id.replace(/[^a-zA-Z0-9._-]/g, '_')}.log`;
    anchor.click();
    URL.revokeObjectURL(url);
  };

  return (
    <div className="ajm-drawer-backdrop" role="presentation" onMouseDown={onClose}>
      <aside
        ref={drawerRef}
        className="ajm-drawer"
        role="dialog"
        aria-modal="true"
        aria-labelledby="ajm-drawer-title"
        tabIndex={-1}
        onMouseDown={(event) => event.stopPropagation()}
      >
        <div className="ajm-drawer__header">
          <div className="ajm-drawer__title">
            <div className="ajm-drawer__eyebrow">
              <StatusPill state={job?.state ?? 'QUEUED'} />
              {job?.vendorId ? <span className="ajm-vendor">{job.vendorId}</span> : null}
              <span className="ajm-mono">{job ? shortId(job.id) : 'Loading'}</span>
            </div>
            <h2 id="ajm-drawer-title">{job?.topicLabel ?? 'Job details'}</h2>
            <span className="ajm-mono ajm-muted">{job?.topic}</span>
          </div>
          <div className="ajm-drawer__controls">
            <button type="button" className="ajm-icon-button" onClick={onRefresh} aria-label="Refresh detail" title="Refresh">
              <RefreshCcw size={16} />
            </button>
            <button type="button" className="ajm-icon-button" data-autofocus onClick={onClose} aria-label="Close details" title="Close">
              <X size={18} />
            </button>
          </div>
        </div>

        {job ? (
          <>
            <div className="ajm-drawer__progress">
              <ProgressBar step={job.progressStep} steps={job.progressSteps} percent={job.progressPercent} state={job.state} />
              <span className="ajm-muted">{job.progressEta ? `ETA ${formatDate(job.progressEta)}` : job.terminal ? 'Finished' : 'No ETA reported'}</span>
            </div>

            <div className="ajm-drawer__actions">
              {job.stoppable && capabilities.canStop ? (
                <button type="button" className="ajm-button ajm-button--danger-ghost" onClick={() => onAction(job, 'STOP')}>
                  <Square size={14} /> Stop
                </button>
              ) : null}
              {job.retryable && capabilities.canRetry ? (
                <button type="button" className="ajm-button ajm-button--secondary" onClick={() => onAction(job, 'RETRY')}>
                  <RotateCcw size={14} /> Retry
                </button>
              ) : null}
              {job.requeueable && capabilities.canRequeue ? (
                <button type="button" className="ajm-button ajm-button--secondary" onClick={() => onAction(job, 'REQUEUE')}>
                  <Copy size={14} /> Requeue
                </button>
              ) : null}
              {job.removable && capabilities.canRemove ? (
                <button type="button" className="ajm-button ajm-button--danger-ghost" onClick={() => onAction(job, 'REMOVE')}>
                  <Trash2 size={14} /> Remove
                </button>
              ) : null}
              {!capabilities.canStop && !capabilities.canRetry ? (
                <span className="ajm-muted">Read-only role: actions are hidden.</span>
              ) : null}
            </div>

            <div className="ajm-drawer__tabs" role="tablist" aria-label="Job detail sections">
              {(['summary', 'phases', 'logs', 'properties'] as Tab[]).map((item) => (
                <button
                  key={item}
                  type="button"
                  role="tab"
                  aria-selected={tab === item}
                  className={`ajm-tab ${tab === item ? 'ajm-tab--active' : ''}`}
                  onClick={() => setTab(item)}
                >
                  {item[0].toUpperCase() + item.slice(1)}
                  {item === 'logs' ? <span className="ajm-badge">{job.progressLog?.length ?? 0}</span> : null}
                  {item === 'phases' ? <span className="ajm-badge">{job.phases.length}</span> : null}
                </button>
              ))}
            </div>

            <div className="ajm-drawer__content" role="tabpanel">
              {tab === 'summary' ? (
                <div className="ajm-detail-grid">
                  <Detail label="State" value={job.state} />
                  <Detail label="Created" value={formatDate(job.created)} />
                  <Detail label="Started" value={formatDate(job.started)} />
                  <Detail label="Finished" value={formatDate(job.finished)} />
                  <Detail label="Duration" value={job.duration ?? '—'} />
                  <Detail label="Queue" value={job.queue ?? '—'} />
                  <Detail label="Retries" value={`${job.retryCount} of ${job.numberOfRetries}`} />
                  <Detail label="Job id" value={job.id} mono />
                  <Detail label="Topic" value={job.topic} mono />
                  <Detail label="Result" value={job.resultMessage ?? '—'} wide />
                  {job.progressEta ? <Detail label="ETA" value={formatDate(job.progressEta)} /> : null}
                </div>
              ) : null}

              {tab === 'phases' ? (
                job.phases.length ? (
                  <ol className="ajm-phases">
                    {job.phases.map((phase) => (
                      <li key={phase.number} className={`ajm-phase ajm-phase--${phase.status.toLowerCase()}`}>
                        <span className="ajm-phase__index">{phase.number}</span>
                        <div>
                          <strong>{phase.detail || `Phase ${phase.number}`}</strong>
                          <span>{phase.message}</span>
                        </div>
                        <span className="ajm-phase__status">{phase.status.replace('_', ' ')}</span>
                      </li>
                    ))}
                  </ol>
                ) : (
                  <EmptyState title="No phase markers" message="This job did not log Phase N: messages." />
                )
              ) : null}

              {tab === 'logs' ? (
                <div className="ajm-logs">
                  <div className="ajm-logs__toolbar">
                    <span>{job.progressLog?.length ?? 0} lines</span>
                    <div>
                      <button type="button" className="ajm-button ajm-button--ghost" onClick={copyLogs}>
                        <Copy size={14} /> Copy
                      </button>
                      <button type="button" className="ajm-button ajm-button--ghost" onClick={downloadLogs}>
                        <Download size={14} /> Download
                      </button>
                    </div>
                  </div>
                  <pre ref={logRef} className="ajm-logbox">
                    {job.progressLog?.length ? job.progressLog.join('\n') : 'No execution log available.'}
                  </pre>
                </div>
              ) : null}

              {tab === 'properties' ? (
                job.properties && Object.keys(job.properties).length ? (
                  <table className="ajm-props">
                    <tbody>
                      {Object.entries(job.properties).map(([key, value]) => (
                        <tr key={key}>
                          <th scope="row">{key}</th>
                          <td className="ajm-mono">{value}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                ) : (
                  <EmptyState title="No properties" message="No user-defined properties were attached to this job." />
                )
              ) : null}
            </div>
          </>
        ) : (
          <div className="ajm-drawer__loading">
            {loading ? 'Loading job details…' : error ?? 'The job is no longer available.'}
          </div>
        )}
      </aside>
    </div>
  );
}

function Detail({ label, value, mono, wide }: { label: string; value: string; mono?: boolean; wide?: boolean }) {
  return (
    <div className={`ajm-detail ${wide ? 'ajm-detail--wide' : ''}`}>
      <span className="ajm-detail__label">{label}</span>
      <span className={`ajm-detail__value ${mono ? 'ajm-mono' : ''}`}>{value}</span>
    </div>
  );
}
