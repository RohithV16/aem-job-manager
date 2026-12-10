import { useEffect, useMemo, useState } from 'react';
import { AlertTriangle, FilterX, RefreshCw, X } from 'lucide-react';
import type { Capabilities, Job, JobState, Meta, Summary } from '../api/types';
import type { Filters } from '../lib/urlState';
import { rangeStart } from '../lib/urlState';
import { useJob, useJobAction, useJobs, useStats } from '../hooks';
import { KpiStrip } from './KpiStrip';
import { TrendChart } from './Charts';
import { FiltersBar } from './Filters';
import { JobTable } from './JobTable';
import { JobDrawer } from './JobDrawer';
import { ConfirmDialog } from './ConfirmDialog';
import { EmptyState } from './EmptyState';

type Action = 'STOP' | 'RETRY' | 'REQUEUE' | 'REMOVE';

interface PendingAction {
  action: Action;
  jobs: Job[];
}

const emptySummary: Summary = { total: 0, active: 0, queued: 0, succeeded: 0, failed: 0, stopped: 0 };

export function JobsPage({
  meta,
  filters,
  onFilters,
  autoRefresh,
  refreshSignal,
  onStatus,
  notify,
}: {
  meta: Meta;
  filters: Filters;
  onFilters: (filters: Filters) => void;
  autoRefresh: number;
  refreshSignal: number;
  onStatus: (status: { lastUpdated?: string; busy: number; refreshing: boolean }) => void;
  notify: (tone: 'success' | 'error' | 'info' | 'warning', title: string, detail?: string) => void;
}) {
  const vendorId = filters.scope.startsWith('vendor:') ? filters.scope.slice('vendor:'.length) : undefined;
  const query = useMemo(() => ({
    scope: vendorId ? 'vendor' : filters.scope,
    vendor: vendorId,
    topics: filters.topics,
    states: filters.states,
    q: filters.q || undefined,
    from: rangeStart(filters.range),
    limit: meta.limits.maxLimit,
    sort: filters.sort,
    order: filters.order,
  }), [filters, meta.limits.maxLimit, vendorId]);

  const jobsQuery = useJobs(query, autoRefresh);
  const statsQuery = useStats({ scope: query.scope, topics: filters.topics, vendor: vendorId });
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [openId, setOpenId] = useState<string | null>(null);
  const [pending, setPending] = useState<PendingAction | null>(null);
  const [reason, setReason] = useState('');
  const [actionError, setActionError] = useState<string | undefined>();
  const action = useJobAction();
  const detailQuery = useJob(openId);

  const data = jobsQuery.data;
  const summary = data?.summary ?? emptySummary;
  const jobs = data?.jobs ?? [];
  const capabilities: Capabilities = data?.capabilities ?? meta.capabilities;
  const history = statsQuery.data?.history ?? [];
  const busy = summary.active + summary.queued;

  const toggleState = (state: JobState) => {
    onFilters({
      ...filters,
      states: filters.states.includes(state)
        ? filters.states.filter((value) => value !== state)
        : [...filters.states, state],
    });
  };

  const openAction = (job: Job, next: Action) => {
    setReason('');
    setActionError(undefined);
    setPending({ action: next, jobs: [job] });
  };

  const openBulk = (next: Action) => {
    const chosen = jobs.filter((job) => selected.has(job.id));
    if (!chosen.length) return;
    setReason('');
    setActionError(undefined);
    setPending({ action: next, jobs: chosen });
  };

  const runAction = () => {
    if (!pending) return;
    setActionError(undefined);
    action.mutate(
      { action: pending.action, jobIds: pending.jobs.map((job) => job.id), reason },
      {
        onSuccess: (response) => {
          const failed = response.results.filter((result) => !['STOPPED', 'STOP_REQUESTED', 'RETRIED', 'REMOVED', 'REQUEUED'].includes(result.outcome));
          notify(response.success ? 'success' : failed.length === response.results.length ? 'error' : 'warning',
            response.message,
            failed.length ? failed.map((result) => `${result.jobId}: ${result.message}`).join(' · ') : undefined);
          const auditMissing = response.results.filter((result) => !result.auditRecorded).length;
          if (auditMissing) {
            notify('warning', 'Audit incomplete', `${auditMissing} action(s) were not recorded; check the audit service user mapping.`);
          }
          setPending(null);
          setSelected(new Set());
          if (pending.action === 'REMOVE' && openId && pending.jobs.some((job) => job.id === openId)) {
            setOpenId(null);
          }
        },
        onError: (error: Error) => {
          setActionError(error.message);
        },
      },
    );
  };

  const refreshAll = () => {
    jobsQuery.refetch();
    statsQuery.refetch();
    if (openId) detailQuery.refetch();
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
      refreshing: jobsQuery.isFetching || statsQuery.isFetching,
    });
  }, [busy, data?.generatedAt, jobsQuery.isFetching, onStatus, statsQuery.isFetching]);

  return (
    <>
      <main className="ajm-main">
        {jobsQuery.error ? (
          <div className="ajm-banner ajm-banner--error" role="alert">
            <AlertTriangle size={16} />
            <div>
              <strong>The jobs query failed.</strong>
              <span>{jobsQuery.error.message}</span>
            </div>
            <button type="button" className="ajm-button ajm-button--ghost" onClick={() => jobsQuery.refetch()}>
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

        <KpiStrip
          summary={summary}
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
            <FiltersBar
              filters={filters}
              onChange={onFilters}
              topics={data?.topics ?? meta.topics}
              vendors={data?.vendors ?? meta.vendors}
              summary={summary}
              capabilities={capabilities}
            />

            {selected.size > 0 ? (
              <div className="ajm-bulkbar">
                <strong>{selected.size} selected</strong>
                {capabilities.canStop ? <button type="button" className="ajm-button ajm-button--ghost" onClick={() => openBulk('STOP')}>Stop</button> : null}
                {capabilities.canRetry ? <button type="button" className="ajm-button ajm-button--ghost" onClick={() => openBulk('RETRY')}>Retry</button> : null}
                {capabilities.canRequeue ? <button type="button" className="ajm-button ajm-button--ghost" onClick={() => openBulk('REQUEUE')}>Requeue</button> : null}
                {capabilities.canRemove ? <button type="button" className="ajm-button ajm-button--danger-ghost" onClick={() => openBulk('REMOVE')}>Remove</button> : null}
                <button type="button" className="ajm-link" onClick={() => setSelected(new Set())}>
                  <X size={13} /> Clear selection
                </button>
              </div>
            ) : null}

            <JobTable
              jobs={jobs}
              capabilities={capabilities}
              selected={selected}
              onSelect={(id, checked) => {
                const next = new Set(selected);
                if (checked) next.add(id);
                else next.delete(id);
                setSelected(next);
              }}
              onToggleAll={(checked) => {
                setSelected(checked ? new Set(jobs.map((job) => job.id)) : new Set());
              }}
              onOpen={(job) => setOpenId(job.id)}
              onAction={openAction}
            />

            <div className="ajm-table-footer">
              <span>
                {data ? `${data.pagination.returned} of ${data.pagination.available} jobs` : 'Loading jobs…'}
                {data?.pagination.truncated ? ' · result window truncated' : ''}
              </span>
              <div className="ajm-table-footer__actions">
                <span className="ajm-muted">Auto-refresh {autoRefresh > 0 ? `every ${autoRefresh}s` : 'off'}</span>
                {data?.pagination.hasMore ? (
                  <span className="ajm-muted">
                    Narrow the filters to see the remaining {data.pagination.available - data.pagination.returned}.
                  </span>
                ) : null}
              </div>
            </div>
          </div>
        </div>

        {jobsQuery.isLoading ? (
          <div className="ajm-skeleton" aria-label="Loading jobs">
            {Array.from({ length: 6 }).map((_, index) => <span key={index} />)}
          </div>
        ) : null}

        {!jobsQuery.isLoading && !jobsQuery.error && jobs.length === 0 ? (
          <EmptyState
            title="No jobs in this window"
            message="Try a wider time window, a different scope, or clear the filters."
            action={<button type="button" className="ajm-button ajm-button--secondary" onClick={() => onFilters({ ...filters, states: [], topics: [], q: '', range: '7d' })}><FilterX size={14} /> Reset filters</button>}
          />
        ) : null}
      </main>

      {openId ? (
        <JobDrawer
          job={detailQuery.data}
          loading={detailQuery.isLoading}
          error={detailQuery.error?.message}
          capabilities={capabilities}
          onClose={() => setOpenId(null)}
          onAction={openAction}
          onRefresh={() => detailQuery.refetch()}
          onNotify={notify}
        />
      ) : null}

      <ConfirmDialog
        open={Boolean(pending)}
        title={pending ? `${labelFor(pending.action)} ${pending.jobs.length} job${pending.jobs.length === 1 ? '' : 's'}` : ''}
        description={pending ? descriptionFor(pending.action, pending.jobs) : ''}
        confirmLabel={pending ? labelFor(pending.action) : 'Confirm'}
        tone={pending?.action === 'STOP' || pending?.action === 'REMOVE' ? 'danger' : 'primary'}
        reason={reason}
        onReason={setReason}
        requireReason={meta.features.requireReason !== false}
        busy={action.isPending}
        error={actionError}
        onCancel={() => setPending(null)}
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
    default:
      return `Remove ${topic} from the job history? This does not undo side effects.`;
  }
}
