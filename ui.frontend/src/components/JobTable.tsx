import { useRef } from 'react';
import { useVirtualizer } from '@tanstack/react-virtual';
import { ArrowRight, RotateCcw, Square } from 'lucide-react';
import type { Capabilities, Job } from '../api/types';
import { formatDate, relativeTime, shortId } from '../lib/format';
import { ProgressBar } from './ProgressBar';
import { StatusPill } from './StatusPill';

const GRID = '28px 116px minmax(250px, 1fr) 140px 110px 160px 88px 132px 52px';

export function JobTable({
  jobs,
  capabilities,
  selected,
  onSelect,
  onToggleAll,
  onOpen,
  onAction,
}: {
  jobs: Job[];
  capabilities: Capabilities;
  selected: Set<string>;
  onSelect: (id: string, checked: boolean) => void;
  onToggleAll: (checked: boolean) => void;
  onOpen: (job: Job) => void;
  onAction: (job: Job, action: 'STOP' | 'RETRY' | 'REQUEUE' | 'REMOVE') => void;
}) {
  const scrollRef = useRef<HTMLDivElement>(null);
  const virtualizer = useVirtualizer({
    count: jobs.length,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => 56,
    overscan: 12,
  });
  const allSelected = jobs.length > 0 && jobs.every((job) => selected.has(job.id));

  return (
    <div className="ajm-table ajm-table--jobs" role="table" aria-rowcount={jobs.length}>
      <div className="ajm-table__header" role="row" style={{ gridTemplateColumns: GRID }}>
        <div role="columnheader">
          <input
            type="checkbox"
            aria-label="Select all visible jobs"
            checked={allSelected}
            onChange={(event) => onToggleAll(event.target.checked)}
          />
        </div>
        <div role="columnheader">Status</div>
        <div role="columnheader">Job</div>
        <div role="columnheader">Vendor</div>
        <div role="columnheader">Queue</div>
        <div role="columnheader">Created</div>
        <div role="columnheader">Duration</div>
        <div role="columnheader">Progress</div>
        <div role="columnheader" aria-label="Actions" />
      </div>
      <div className="ajm-table__scroll" ref={scrollRef}>
        <div className="ajm-table__body" style={{ height: `${virtualizer.getTotalSize()}px` }}>
          {virtualizer.getVirtualItems().map((virtualRow) => {
            const job = jobs[virtualRow.index];
            return (
              <div
                key={job.id}
                className={`ajm-table__row ${selected.has(job.id) ? 'ajm-table__row--selected' : ''}`}
                role="row"
                tabIndex={0}
                style={{
                  gridTemplateColumns: GRID,
                  transform: `translateY(${virtualRow.start}px)`,
                  height: `${virtualRow.size}px`,
                }}
                onClick={() => onOpen(job)}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' || event.key === ' ') {
                    event.preventDefault();
                    onOpen(job);
                  }
                }}
                aria-label={`${job.topicLabel}, ${job.state}`}
              >
                <div role="cell" onClick={(event) => event.stopPropagation()}>
                  <input
                    type="checkbox"
                    aria-label={`Select ${job.topicLabel}`}
                    checked={selected.has(job.id)}
                    onChange={(event) => onSelect(job.id, event.target.checked)}
                  />
                </div>
                <div role="cell">
                  <StatusPill state={job.state} />
                </div>
                <div role="cell" className="ajm-table__topic">
                  <strong>{job.topicLabel}</strong>
                  <span className="ajm-mono" title={job.id}>{shortId(job.id)}</span>
                </div>
                <div role="cell">
                  {job.vendorId ? <span className="ajm-vendor">{job.vendorId}</span> : <span className="ajm-muted">Internal</span>}
                </div>
                <div role="cell" className="ajm-mono ajm-muted">{job.queue ?? '—'}</div>
                <div role="cell" title={formatDate(job.created)}>
                  <span>{relativeTime(job.created)}</span>
                </div>
                <div role="cell" className="ajm-mono">{job.duration ?? '—'}</div>
                <div role="cell">
                  <ProgressBar step={job.progressStep} steps={job.progressSteps} percent={job.progressPercent} state={job.state} />
                </div>
                <div role="cell" className="ajm-table__actions" onClick={(event) => event.stopPropagation()}>
                  {job.stoppable && capabilities.canStop ? (
                    <button type="button" className="ajm-icon-button" title="Stop job" aria-label="Stop job" onClick={() => onAction(job, 'STOP')}>
                      <Square size={14} />
                    </button>
                  ) : null}
                  {job.retryable && capabilities.canRetry ? (
                    <button type="button" className="ajm-icon-button" title="Retry job" aria-label="Retry job" onClick={() => onAction(job, 'RETRY')}>
                      <RotateCcw size={14} />
                    </button>
                  ) : null}
                  <button type="button" className="ajm-icon-button" title="Open details" aria-label="Open details" onClick={() => onOpen(job)}>
                    <ArrowRight size={14} />
                  </button>
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
}
