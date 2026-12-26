import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useState } from 'react';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  ActionPlan, ActionResponse, Job, ListResponse, Meta, QuarantineRecord, Summary,
} from '../api/types';
import { JobsPage } from '../components/JobsPage';
import { defaultFilters, type Filters } from '../lib/urlState';
import { capabilities } from './fixtures';

/**
 * `JobsPage` on its own: single-job actions, the confirm dialog and its dry-run plan, the segments, the
 * load-more footer, and the persisted preferences. The API module is mocked at its boundary, so
 * the hooks and the query cache are the real ones.
 */

// One shared client mock (src/test/apiClientMock.ts); the factory is hoisted, so the
// module is imported dynamically.
vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock({ apiBase: '/api', newRequestId: () => 'req-bulk' }));

import {
  downloadCsv, fetchJob, fetchJobs, fetchQuarantine, fetchStats, planAction, postAction, redrive,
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
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import' }],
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
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import' }],
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
    features: { quarantine: true },
    readOnlyMode: false,
    runModes: 'author',
    ...over,
  };
}

const plan: ActionPlan = {
  action: 'RETRY', dryRun: true, allowed: 1, blocked: 0,
  items: [{ jobId: 'job-1', action: 'RETRY', allowed: true, reason: 'OK' }],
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
    overall: {}, topics: [], health: {}, capabilities, generatedAt: '2026-12-11T09:00:00Z',
  });
  vi.mocked(fetchQuarantine).mockResolvedValue({
    records: [], total: 0, truncated: false, fingerprints: [], generatedAt: '2026-12-11T09:00:00Z',
  });
  vi.mocked(planAction).mockResolvedValue(plan);
  vi.mocked(postAction).mockResolvedValue(actionResponse);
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
  onNotify?: (tone: 'success' | 'error' | 'info' | 'warning', title: string, detail?: string) => void;
}

const announcements: string[] = [];

