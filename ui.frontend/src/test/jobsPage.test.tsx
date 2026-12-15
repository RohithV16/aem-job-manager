import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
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
  // The sidebar owns the segment now; the harness stands in for it.
  const [segment, setSegment] = useState<'now' | 'scheduled' | 'parked'>('now');
  return (
    <>
      <nav aria-label="Harness views">
        <button type="button" onClick={() => setSegment('now')}>Jobs</button>
        <button type="button" onClick={() => setSegment('scheduled')}>Scheduled</button>
        <button type="button" onClick={() => setSegment('parked')}>Parked</button>
      </nav>
      <JobsPage
        meta={metaProp ?? meta()}
        filters={filters}
        onFilters={setFilters}
        segment={segment}
        onJobs={() => undefined}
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
    expect(within(strip).getByTitle('Succeeded: 1 in this window')).toBeInTheDocument();
    expect(within(strip).getByTitle('Queued: 3 in this window')).toBeInTheDocument();
    expect(within(strip).getByTitle('Active: 2 in this window')).toBeInTheDocument();
    // The footer keeps describing the query that was actually run (1 row returned of 3 available).
    expect(screen.getByText(/Showing 1–\d+ of 3/)).toBeInTheDocument();
  });

  it('hides the strip instead of mirroring the filtered summary when the payload has no facets', async () => {
    // F2: a payload that cannot say how many jobs sit in each state (an older server, or a grouped
    // response) used to fall back to the filtered summary — so a Failed filter rendered
    // Total 3 / Active 0 / Queued 0 and argued the queue was idle while it was being triaged.
    jobsMock.mockResolvedValue(listResponse({
      jobs: [jobs[0]],
      summary: { total: 1, active: 0, queued: 0, succeeded: 0, failed: 1, stopped: 0 },
    }));

    renderPage({ initialFilters: { ...defaultFilters, states: ['FAILED'] } });
    await ready();

    expect(screen.queryByRole('region', { name: 'Job summary' })).toBeNull();
    // The status filter itself is still reachable: it lives in the filter bar's chips.
    expect(screen.getByRole('region', { name: 'Filters' })).toBeInTheDocument();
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
    await waitFor(() => expect(within(dialog).getByText(/1 job will be retried/)).toBeInTheDocument());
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
    fireEvent.click(screen.getAllByRole('button', { name: /^Retry / })[0]);

    const dialog = await screen.findByRole('dialog', { name: /^Retry “Payments Import 1” ·/ });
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
  it('sorts from the sort control and asks the server for that order', async () => {
    renderPage();
    await ready();
    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'created:asc' } });

    expect(filters().sort).toBe('created');
    expect(filters().order).toBe('asc');
  });



  it('explains an empty window and offers to reset the filters', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [], summary: { ...summary, total: 0 } }));
    renderPage();
    const guidance = await screen.findByRole('heading', { name: 'No jobs in this window' });
    const block = guidance.closest('.ajm-empty') as HTMLElement;

    fireEvent.click(within(block).getByRole('button', { name: /Reset filters/ }));
    expect(filters().range).toBe('7d');
    expect(filters().states).toEqual([]);
  });

  it('paints the empty state inside the table slot, under the column header', async () => {
    // F5: the guidance used to paint below the whole workspace, at y≈936 in a 900 px viewport — a
    // screen of header, empty body and "Showing 0 of 0" with the explanation out of sight.
    jobsMock.mockResolvedValue(listResponse({
      jobs: [],
      summary: { ...summary, total: 0 },
      pagination: {
        returned: 0, available: 0, hasMore: false, cursorExpired: false, truncated: false,
        generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    const { container } = renderPage();
    const guidance = await screen.findByRole('heading', { name: 'No jobs in this window' });
    const slot = container.querySelector('.ajm-table-slot') as HTMLElement;

    expect(slot).toHaveAttribute('data-empty', 'true');
    expect(slot.contains(guidance)).toBe(true);
    // The column header stays, so the list does not collapse into a bare sentence.
    expect(within(slot).getAllByRole('columnheader').length).toBeGreaterThan(3);
    // The reset control sits with the sentence that explains the emptiness.
    expect(within(slot).getByRole('button', { name: /Reset filters/ })).toBeInTheDocument();
  });

  it('names the search term that emptied the list', async () => {
    jobsMock.mockResolvedValue(listResponse({
      jobs: [],
      summary: { ...summary, total: 0 },
      pagination: {
        returned: 0, available: 0, hasMore: false, cursorExpired: false, truncated: false,
        generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    renderPage({ initialFilters: { ...defaultFilters, q: 'invoice-99', states: ['FAILED'] } });

    const guidance = await screen.findByRole('heading', { name: 'No jobs match “invoice-99”' });
    const block = guidance.closest('.ajm-empty') as HTMLElement;
    // The window and the state filter are named too: "No jobs in this window" hid all three facts.
    expect(block.textContent).toContain('“invoice-99”');
    expect(block.textContent).toContain('failed');
    expect(block.textContent).toContain('the last 24 hours');
    expect(within(block).getByRole('button', { name: /Reset filters/ })).toBeInTheDocument();
  });




  it('opens a job from the table and comes back to the list', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: /^Open / })[0]);

    expect(screen.getByTestId('job')).toHaveTextContent('job-1');
    // The route now names the job, so the list is replaced by the detail.
    await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' });

    // The popup lives on the body, not inside the list: AEM's transformed layout panel would
    // otherwise scope its fixed backdrop to the content area.
    const dialog = screen.getByRole('dialog', { name: 'Job detail' });
    expect(dialog.closest('.ajm-dialog')?.parentElement).toBe(document.body);
    // The list is still there behind it - that is the point of the popup.
    expect(screen.getByRole('grid', { name: 'Jobs' })).toBeInTheDocument();

    // The escape hatch: the same job as the route's page, with the id unchanged.
    fireEvent.click(within(dialog).getByRole('button', { name: 'Open full page' }));
    expect(screen.queryByRole('dialog', { name: 'Job detail' })).toBeNull();
    expect(screen.getByTestId('job')).toHaveTextContent('job-1');
    expect(await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Back to jobs/ }));
    await waitFor(() => expect(screen.getByTestId('job')).toBeEmptyDOMElement());
    await ready();
  });
});

