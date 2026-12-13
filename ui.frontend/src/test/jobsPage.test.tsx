import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useState } from 'react';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  ActionPlan, ActionResponse, Job, ListResponse, Meta, QuarantineRecord, ScheduledJob, Summary,
} from '../api/types';
import { JobsPage } from '../components/JobsPage';
import { defaultFilters, type Filters } from '../lib/urlState';
import { capabilities } from './fixtures';

/**
 * `JobsPage` on its own: selection, the confirm dialog and its dry-run plan, the segments, the
 * load-more footer, and the persisted preferences. The API module is mocked at its boundary, so
 * the hooks and the query cache are the real ones.
 */

// One shared client mock (src/test/apiClientMock.ts); the factory is hoisted, so the
// module is imported dynamically.
vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock({ apiBase: '/api', newRequestId: () => 'req-bulk' }));

import {
  cancelSchedule, fetchJob, fetchJobs, fetchQuarantine, fetchScheduled, fetchStats, planAction,
  postAction, redrive,
} from '../api/client';


const summary: Summary = { total: 3, active: 1, queued: 0, succeeded: 1, failed: 1, stopped: 0 };

function job(index: number, over: Partial<Job> = {}): Job {
  return {
    id: `job-${index}`,
    topic: 'com/acme/payments/import',
    topicLabel: `Payments Import ${index}`,
    state: 'FAILED',
    slingState: 'ERROR',
    created: new Date(Date.now() - index * 60_000).toISOString(),
    progressStep: 1,
    progressSteps: 4,
    queue: 'payments',
    retryCount: 1,
    numberOfRetries: 3,
    terminal: true,
    stoppable: false,
    retryable: true,
    removable: true,
    requeueable: true,
    allowedActions: ['RETRY', 'REQUEUE', 'REMOVE'],
    blockedReasons: { STOP: 'STATE_NOT_STOPPABLE' },
    phases: [],
    ...over,
  };
}

const jobs = [job(1), job(2), job(3, { state: 'ACTIVE', terminal: false })];

function listResponse(over: Partial<ListResponse> = {}): ListResponse {
  return {
    jobs,
    summary,
    topicGroups: {},
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import', vendorId: 'acme' }],
    vendors: [{ id: 'acme', name: 'Acme Payments', slaMinutes: 60, topicPatterns: ['com/acme/*'] }],
    topicStatistics: [],
    pagination: {
      returned: jobs.length, available: 3, hasMore: false, cursorExpired: false, truncated: false,
      generatedAt: '2026-12-11T09:00:00Z',
    },
    warnings: [],
    partial: false,
    validStates: ['ACTIVE', 'QUEUED', 'SUCCEEDED', 'FAILED', 'STOPPED'],
    capabilities,
    generatedAt: '2026-12-11T09:00:00Z',
    ...over,
  };
}

function meta(over: Partial<Meta> = {}): Meta {
  return {
    title: 'Jobs', version: '1.0.0', instanceId: 'instance-1', generatedAt: '2026-12-11T09:00:00Z',
    csrfTokenUrl: '/libs/granite/csrf/token.json', user: { id: 'admin', role: 'admin' },
    capabilities,
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import', vendorId: 'acme' }],
    vendors: [{ id: 'acme', name: 'Acme Payments', slaMinutes: 60, topicPatterns: ['com/acme/*'] }],
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxBulkActions: 25, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
    features: { quarantine: true },
    readOnlyMode: false,
    runModes: 'author',
    ...over,
  };
}

const plan: ActionPlan = {
  action: 'RETRY', dryRun: true, allowed: 1, blocked: 1,
  items: [
    { jobId: 'job-1', action: 'RETRY', allowed: true, reason: 'OK' },
    { jobId: 'job-9', action: 'RETRY', allowed: false, reason: 'TERMINAL' },
  ],
};

const actionResponse: ActionResponse = {
  results: [
    { jobId: 'job-1', action: 'RETRY', outcome: 'RETRIED', message: 'Queued for another attempt.', verified: true, auditRecorded: true },
  ],
  success: true,
  message: '1 job updated.',
  summary: { applied: 1, skipped: 0, failed: 0 },
};

let client: QueryClient;

const jobsMock = vi.mocked(fetchJobs);

beforeAll(() => {
  for (const name of ['clientHeight', 'offsetHeight', 'scrollHeight'] as const) {
    Object.defineProperty(HTMLElement.prototype, name, { configurable: true, get: () => 600 });
  }
});