function Harness({
  initialFilters = defaultFilters,
  initialJobId = null,
  meta: metaProp,
  autoRefresh = 0,
  onNotify,
}: HarnessProps) {
  const [filters, setFilters] = useState<Filters>(initialFilters);
  const [jobId, setJobId] = useState<string | null>(initialJobId);
  // The sidebar owns the segment now; the harness stands in for it. Scheduled is gone (#13).
  const [segment, setSegment] = useState<'now' | 'parked'>('now');
  return (
    <>
      <nav aria-label="Harness views">
        <button type="button" onClick={() => setSegment('now')}>Jobs</button>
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
        notify={onNotify ?? (() => undefined)}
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

/** The list has arrived once the loaded grid (not the busy skeleton grid) is in the DOM. */
const ready = () => waitFor(() => {
  const grid = screen.getByRole('grid', { name: 'Jobs' });
  expect(grid).not.toHaveAttribute('aria-busy');
  return grid;
});

describe('the KPI strip and its filters', () => {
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
    // A payload that cannot say how many jobs sit in each state (an older server, or a grouped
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

  it('keeps the strip mounted with zero counts when a filter matches nothing', async () => {
    jobsMock.mockResolvedValue(listResponse({
      jobs: [],
      summary: { total: 0, active: 0, queued: 0, succeeded: 0, failed: 0, stopped: 0 },
      stateCounts: { total: 0, active: 0, queued: 0, succeeded: 0, failed: 0, stopped: 0 },
      pagination: {
        returned: 0, available: 0, hasMore: false, cursorExpired: false, truncated: false,
        generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    renderPage({ initialFilters: { ...defaultFilters, q: 'zzzz-nomatch' } });
    await screen.findByRole('heading', { name: 'No jobs match “zzzz-nomatch”' });

    const strip = screen.getByRole('region', { name: 'Job summary' });
    expect(within(strip).getByRole('group', { name: '0 Failed in this window' })).toBeInTheDocument();
    expect(within(strip).queryAllByRole('button')).toHaveLength(0);
  });
});

describe('the confirm dialog', () => {
  it('shows the server’s dry-run plan before anything is written', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: /^Retry / })[0]);

    const dialog = await screen.findByRole('dialog', { name: /^Retry “Payments Import 1” ·/ });
    await waitFor(() => expect(within(dialog).getByText(/1 job will be retried/)).toBeInTheDocument());
    expect(planAction).toHaveBeenCalledWith('RETRY', ['job-1']);
  });

  it('will not submit without a reason of the server’s minimum length', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: /^Retry / })[0]);

    const dialog = await screen.findByRole('dialog');
    const submit = within(dialog).getByRole('button', { name: 'Retry' });
    expect(submit).toBeDisabled();

    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    expect(submit).toBeEnabled();
  });

  it('submits one job with the reason and the request id minted for the dialog', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: /^Retry / })[0]);

    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Retry' }));

    await waitFor(() => expect(postAction).toHaveBeenCalledWith(
      'RETRY', ['job-1'], 'vendor incident', { requestId: 'req-bulk' },
    ));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('keeps the dialog open and reports a refused action', async () => {
    vi.mocked(postAction).mockRejectedValue(new Error('The queue is suspended.'));
    renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: /^Retry / })[0]);

    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Retry' }));

    await waitFor(() => expect(within(dialog).getByText('The queue is suspended.')).toBeInTheDocument());
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('closes without submitting when the dialog is cancelled', async () => {
    renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: /^Retry / })[0]);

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

    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'started:desc' } });
    expect(filters().sort).toBe('started');
    expect(filters().order).toBe('desc');

    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'finished:desc' } });
    expect(filters().sort).toBe('finished');
    expect(filters().order).toBe('desc');
  });

  it('explains an empty window and resets every filter dimension to the defaults', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [], summary: { ...summary, total: 0 } }));
    renderPage({
      initialFilters: {
        ...defaultFilters, states: ['FAILED'], rawStates: ['GIVEN_UP'], topics: ['com/acme/import'],
        range: '7d', from: '2026-12-01T00:00:00Z', to: '2026-12-02T00:00:00Z',
        site: 'site-a', owner: 'team-a', slaOnly: true, group: 'fingerprint', pageSize: 50,
        sort: 'created', order: 'desc',
      },
    });
    await waitFor(() => expect(document.querySelector('.ajm-table__empty .ajm-empty')).not.toBeNull());
    const block = document.querySelector('.ajm-table__empty .ajm-empty') as HTMLElement;

    fireEvent.click(within(block).getByRole('button', { name: /Reset filters/ }));
    expect(filters()).toEqual(defaultFilters);
  });

  it('paints the empty state inside the table slot, under the column header', async () => {
    // The guidance used to paint below the whole workspace, at y≈936 in a 900 px viewport — a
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
    const dialog = screen.getByRole('dialog', { name: /^Job detail/ });
    expect(dialog.closest('.ajm-dialog')?.parentElement).toBe(document.body);
    // The list is still there behind it - that is the point of the popup.
    expect(screen.getByRole('grid', { name: 'Jobs' })).toBeInTheDocument();

    // The escape hatch: the same job as the route's page, with the id unchanged.
    fireEvent.click(within(dialog).getByRole('button', { name: 'Open full page' }));
    expect(screen.queryByRole('dialog', { name: /^Job detail/ })).toBeNull();
    expect(screen.getByTestId('job')).toHaveTextContent('job-1');
    expect(await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Back to jobs/ }));
    await waitFor(() => expect(screen.getByTestId('job')).toBeEmptyDOMElement());
    await ready();
  });
});