describe('the list header', () => {
  it('words the heading from the active filters instead of "All jobs"', async () => {
    // F1: the heading said "All jobs · 3 matching" under every filter, so a Failed filter read as a
    // claim about the whole queue. It now says what the rows are.
    jobsMock.mockResolvedValue(listResponse({
      jobs: [job(1), job(2)],
      summary: { ...summary, total: 2, failed: 2 },
      pagination: {
        returned: 2, available: 2, hasMore: false, cursorExpired: false, truncated: false,
        generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    renderPage({ initialFilters: { ...defaultFilters, states: ['FAILED'] } });

    const heading = await screen.findByRole('heading', { level: 2, name: /2 failed jobs/ });
    expect(heading).toHaveTextContent('the last 24 hours');
    expect(heading).not.toHaveTextContent('All jobs');
  });

  it('names the search term and the topic in the same heading', async () => {
    renderPage({
      initialFilters: { ...defaultFilters, q: 'invoice', topics: ['com/acme/payments/import'], range: '7d' },
    });
    const heading = await screen.findByRole('heading', { level: 2, name: /3 jobs/ });
    expect(heading).toHaveTextContent('“invoice”');
    expect(heading).toHaveTextContent('Payments Import');
    expect(heading).toHaveTextContent('the last 7 days');
  });

  it('prints how old the list is and counts down to the next refresh', async () => {
    // F21: "is this view live?" was only answerable from the refresh icon's tooltip.
    jobsMock.mockResolvedValue(listResponse({
      generatedAt: new Date(Date.now() - 10_000).toISOString(),
    }));
    renderPage({ autoRefresh: 30 });
    await ready();
    expect(await screen.findByText(/refresh in (19|20)s/)).toBeInTheDocument();
  });

  it('keeps the line in place when auto-refresh is off, and says so', async () => {
    jobsMock.mockResolvedValue(listResponse({
      generatedAt: new Date(Date.now() - 10_000).toISOString(),
    }));
    renderPage({ autoRefresh: 0 });
    await ready();
    const line = await screen.findByText(/auto-refresh off/);
    expect(line).toHaveAttribute('data-liveness', 'fresh');
  });

  it('marks a list older than its cadence as stale by class, not by colour', async () => {
    jobsMock.mockResolvedValue(listResponse({
      generatedAt: new Date(Date.now() - 300_000).toISOString(),
    }));
    renderPage({ autoRefresh: 5 });
    await ready();
    const line = await screen.findByText(/refresh in 0s/);
    expect(line).toHaveAttribute('data-liveness', 'stale');
    expect(line.className).toContain('ajm-liveness--stale');
  });
});

describe('the columns and density controls', () => {
  it('hides a column from the table and stores the choice per instance', async () => {
    // F16: `lib/columns.ts` was built and unwired — the page hard-coded its column set and
    // `density="comfortable"`, so a hidden column and a compact row never happened.
    renderPage();
    await ready();
    const table = () => screen.getByRole('grid', { name: 'Jobs' });
    expect(table().querySelector('[data-col="queue"]')).not.toBeNull();

    fireEvent.click(screen.getByRole('checkbox', { name: 'Queue' }));
    await waitFor(() => expect(table().querySelector('[data-col="queue"]')).toBeNull());
    expect(JSON.parse(window.localStorage.getItem('ajm.instance-1.columns') ?? '[]')).not.toContain('queue');
  });

  it('will not let a structural column be hidden', async () => {
    renderPage();
    await ready();
    for (const label of ['Select', 'Status', 'Job', 'Actions']) {
      expect(screen.getByRole('checkbox', { name: label })).toBeDisabled();
    }
  });

  it('switches density and stores it', async () => {
    renderPage();
    await ready();
    expect(screen.getByRole('grid', { name: 'Jobs' })).toHaveAttribute('data-density', 'comfortable');

    fireEvent.click(screen.getByRole('radio', { name: 'Compact' }));
    expect(screen.getByRole('grid', { name: 'Jobs' })).toHaveAttribute('data-density', 'compact');
    expect(window.localStorage.getItem('ajm.instance-1.density')).toBe('compact');
  });

  it('opens with the layout this browser stored', async () => {
    window.localStorage.setItem('ajm.instance-1.columns', JSON.stringify(['select', 'job', 'status']));
    window.localStorage.setItem('ajm.instance-1.density', 'compact');
    renderPage();
    await ready();

    const table = screen.getByRole('grid', { name: 'Jobs' });
    expect(table).toHaveAttribute('data-density', 'compact');
    // The stored set is normalised: the structural columns come back, the rest stay hidden.
    expect(table.querySelector('[data-col="topic"]')).toBeNull();
    expect(table.querySelector('[data-col="actions"]')).not.toBeNull();
  });

  it('reorders columns with the move controls and stores the order', async () => {
    renderPage();
    await ready();
    const headerCols = () => [...screen.getByRole('grid', { name: 'Jobs' })
      .querySelectorAll('.ajm-table__header [role="columnheader"]')]
      .map((header) => header.getAttribute('data-col'));
    expect(headerCols().slice(0, 4)).toEqual(['select', 'job', 'created', 'status']);

    fireEvent.click(screen.getByRole('button', { name: 'Move Status up' }));
    await waitFor(() => expect(headerCols().slice(0, 4)).toEqual(['select', 'job', 'status', 'created']));
    const stored = JSON.parse(window.localStorage.getItem('ajm.instance-1.columns') ?? '[]') as string[];
    expect(stored.indexOf('status')).toBeLessThan(stored.indexOf('created'));
  });
});

describe('the selection bar', () => {
  it('reserves its own row, so selecting a row cannot push the table down', async () => {
    // F9: the bar used to be inserted between the filters and the table, moving the table — and the
    // row just clicked — by ~77 px.
    const { container } = renderPage();
    await ready();
    const slot = container.querySelector('.ajm-bulkbar-slot') as HTMLElement;
    expect(slot).toHaveAttribute('data-active', 'false');

    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
    expect(slot).toHaveAttribute('data-active', 'true');
    expect(slot.contains(bulkBar())).toBe(true);
  });

  it('states each skip count once, on the disclosure of the action it belongs to', async () => {
    // F10: "3 selected · 3 will be skipped" above a disclosure about Retry said the same thing twice,
    // and only one of them named the action.
    jobsMock.mockResolvedValue(listResponse({
      jobs: [
        job(1),
        job(2, { state: 'ACTIVE', terminal: false, allowedActions: ['STOP'], blockedReasons: {} }),
      ],
    }));
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));

    const bar = bulkBar();
    // Nothing to say beyond the per-button counts: no unnamed summary line.
    expect(bar.querySelector('[data-selection-summary]')).toBeNull();
    // One disclosure per action that would skip a row, each naming that action.
    const labels: Record<string, string> = { STOP: 'Stop', RETRY: 'Retry', REQUEUE: 'Requeue', REMOVE: 'Remove' };
    const disclosures = [...bar.querySelectorAll('[data-bulk-skipped]')];
    expect(disclosures.map((node) => node.getAttribute('data-bulk-skipped')))
      .toEqual(['STOP', 'RETRY', 'REQUEUE', 'REMOVE']);
    disclosures.forEach((node) => {
      const action = node.getAttribute('data-bulk-skipped') ?? '';
      expect(node.textContent).toContain(`1 will be skipped for ${labels[action]}`);
    });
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

/**
 * P1/P2 — the behaviour half of the motion pass.
 *
 * The rules themselves live in `styles.css` (and are budgeted by `motion-budget.test.ts`); what is
 * asserted here is only what the component owes them: *when* the settle flag is on, and that the
 * empty state carries a stable entrance hook. Getting these wrong is silent — a flag that never
 * clears fades every poll, one that fires on arrival double-animates the skeleton — so they are
 * pinned rather than eyeballed.
 */
describe('the list’s motion hooks', () => {
  /** The slot survives every poll and every swap; it is the element the stylesheet fades. */
  const slotOf = (container: HTMLElement) => container.querySelector('.ajm-table-slot') as HTMLElement;

  const emptyResponse = () => listResponse({
    jobs: [],
    summary: { ...summary, total: 0 },
    pagination: {
      returned: 0, available: 0, hasMore: false, cursorExpired: false, truncated: false,
      generatedAt: '2026-12-11T09:00:00Z',
    },
  });

  it('does not re-settle on arrival: the skeleton is that entrance', async () => {
    const { container } = renderPage();
    await ready();

    expect(slotOf(container)).toHaveAttribute('data-settle', 'false');
  });

  it('re-settles when the query identity changes, and clears itself', async () => {
    const { container } = renderPage();
    await ready();
    const slot = slotOf(container);

    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'created:asc' } });

    await waitFor(() => expect(slot).toHaveAttribute('data-settle', 'true'));
    // Short-lived by design: one motion token, then the group is left alone. A flag that stuck
    // would keep the slot mid-fade and every later change would be invisible.
    await waitFor(() => expect(slot).toHaveAttribute('data-settle', 'false'), { timeout: 2000 });
  });

  it('does not re-settle for a render that is not a query change', async () => {
    const { container } = renderPage();
    await ready();
    const slot = slotOf(container);

    // A selection is a render storm — and none of it may fade the rows the operator is reading.
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
    expect(await screen.findByRole('group', { name: 'Selection actions' })).toBeInTheDocument();

    expect(slot).toHaveAttribute('data-settle', 'false');
  });

  it('does not re-settle when the same window is re-fetched (a poll)', async () => {
    const { container } = renderPage();
    await ready();
    const slot = slotOf(container);

    const flips: string[] = [];
    const observer = new MutationObserver(() => flips.push(slot.getAttribute('data-settle') ?? ''));
    observer.observe(slot, { attributes: true, attributeFilter: ['data-settle'] });

    // A poll is an invalidation of the same query key: a fresh response object, the same request
    // identity. Nothing about the arrangement changed, so nothing may fade.
    await act(async () => {
      await client.invalidateQueries({ queryKey: ['jobs'] });
    });
    observer.disconnect();

    expect(flips).toEqual([]);
    expect(slot).toHaveAttribute('data-settle', 'false');
  });

  it('gives the empty state a stable entrance hook', async () => {
    jobsMock.mockResolvedValue(emptyResponse());
    const { container } = renderPage();
    await screen.findByRole('heading', { name: 'No jobs in this window' });

    const empty = container.querySelector('.ajm-table--empty') as HTMLElement;
    // A constant, not a state flag: the element is created when the empty state appears and
    // survives every later poll, so the CSS animation runs once per appearance and never again.
    expect(empty).toHaveAttribute('data-empty-enter', 'true');
    expect(container.querySelectorAll('[data-empty-enter]')).toHaveLength(1);
  });
});

describe('filtering from the count strip', () => {
  it('writes the same status filter as the chip row, and clears it from the same cell', async () => {
    jobsMock.mockResolvedValue(
      listResponse({
        stateCounts: { total: 9, active: 2, queued: 3, succeeded: 1, failed: 1, stopped: 2 },
      }),
    );
    renderPage();
    await ready();

    const strip = screen.getByRole('region', { name: 'Job summary' });
    const cell = within(strip).getByRole('button', { name: 'Failed: 1 in this window' });
    expect(cell).toHaveAttribute('aria-pressed', 'false');

    fireEvent.click(cell);
    // The selection is `filters.states` — the same field the chip row writes — so the next poll,
    // a saved view and a reload all see it.
    expect(filters().states).toEqual(['FAILED']);
    expect(screen.getByRole('button', { name: 'Failed' })).toHaveAttribute('aria-pressed', 'true');
    expect(within(strip).getByRole('button', { name: 'Failed: 1 in this window' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );

    fireEvent.click(screen.getByRole('button', { name: 'Failed: 1 in this window' }));
    expect(filters().states).toEqual([]);
  });

  it('stacks with another state the way the chips do', async () => {
    jobsMock.mockResolvedValue(
      listResponse({
        stateCounts: { total: 9, active: 2, queued: 3, succeeded: 1, failed: 1, stopped: 2 },
      }),
    );
    renderPage();
    await ready();

    fireEvent.click(screen.getByRole('button', { name: 'Queued: 3 in this window' }));
    fireEvent.click(screen.getByRole('button', { name: 'Failed: 1 in this window' }));
    expect(filters().states).toEqual(['QUEUED', 'FAILED']);
  });
});