afterAll(() => {
  for (const name of ['clientHeight', 'offsetHeight', 'scrollHeight'] as const) {
    delete (HTMLElement.prototype as unknown as Record<string, unknown>)[name];
  }
});

beforeEach(() => {
  client = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: Infinity }, mutations: { retry: false } },
  });
  window.localStorage.clear();
  vi.clearAllMocks();

  jobsMock.mockResolvedValue(listResponse());
  vi.mocked(fetchJob).mockImplementation(async (id: string) => {
    const found = jobs.find((candidate) => candidate.id === id);
    if (!found) throw new Error('Job not found');
    return found;
  });
  vi.mocked(fetchStats).mockResolvedValue({
    overall: {}, topics: [], history: [], health: {}, capabilities, generatedAt: '2026-12-11T09:00:00Z',
  });
  vi.mocked(fetchScheduled).mockResolvedValue({
    items: [], total: 0, generatedAt: '2026-12-11T09:00:00Z', readOnlyMode: false, writable: true,
    canCancel: true, horizonDays: 30, note: '',
  });
  vi.mocked(fetchQuarantine).mockResolvedValue({
    records: [], total: 0, truncated: false, fingerprints: [], generatedAt: '2026-12-11T09:00:00Z',
  });
  vi.mocked(planAction).mockResolvedValue(plan);
  vi.mocked(postAction).mockResolvedValue(actionResponse);
  vi.mocked(cancelSchedule).mockResolvedValue({ cancelled: 1, message: 'Schedule cancelled.' });
  vi.mocked(redrive).mockResolvedValue({
    quarantineId: 'q-1', jobId: 'job-77', topic: 'com/acme/payments/import', outcome: 'REQUEUED', message: 'Redriven.',
  });
});

afterEach(() => {
  client.clear();
});

interface HarnessProps {
  initialFilters?: Filters;
  initialJobId?: string | null;
  meta?: Meta;
  autoRefresh?: number;
}

const announcements: string[] = [];

function Harness({ initialFilters = defaultFilters, initialJobId = null, meta: metaProp, autoRefresh = 0 }: HarnessProps) {
  const [filters, setFilters] = useState<Filters>(initialFilters);
  const [jobId, setJobId] = useState<string | null>(initialJobId);
  return (
    <>
      <JobsPage
        meta={metaProp ?? meta()}
        filters={filters}
        onFilters={setFilters}
        view={null}
        onApplyView={(next) => setFilters(next)}
        onJobs={() => undefined}
        onViewsChanged={() => undefined}
        onAnnounce={(message) => announcements.push(message)}
        jobId={jobId}
        onOpenJob={setJobId}
        onCloseJob={() => setJobId(null)}
        autoRefresh={autoRefresh}
        refreshSignal={0}
        onStatus={() => undefined}
        notify={() => undefined}
      />
      <output data-testid="filters">{JSON.stringify(filters)}</output>
      <output data-testid="job">{jobId ?? ''}</output>
    </>
  );
}

function renderPage(props: HarnessProps = {}) {
  return render(
    <QueryClientProvider client={client}>
      <Harness {...props} />
    </QueryClientProvider>,
  );
}

const filters = () => JSON.parse(screen.getByTestId('filters').textContent ?? '{}') as Filters;

/** The list has arrived: the skeleton has the same table role, so the select-all box is the signal. */
const ready = () => screen.findByRole('checkbox', { name: 'Select all visible jobs' });
/** The selection bar. Its buttons share their labels with the rows' own action buttons. */
const bulkBar = () => screen.getByRole('group', { name: 'Selection actions' });