describe('the list header', () => {
  it('words the heading from the active filters instead of "All jobs"', async () => {
    // The heading said "All jobs · 3 matching" under every filter, so a Failed filter read as a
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
    // "is this view live?" was only answerable from the refresh icon's tooltip.
    jobsMock.mockResolvedValue(listResponse({
      summary: { ...summary, active: 0, queued: 0 },
      generatedAt: new Date(Date.now() - 10_000).toISOString(),
    }));
    renderPage({ autoRefresh: 30 });
    await ready();
    expect(await screen.findByText(/refresh in (19|20)s/)).toBeInTheDocument();
  });

 it('counts down on the chosen cadence even while work is in flight', async () => {
    jobsMock.mockResolvedValue(listResponse({
      summary: { ...summary, active: 1, queued: 0 },
      generatedAt: new Date().toISOString(),
    }));
    renderPage({ autoRefresh: 30 });
    await ready();
    expect(await screen.findByText(/refresh in (29|30)s/)).toHaveAttribute('data-liveness', 'fresh');
  });

 it('keeps the line in place when auto-refresh is off, and does not start an interval', async () => {
    const interval = vi.spyOn(window, 'setInterval');
    try {
    jobsMock.mockResolvedValue(listResponse({
      generatedAt: new Date(Date.now() - 10_000).toISOString(),
    }));
    renderPage({ autoRefresh: 0 });
    await ready();
    const line = await screen.findByText(/auto-refresh off/);
    expect(line).toHaveAttribute('data-liveness', 'fresh');
      expect(interval.mock.calls.filter(([, ms]) => ms === 1000)).toHaveLength(0);
    } finally {
      interval.mockRestore();
    }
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
    // `lib/columns.ts` was built and unwired — the page hard-coded its column set and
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
    for (const label of ['Status', 'Job', 'Actions']) {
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
      .querySelectorAll('.ajm-table__header [role="columnheader"][data-col]')]
      .map((header) => header.getAttribute('data-col'));
    expect(headerCols().slice(0, 4)).toEqual(['job', 'created', 'status', 'topic']);

    fireEvent.click(screen.getByRole('button', { name: 'Move Status up' }));
    await waitFor(() => expect(headerCols().slice(0, 4)).toEqual(['job', 'status', 'created', 'topic']));
    const stored = JSON.parse(window.localStorage.getItem('ajm.instance-1.columns') ?? '[]') as string[];
    expect(stored.indexOf('status')).toBeLessThan(stored.indexOf('created'));
  });

  it('dismisses the Columns & density popover on Escape and outside click', async () => {
    renderPage();
    await ready();
    const details = document.querySelector('.ajm-tablesettings') as HTMLDetailsElement;
    const summary = details.querySelector('summary') as HTMLElement;

    details.open = true;
    fireEvent.keyDown(details, { key: 'Escape' });
    expect(details.open).toBe(false);
    expect(summary).toHaveFocus();

    details.open = true;
    fireEvent.mouseDown(document.body);
    expect(details.open).toBe(false);
  });
});

describe('no bulk selection controls', () => {
  it('renders no select column, checkbox or bulk bar', async () => {
    const { container } = renderPage();
    await ready();
    expect(screen.queryByRole('checkbox', { name: /^Select/ })).toBeNull();
    expect(container.querySelector('[data-col="select"]')).toBeNull();
    expect(container.querySelector('.ajm-bulkbar-slot')).toBeNull();
    expect(screen.queryByRole('group', { name: 'Selection actions' })).toBeNull();
  });
});

describe('the parked segment', () => {
  const parked: QuarantineRecord = {
    id: 'q-1', jobId: 'job-9', topic: 'com/acme/payments/import', topicLabel: 'Payments Import',
    fingerprint: 'fp-1', capturedAt: '2026-12-11T08:00:00Z', resultMessage: 'Vendor said no',
  } as QuarantineRecord;

  it('offers no Scheduled segment anywhere', async () => {
    renderPage();
    await ready();
    expect(screen.queryByRole('button', { name: /Scheduled/ })).toBeNull();
    expect(screen.queryByRole('heading', { name: 'Nothing scheduled' })).toBeNull();
  });

  it('explains an empty parked list', async () => {
    renderPage();
    await ready();

    fireEvent.click(screen.getByRole('button', { name: /Parked/ }));
    expect(await screen.findByRole('heading', { name: 'No parked failures' })).toBeInTheDocument();
  });

  it('says when the parked list is capped instead of silently truncating', async () => {
    vi.mocked(fetchQuarantine).mockResolvedValue({
      records: [parked], total: 250, truncated: true, fingerprints: [],
    } as never);
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('button', { name: 'Parked' }));

    const notice = await screen.findByText(/Showing 1 of 250 captured failures/);
    expect(notice).toHaveAttribute('data-parked-truncated', 'true');
  });

  it('redrives a parked failure, and shows one that was already redriven', async () => {
    vi.mocked(fetchQuarantine).mockResolvedValue({
      records: [parked, { ...parked, id: 'q-2', redriveJobId: 'job-77' } as QuarantineRecord],
      total: 2, truncated: false, fingerprints: [], canRedrive: true, generatedAt: '2026-12-11T09:00:00Z',
    });
    renderPage();
    await ready();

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

    await waitFor(() => expect(redrive).toHaveBeenCalledWith('q-1', 'vendor fixed', 'req-bulk'));
  });
});

/**
 * The behaviour half of the motion pass.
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

    // Opening the action dialog is a render that is not a query change: the rows stay put.
    fireEvent.click(screen.getAllByRole('button', { name: /^Retry / })[0]);
    expect(await screen.findByRole('dialog')).toBeInTheDocument();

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

describe('the count strip and the status chips', () => {
  it('keeps the strip as read-only context and filters from the single Status chip row', async () => {
    jobsMock.mockResolvedValue(
      listResponse({
        stateCounts: { total: 9, active: 2, queued: 3, succeeded: 1, failed: 1, stopped: 2 },
      }),
    );
    renderPage();
    await ready();

    const strip = screen.getByRole('region', { name: 'Job summary' });
    // No duplicate status controls: the strip reports, the chip row filters.
    expect(within(strip).queryAllByRole('button')).toHaveLength(0);
    expect(within(strip).getByRole('group', { name: '1 Failed in this window' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Failed' }));
    // The selection is `filters.states`, so the next poll, a saved view and a reload all see it.
    expect(filters().states).toEqual(['FAILED']);
    expect(screen.getByRole('button', { name: 'Failed' })).toHaveAttribute('aria-pressed', 'true');
    // Facet counts stay pre-filter, so selecting Failed does not blank the other states.
    expect(within(strip).getByRole('group', { name: '1 Failed in this window' })).toBeInTheDocument();
    expect(within(strip).getByRole('group', { name: '3 Queued in this window' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Failed' }));
    expect(filters().states).toEqual([]);
  });

  it('combines states through the chip row', async () => {
    jobsMock.mockResolvedValue(
      listResponse({
        stateCounts: { total: 9, active: 2, queued: 3, succeeded: 1, failed: 1, stopped: 2 },
      }),
    );
    renderPage();
    await ready();

    fireEvent.click(screen.getByRole('button', { name: 'Queued' }));
    fireEvent.click(screen.getByRole('button', { name: 'Failed' }));
    expect(filters().states).toEqual(['QUEUED', 'FAILED']);
  });
});

describe('the CSV export and related-topic links', () => {
  it('offers Export CSV with the active filters and downloads directly under the cap', async () => {
    renderPage();
    await ready();
    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'started:desc' } });
    // Export CSV is briefly disabled while the new query is in flight.
    const link = await waitFor(() => screen.getByRole('link', { name: /Export CSV/ }));
    const href = link.getAttribute('href') ?? '';
    expect(href).toContain('/api/list.csv?');
    expect(href).toContain('sort=started');
    expect(href).toContain('order=desc');
    expect(href).toContain('limit=5000');
    expect(link).toHaveAttribute('download');
    const preventNavigation = (event: Event) => event.preventDefault();
    link.addEventListener('click', preventNavigation);
    try {
      fireEvent.click(link);
    } finally {
      link.removeEventListener('click', preventNavigation);
    }
    // Under the cap: no warning dialog, the browser download proceeds.
    expect(screen.queryByText('Export a partial list?')).toBeNull();
  });

 it('disables Export CSV while a new window is still fetching', async () => {
    let release: ((value: never) => void) | undefined;
    jobsMock.mockResolvedValueOnce(listResponse())
      .mockImplementationOnce(() => new Promise((resolve) => { release = resolve as never; }));
    renderPage();
    await ready();
    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'started:desc' } });
    await waitFor(() => expect(screen.queryByRole('link', { name: /Export CSV/ })).toBeNull());
    expect(screen.getByRole('button', { name: /Export CSV/ })).toBeDisabled();
    release?.(listResponse() as never);
  });

  it('reports a failed CSV export without losing the list', async () => {
    const notices: Array<{ tone: string; title: string; detail?: string }> = [];
    vi.mocked(downloadCsv).mockRejectedValueOnce(new Error('Not allowed'));
    renderPage({ onNotify: (tone, title, detail) => notices.push({ tone, title, detail }) });
    await ready();
    const link = screen.getByRole('link', { name: /Export CSV/ });
    fireEvent.click(link);
    await waitFor(() => expect(downloadCsv).toHaveBeenCalledWith(
      expect.stringContaining('/api/list.csv?'), 'jobs.csv'));
    await waitFor(() => expect(notices).toContainEqual({
      tone: 'error', title: 'Export failed', detail: 'Not allowed',
    }));
    expect(link).toBeInTheDocument();
  });

  it('disables Export CSV when the filtered list has no rows', async () => {
    jobsMock.mockResolvedValue(listResponse({
      jobs: [],
      summary: { ...summary, total: 0 },
      pagination: {
        returned: 0, available: 0, hasMore: false, cursorExpired: false, truncated: false,
        generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    renderPage();
    await screen.findByRole('heading', { name: 'No jobs in this window' });

    expect(screen.queryByRole('link', { name: /Export CSV/ })).toBeNull();
    expect(screen.getByRole('button', { name: /Export CSV/ })).toBeDisabled();
  });

  it('warns before a truncated download and sends the confirmed export through downloadCsv', async () => {
    jobsMock.mockResolvedValue(listResponse({
      pagination: {
        returned: 3, available: 5001, hasMore: false, cursorExpired: false, truncated: false,
        generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    const notices: Array<{ tone: string; title: string; detail?: string }> = [];
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    try {
      renderPage({ onNotify: (tone, title, detail) => notices.push({ tone, title, detail }) });
      await ready();
      const link = screen.getByRole('link', { name: /Export CSV/ });

      // First click: over the cap, so the server would truncate; warn instead of a silent partial.
      fireEvent.click(link);
      const dialog = await screen.findByRole('dialog', { name: 'Export a partial list?' });
      expect(within(dialog).getByText(/Only the first 5000 of 5001 matching jobs/)).toBeInTheDocument();
      fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(clickSpy).not.toHaveBeenCalled();
      expect(downloadCsv).not.toHaveBeenCalled();

      // Confirming downloads the truncated CSV through the same fetch-based helper so errors stay visible.
      fireEvent.click(link);
      const again = await screen.findByRole('dialog', { name: 'Export a partial list?' });
      fireEvent.click(within(again).getByRole('button', { name: 'Export first 5000' }));
      await waitFor(() => expect(downloadCsv).toHaveBeenCalledWith(
        expect.stringContaining('/api/list.csv?'), 'jobs.csv'));
      expect(vi.mocked(downloadCsv).mock.calls.at(-1)?.[0]).toContain('limit=5000');
      expect(clickSpy).not.toHaveBeenCalled();
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

      // A rejected over-cap export (for example an expired session) is reported, not swallowed.
      vi.mocked(downloadCsv).mockRejectedValueOnce(new Error(
        'The export returned an unexpected response; your session may have expired.'));
      fireEvent.click(link);
      const failed = await screen.findByRole('dialog', { name: 'Export a partial list?' });
      fireEvent.click(within(failed).getByRole('button', { name: 'Export first 5000' }));
      await waitFor(() => expect(notices).toContainEqual({
        tone: 'error', title: 'Export failed',
        detail: 'The export returned an unexpected response; your session may have expired.',
      }));
    } finally {
      clickSpy.mockRestore();
    }
  });

  it('lands on the topic list from the job detail related links and resets unrelated filters', async () => {
    renderPage({
      initialJobId: 'job-1',
      initialFilters: {
        ...defaultFilters, q: 'stale-search', site: 'site-a', owner: 'ops', slaOnly: true,
        group: 'fingerprint', states: ['FAILED'], range: '1h',
      },
    });
    await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' });

    fireEvent.click(screen.getByRole('button', { name: 'Recent jobs on this topic' }));
    await waitFor(() => expect(JSON.parse(screen.getByTestId('filters').textContent ?? '{}').topics)
      .toEqual(['com/acme/payments/import']));
    expect(filters()).toMatchObject({
      states: [], q: '', site: '', owner: '', slaOnly: false, group: '',
      range: 'all', sort: 'created', order: 'desc',
    });
    expect(screen.getByTestId('job')).toHaveTextContent('');
  });

  it('filters the topic to succeeded runs from the last-successful link', async () => {
    renderPage({ initialJobId: 'job-1' });
    await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' });

    fireEvent.click(screen.getByRole('button', { name: 'Last successful run on this topic' }));
    await waitFor(() => expect(filters().states).toEqual(['SUCCEEDED']));
    expect(filters()).toMatchObject({ topics: ['com/acme/payments/import'], range: 'all' });
  });
});