describe('selecting rows', () => {
  it('keeps the other state counts when one chip is selected', async () => {
    // Reported bug: selecting Failed reset Succeeded/Queued to 0 in the KPI strip, because the strip
    // was fed the filtered summary. The chips are facets — each must keep saying what selecting it
    // would show, while the footer still reports the filtered total.
    jobsMock.mockResolvedValue(listResponse({
      jobs: [jobs[0]],
      summary: { total: 1, active: 0, queued: 0, succeeded: 0, failed: 1, stopped: 0 },
      stateCounts: { total: 9, active: 2, queued: 3, succeeded: 1, failed: 1, stopped: 2 },
    }));

    renderPage();
    await ready();

    const strip = screen.getByRole('region', { name: 'Job summary' });
    expect(within(strip).getByRole('button', { name: /Succeeded: 1\./ })).toBeInTheDocument();
    expect(within(strip).getByRole('button', { name: /Queued: 3\./ })).toBeInTheDocument();
    expect(within(strip).getByRole('button', { name: /Active: 2\./ })).toBeInTheDocument();
    // The footer keeps describing the query that was actually run (1 row returned of 3 available).
    expect(screen.getByText(/1 of 3 jobs loaded/)).toBeInTheDocument();
  });

  it('shows the bulk bar only once something is selected', async () => {
    renderPage();
    await ready();
    expect(screen.queryByRole('group', { name: 'Selection actions' })).toBeNull();

    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
    const bar = bulkBar();
    expect(within(bar).getByText('3 selected')).toBeInTheDocument();
    // Every action the role may take is offered with its eligible count.
    expect(within(bar).getByRole('button', { name: /^Retry/ })).toHaveTextContent('3 of 3');
    expect(within(bar).getByRole('button', { name: /^Remove/ })).toBeInTheDocument();
  });

  it('clears the selection from the bar and from the select-all box', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
    expect(screen.getByRole('group', { name: 'Selection actions' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Clear selection/ }));
    expect(screen.queryByRole('group', { name: 'Selection actions' })).toBeNull();
    expect(screen.getByRole('checkbox', { name: 'Select all visible jobs' })).not.toBeChecked();
  });

  it('selects a single row from its own checkbox', async () => {
    renderPage();
    await ready();
    const boxes = screen.getAllByRole('checkbox', { name: /^Select Payments Import/ });
    fireEvent.click(boxes[0]);
    expect(within(screen.getByRole('group', { name: 'Selection actions' })).getByText('1 selected')).toBeInTheDocument();
  });

  it('disables an action whose every selected row is ineligible', async () => {
    // An ACTIVE job cannot be requeued or removed by this matrix.
    jobsMock.mockResolvedValue(listResponse({
      jobs: [job(1, { state: 'ACTIVE', terminal: false, allowedActions: ['STOP'], blockedReasons: { REMOVE: 'TERMINAL' } })],
    }));
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));

    const remove = within(bulkBar()).getByRole('button', { name: /^Remove/ });
    expect(remove).toBeDisabled();
    expect(remove).toHaveAttribute('title', expect.stringContaining('will be skipped'));
  });
});

describe('the confirm dialog', () => {
  it('shows the server’s dry-run plan before anything is written', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));

    fireEvent.click(within(bulkBar()).getByRole('button', { name: /^Retry/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Retry 3 jobs' });
    // The plan is what the endpoint answered, including the row it would refuse.
    await waitFor(() => expect(within(dialog).getByText(/1 will be applied/)).toBeInTheDocument());
    expect(within(dialog).getByText(/1 will be skipped/)).toBeInTheDocument();
    expect(planAction).toHaveBeenCalledWith('RETRY', ['job-1', 'job-2', 'job-3'], undefined);
  });

  it('will not submit without a reason of the server’s minimum length', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
    fireEvent.click(within(bulkBar()).getByRole('button', { name: /^Retry/ }));

    const dialog = await screen.findByRole('dialog');
    const submit = within(dialog).getByRole('button', { name: 'Retry' });
    expect(submit).toBeDisabled();

    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    expect(submit).toBeEnabled();
  });

  it('submits the batch with the reason and the request id minted for the dialog', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
    fireEvent.click(within(bulkBar()).getByRole('button', { name: /^Retry/ }));

    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Retry' }));

    await waitFor(() => expect(postAction).toHaveBeenCalledWith(
      'RETRY', ['job-1', 'job-2', 'job-3'], 'vendor incident', undefined, { requestId: 'req-bulk' },
    ));
    // The outcome outlives the dialog and the selection (M1).
    const result = await screen.findByText('Retry finished');
    expect(result.closest('[data-action-result]')).toHaveTextContent('1 applied');
    expect(screen.queryByRole('group', { name: 'Selection actions' })).toBeNull();
  });

  it('keeps the dialog open and reports a refused batch', async () => {
    vi.mocked(postAction).mockRejectedValue(new Error('The queue is suspended.'));
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
    fireEvent.click(within(bulkBar()).getByRole('button', { name: /^Retry/ }));

    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Retry' }));

    await waitFor(() => expect(within(dialog).getByText('The queue is suspended.')).toBeInTheDocument());
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('opens from a row’s own action button, for that job only', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: 'Retry job' })[0]);

    const dialog = await screen.findByRole('dialog', { name: 'Retry 1 job' });
    expect(within(dialog).getByText(/Queue “Payments Import 1” for another attempt/)).toBeInTheDocument();
    await waitFor(() => expect(planAction).toHaveBeenCalledWith('RETRY', ['job-1'], undefined));
  });

  it('closes without submitting when the dialog is cancelled', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
    fireEvent.click(within(bulkBar()).getByRole('button', { name: /^Remove/ }));

    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(postAction).not.toHaveBeenCalled();
  });
});

describe('the list’s own controls', () => {
  it('sorts from the column header and asks the server for that order', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('button', { name: 'Created' }));

    expect(filters().sort).toBe('created');
    // Already newest-first, so the first click flips to oldest-first.
    expect(filters().order).toBe('asc');
  });

  it('loads the next page from the footer button', async () => {
    jobsMock.mockResolvedValue(listResponse({
      pagination: {
        returned: 3, available: 300, hasMore: true, nextCursorToken: 'c1', cursorExpired: false,
        truncated: false, generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });

    // The footer names what the click costs, including the remainder when it is smaller.
    const loadMore = await screen.findByRole('button', { name: /Load 297 more/ });
    expect(loadMore).toBeEnabled();
    fireEvent.click(loadMore);
    await waitFor(() => expect(jobsMock.mock.calls.some(([params]) => params.cursor === 'c1')).toBe(true));
  });

  it('groups identical failures and renders the issue table instead of rows', async () => {
    jobsMock.mockResolvedValue(listResponse({
      issues: [{
        fingerprint: 'fp-1', topic: 'com/acme/payments/import', topicLabel: 'Payments Import',
        count: 4, retained: 3, truncated: false, sampleJobId: 'job-1', sampleMessage: 'Vendor said no',
      }],
    }));
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });

    fireEvent.click(screen.getByRole('checkbox', { name: 'Group identical failures' }));
    expect(filters().group).toBe('fingerprint');

    const issues = await screen.findByRole('table', { name: 'Failure groups' });
    expect(within(issues).getByText('Vendor said no')).toBeInTheDocument();
    expect(within(issues).getByText('3 of 4 retained')).toBeInTheDocument();

    fireEvent.click(within(issues).getByRole('button', { name: 'Open sample' }));
    expect(screen.getByTestId('job')).toHaveTextContent('job-1');
  });

  it('explains an empty window and offers to reset the filters', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [], summary: { ...summary, total: 0 } }));
    renderPage();
    expect(await screen.findByRole('heading', { name: 'No jobs in this window' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Reset filters/ }));
    expect(filters().range).toBe('7d');
    expect(filters().states).toEqual([]);
  });

  it('keeps a column choice and a density in this browser', async () => {
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });

    // The queue column is on by default, so the first click hides it and the second brings it back.
    fireEvent.click(screen.getByRole('checkbox', { name: /Queue/ }));
    expect(window.localStorage.getItem('ajm.instance-1.columns')).not.toContain('queue');
    fireEvent.click(screen.getByRole('checkbox', { name: /Queue/ }));
    expect(window.localStorage.getItem('ajm.instance-1.columns')).toContain('queue');

    fireEvent.click(screen.getByRole('radio', { name: 'Compact' }));
    expect(window.localStorage.getItem('ajm.instance-1.density')).toBe('compact');
  });

  it('saves and deletes a view for this browser', async () => {
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Vendor incident' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByRole('button', { name: 'Vendor incident' })).toBeInTheDocument();
    expect(window.localStorage.getItem('ajm.instance-1.views')).toContain('Vendor incident');

    fireEvent.click(screen.getByRole('button', { name: 'Delete view Vendor incident' }));
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Vendor incident' })).toBeNull());
  });

  it('refines the loaded window from the triage lane and says so', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('button', { name: /Finished with a failure/ }));

    expect(filters().triage).toBe('failed');
    const refinement = (await screen.findByText(/Refined to/)).closest('p') as HTMLElement;
    expect(refinement).toHaveTextContent(/of \d+ loaded jobs match/);
    // The refinement is applied in the browser and says so.
    expect(refinement).toHaveTextContent(/applied in the browser/);
    fireEvent.click(within(refinement).getByRole('button', { name: /Show all/ }));
    expect(filters().triage).toBe('');
  });

  it('turns the change announcer off for this instance', async () => {
    renderPage();
    await ready();
    const toggle = screen.getByRole('checkbox', { name: 'Announce changes' });
    expect(toggle).toBeChecked();
    fireEvent.click(toggle);
    expect(window.localStorage.getItem('ajm.instance-1.announce')).toBe('off');
  });

  it('opens a job from the table and comes back to the list', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: 'Open details' })[0]);

    expect(screen.getByTestId('job')).toHaveTextContent('job-1');
    // The route now names the job, so the list is replaced by the detail.
    await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' });

    fireEvent.click(screen.getByRole('button', { name: /Back to jobs/ }));
    await waitFor(() => expect(screen.getByTestId('job')).toBeEmptyDOMElement());
    await ready();
  });
});

describe('the scheduled and parked segments', () => {
  const scheduledJob: ScheduledJob = {
    id: 'sched-1', topic: 'com/acme/payments/import', topicLabel: 'Payments Import',
    nextExecution: '2026-12-12T10:00:00Z', suspended: false,
  } as ScheduledJob;

  const parked: QuarantineRecord = {
    id: 'q-1', jobId: 'job-9', topic: 'com/acme/payments/import', topicLabel: 'Payments Import',
    fingerprint: 'fp-1', capturedAt: '2026-12-11T08:00:00Z', resultMessage: 'Vendor said no',
  } as QuarantineRecord;

  it('lists what is scheduled and cancels one with a reason', async () => {
    vi.mocked(fetchScheduled).mockResolvedValue({
      items: [scheduledJob], total: 1, generatedAt: '2026-12-11T09:00:00Z', readOnlyMode: false,
      writable: true, canCancel: true, horizonDays: 30, note: 'Two jobs are waiting.',
    });
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });

    fireEvent.click(screen.getByRole('button', { name: /Scheduled/ }));
    // The table exists while the request is in flight; the note is what proves the answer landed.
    expect(await screen.findByText('Two jobs are waiting.')).toBeInTheDocument();
    expect(await screen.findByRole('table', { name: 'Scheduled jobs' })).toBeInTheDocument();

    // Regression: .ajm-table__row is position:absolute for the virtualised job list, so a plain row
    // in this table paints outside the 34px box and the tab looks empty. Only the --static modifier
    // puts a row back in flow.
    const scheduledRow = screen.getAllByRole('row').find((row) => row.textContent?.includes('Payments Import'));
    expect(scheduledRow).toBeDefined();
    expect(scheduledRow?.className).toContain('ajm-table__row--static');

    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    const dialog = await screen.findByRole('dialog', { name: /Cancel schedule for Payments Import/ });
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'no longer needed' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel schedule' }));

    await waitFor(() => expect(cancelSchedule).toHaveBeenCalledWith('sched-1', undefined, 'no longer needed'));
  });

  it('explains an empty schedule and an empty parked list', async () => {
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });

    fireEvent.click(screen.getByRole('button', { name: /Scheduled/ }));
    expect(await screen.findByRole('heading', { name: 'Nothing scheduled' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Parked/ }));
    expect(await screen.findByRole('heading', { name: 'Nothing parked' })).toBeInTheDocument();
  });

  it('redrives a parked failure, and shows one that was already redriven', async () => {
    vi.mocked(fetchQuarantine).mockResolvedValue({
      records: [parked, { ...parked, id: 'q-2', redriveJobId: 'job-77' } as QuarantineRecord],
      total: 2, truncated: false, fingerprints: [], canRedrive: true, generatedAt: '2026-12-11T09:00:00Z',
    });
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });

    fireEvent.click(screen.getByRole('button', { name: /Parked/ }));
    expect(await screen.findByText('redriven')).toBeInTheDocument();
    // Same regression as the scheduled table: parked rows must be in flow to be visible at all.
    const parkedRow = screen.getAllByRole('row').find((row) => row.textContent?.includes('redriven'));
    expect(parkedRow?.className).toContain('ajm-table__row--static');
    expect(screen.getByRole('table', { name: 'Parked failures' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Redrive' }));
    const dialog = await screen.findByRole('dialog', { name: /Redrive Payments Import/ });
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor fixed' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Redrive' }));

    await waitFor(() => expect(redrive).toHaveBeenCalledWith('q-1', 'vendor fixed'));
  });
});
