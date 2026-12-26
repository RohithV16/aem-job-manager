import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useState } from 'react';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  ActionResponse, ListResponse, Meta, QuarantineRecord, Summary,
} from '../api/types';
import { JobsPage } from '../components/JobsPage';
import { defaultFilters, type Filters } from '../lib/urlState';
import { capabilities, job } from './fixtures';

/**
 * The short-circuit paths `JobsPage` takes when the payload is unusual: a capped window, a refused
 * cursor, an action response without a summary, a schedule that could not be cancelled and the
 * single-job action outcome. Assertions are on what the operator sees.
 */

// One shared client mock (src/test/apiClientMock.ts); the factory is hoisted, so the
// module is imported dynamically.
vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock({ apiBase: '/api', auditCsvUrl: () => '/api/audit.csv', newRequestId: () => 'req-bulk' }));

import {
  fetchJob, fetchJobs, fetchQuarantine, fetchStats, planAction, postAction, redrive,
} from '../api/client';


const summary: Summary = { total: 3, active: 1, queued: 0, succeeded: 1, failed: 1, stopped: 0 };


const jobs = [job(1), job(2), job(3)];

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

const plan = {
  action: 'RETRY' as const, dryRun: true, allowed: 1, blocked: 0,
  items: [{ jobId: 'job-1', action: 'RETRY' as const, allowed: true, reason: 'OK' as const }],
};

const actionResponse: ActionResponse = {
  results: [
    { jobId: 'job-1', action: 'RETRY', outcome: 'RETRIED', message: 'Queued.', verified: true, auditRecorded: true },
  ],
  success: true,
  message: '1 job updated.',
  summary: { applied: 1, skipped: 0, failed: 0 },
};

let client: QueryClient;
const jobsMock = vi.mocked(fetchJobs);
let notified: Array<{ tone: string; title: string; detail?: string }> = [];
let announcements: string[] = [];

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
  notified = [];
  announcements = [];

  jobsMock.mockResolvedValue(listResponse());
  vi.mocked(fetchJob).mockImplementation(async (id: string) => {
    const found = jobs.find((candidate) => candidate.id === id);
    if (!found) throw new Error('Job not found');
    return found;
  });
  vi.mocked(fetchStats).mockResolvedValue({
    overall: {}, topics: [], health: {}, capabilities, generatedAt: '2026-12-11T09:00:00Z',
  } as never);
  vi.mocked(fetchQuarantine).mockResolvedValue({
    records: [], total: 0, truncated: false, fingerprints: [], generatedAt: '2026-12-11T09:00:00Z',
  } as never);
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
  shellMotion?: 'full' | 'off';
}

function Harness({
  initialFilters = defaultFilters, initialJobId = null, meta: metaProp,
  shellMotion,
}: HarnessProps) {
  const [filters, setFilters] = useState<Filters>(initialFilters);
  const [jobId, setJobId] = useState<string | null>(initialJobId);
  const [refreshSignal, setRefreshSignal] = useState(0);
  // The sidebar owns the segment now; the harness stands in for it. Scheduled is gone (#13).
  const [segment, setSegment] = useState<'now' | 'parked'>('now');
  const [counts, setCounts] = useState({ jobs: 0, parked: 0 });
  const content = (
    <>
      <nav aria-label="Harness views">
        <button type="button" onClick={() => setSegment('now')}>Jobs{counts.jobs ? ` ${counts.jobs}` : ''}</button>
        <button type="button" onClick={() => setSegment('parked')}>Parked{counts.parked ? ` ${counts.parked}` : ''}</button>
      </nav>
      <JobsPage
        meta={metaProp ?? meta()}
        filters={filters}
        onFilters={setFilters}
        segment={segment}
        onCounts={setCounts}
        onJobs={() => undefined}
        onAnnounce={(message) => announcements.push(message)}
        jobId={jobId}
        onOpenJob={setJobId}
        onCloseJob={() => setJobId(null)}
        autoRefresh={0}
        refreshSignal={refreshSignal}
        onStatus={() => undefined}
        notify={(tone, title, detail) => notified.push({ tone, title, detail })}
      />
      <output data-testid="filters">{JSON.stringify(filters)}</output>
      <output data-testid="job">{jobId ?? ''}</output>
      <button type="button" onClick={() => setRefreshSignal((value) => value + 1)}>Signal refresh</button>
    </>
  );
  return shellMotion
    ? <div className="ajm-shell" data-motion={shellMotion}>{content}</div>
    : content;
}

function renderPage(props: HarnessProps = {}) {
  return render(
    <QueryClientProvider client={client}>
      <Harness {...props} />
    </QueryClientProvider>,
  );
}

const filters = () => JSON.parse(screen.getByTestId('filters').textContent ?? '{}') as Filters;
const ready = () => waitFor(() => {
  const grid = screen.getByRole('grid', { name: 'Jobs' });
  expect(grid).not.toHaveAttribute('aria-busy');
  return grid;
});


function confirmWithReason(dialog: HTMLElement, label: string, reason = 'incident review') {
  fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: reason } });
  fireEvent.click(within(dialog).getByRole('button', { name: label }));
}

describe('banners for a payload that needs explaining', () => {
  it('words a capped window and falls back to its own copy when the server sends no warning', async () => {
    jobsMock.mockResolvedValue(listResponse({
      warnings: [],
      pagination: {
        returned: 3, available: 300, hasMore: false, cursorExpired: false, truncated: true,
        generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    renderPage();
    const banner = await screen.findByText('The window was capped.');
    expect(banner.closest('[aria-live="polite"]')).toHaveTextContent('Narrow the filters to see the rest.');
    expect(screen.getByRole('grid', { name: 'Jobs' })).toHaveAttribute('aria-rowcount');
  });

  it('names the server’s warning when the window was capped for a reason', async () => {
    jobsMock.mockResolvedValue(listResponse({
      warnings: ['The scan hit its 5000-row ceiling.'],
      pagination: {
        returned: 3, available: 300, hasMore: false, cursorExpired: false, truncated: true,
        generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    renderPage();
    expect(await screen.findByText('The scan hit its 5000-row ceiling.')).toBeInTheDocument();
  });

  it('explains a next-page cursor the server refused, and lets it be dismissed', async () => {
    jobsMock.mockImplementation(async (params) => (
      params.cursor === 'c1'
        ? listResponse({
          jobs: [job(4)],
          pagination: {
            returned: 1, available: 4, hasMore: false, cursorExpired: true, truncated: false,
            generatedAt: '2026-12-11T09:00:00Z',
          },
        })
        : listResponse({
          pagination: {
            returned: 3, available: 300, hasMore: true, nextCursorToken: 'c1', cursorExpired: false,
            truncated: false, generatedAt: '2026-12-11T09:00:00Z',
          },
        })
    ));
    renderPage();
    await ready();

    fireEvent.click(await screen.findByRole('button', { name: /Next/ }));
    const notice = await screen.findByText('The list was reset.');
    expect(notice.closest('[data-cursor-notice]')).toHaveAttribute('data-cursor-notice', 'page');
    expect(notice.closest('[data-cursor-notice]')).toHaveTextContent(/reset to page one/);

    fireEvent.click(within(notice.closest('[data-cursor-notice]') as HTMLElement)
      .getByRole('button', { name: /Dismiss/ }));
    expect(screen.queryByText('The list was reset.')).toBeNull();
  });
});

describe('parked tables with unusual rows', () => {
  const parked: QuarantineRecord = {
    id: 'q-1', jobId: 'job-9', topic: 'com/acme/payments/import', topicLabel: '',
    fingerprint: 'fp-1', capturedAt: '2026-12-11T08:00:00Z', propertiesOmitted: true,
  } as QuarantineRecord;

  it('renders a parked record with no label, no message and a truncated payload', async () => {
    vi.mocked(fetchQuarantine).mockResolvedValue({
      records: [parked], total: 1, truncated: false, fingerprints: [],
      canRedrive: false, generatedAt: '2026-12-11T09:00:00Z', filteredOut: 2,
    } as never);
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('button', { name: /Parked/ }));

    await screen.findByText(/payload truncated/);
    const table = screen.getByRole('table', { name: 'Parked failures' });
    // No topic label: the raw topic names the row instead of an empty cell.
    expect(within(table).getByText('com/acme/payments/import')).toBeInTheDocument();
    expect(within(table).getByText(/payload truncated/)).toBeInTheDocument();
    // No result message: an em dash, not an empty cell.
    expect(within(table).getByText(/^—/)).toBeInTheDocument();
    expect(screen.getByText(/captured failures are on topics outside this/)).toBeInTheDocument();
    // The role cannot redrive on this instance, so no button is offered.
    expect(within(table).queryByRole('button', { name: 'Redrive' })).toBeNull();

    const before = vi.mocked(fetchQuarantine).mock.calls.length;
    fireEvent.click(screen.getByRole('button', { name: /Refresh/ }));
    await waitFor(() => expect(vi.mocked(fetchQuarantine).mock.calls.length).toBeGreaterThan(before));
  });

 it('paginates a large parked list to bound rendered rows', async () => {
    const records = Array.from({ length: 60 }, (_, index) => ({
      ...parked, id: `q-${index}`, fingerprint: `fp-${index}`, jobId: `job-${index}`,
    }));
    vi.mocked(fetchQuarantine).mockResolvedValue({
      records, total: 60, truncated: false, fingerprints: [],
      canRedrive: false, generatedAt: '2026-12-11T09:00:00Z', filteredOut: 0,
    } as never);
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('button', { name: /Parked/ }));
    const table = await screen.findByRole('table', { name: 'Parked failures' });
    await waitFor(() => expect(within(table).getAllByRole('row')).toHaveLength(26)); // header + 25 rows
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(within(table).getAllByRole('row')).toHaveLength(26);
    expect(screen.getByText(/26–50 of 60/)).toBeInTheDocument();
  });

  it('reports a failed parked read', async () => {
    vi.mocked(fetchQuarantine).mockRejectedValue(new Error('quarantine endpoint refused'));
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('button', { name: /Parked/ }));
    expect(await screen.findByRole('alert')).toHaveTextContent('quarantine endpoint refused');
  });

  it('reports a refused redrive instead of closing silently', async () => {
    vi.mocked(fetchQuarantine).mockResolvedValue({
      records: [parked], total: 1, truncated: false, fingerprints: [],
      canRedrive: true, generatedAt: '2026-12-11T09:00:00Z',
    } as never);
    vi.mocked(redrive).mockRejectedValue(new Error('The payload is gone.'));
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('button', { name: /Parked/ }));

    fireEvent.click(await screen.findByRole('button', { name: 'Redrive' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor fixed' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Redrive' }));

    await waitFor(() => expect(notified).toContainEqual({
      tone: 'error', title: 'Redrive failed', detail: 'The payload is gone.',
    }));
  });

  it('reports a redrive that produced no job id as an error', async () => {
    vi.mocked(fetchQuarantine).mockResolvedValue({
      records: [parked], total: 1, truncated: false, fingerprints: [],
      canRedrive: true, generatedAt: '2026-12-11T09:00:00Z',
    } as never);
    vi.mocked(redrive).mockResolvedValue({ quarantineId: 'q-1', message: 'Nothing to redrive.' } as never);
    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('button', { name: /Parked/ }));

    fireEvent.click(await screen.findByRole('button', { name: 'Redrive' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor fixed' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Redrive' }));

    await waitFor(() => expect(notified).toContainEqual({
      tone: 'error', title: 'Nothing to redrive.', detail: undefined,
    }));
  });
});

describe('a single job outcome', () => {
  it('reports the outcome, a replay and a missing audit row', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [job(1, { allowedActions: ['RETRY'] })] }));
    vi.mocked(postAction).mockResolvedValue({
      results: [
        { jobId: 'job-1', action: 'RETRY', outcome: 'VANISHED', reason: 'OK', message: 'Gone.', verified: false, auditRecorded: false },
      ],
      success: false,
      message: '1 job considered.',
      replayed: true,
    } as unknown as ActionResponse);

    renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: /^Retry / })[0]);
    const dialog = await screen.findByRole('dialog');
    confirmWithReason(dialog, 'Retry');

    await waitFor(() => expect(notified).toContainEqual({
      tone: 'warning', title: 'Retry skipped', detail: 'job-1: Vanished: Gone.',
    }));
    expect(notified).toContainEqual({
      tone: 'info', title: 'Replayed',
      detail: 'This request was already applied; the stored result was returned and nothing ran again.',
    });
    expect(notified).toContainEqual({
      tone: 'warning', title: 'Audit incomplete',
      detail: '1 action was not recorded; check the audit service user mapping.',
    });
  });

  it('closes the open job when the action removed it from the history', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [job(1)] }));
    renderPage({ initialJobId: 'job-1' });

    fireEvent.click(await screen.findByRole('button', { name: 'Remove' }));
    const dialog = await screen.findByRole('dialog', { name: /^Remove “Payments Import 1” ·/ });
    expect(within(dialog).getByText(/Remove “Payments Import 1” from the job history/)).toBeInTheDocument();
    confirmWithReason(dialog, 'Remove');

    await waitFor(() => expect(screen.getByTestId('job')).toBeEmptyDOMElement());
  });
});

describe('the confirm dialog’s copy for each action', () => {
 it('names the job for a stop and a requeue, and offers no schedule action', async () => {
    const runningJob = job(1, {
      state: 'ACTIVE', terminal: false,
      allowedActions: ['STOP', 'REQUEUE'], blockedReasons: {},
    });
    jobsMock.mockResolvedValue(listResponse({ jobs: [runningJob] }));
    vi.mocked(fetchJob).mockResolvedValue(runningJob);
    renderPage({ initialJobId: 'job-1' });

    fireEvent.click(await screen.findByRole('button', { name: 'Stop' }));
    let dialog = await screen.findByRole('dialog', { name: /^Stop “Payments Import 1” ·/ });
    expect(within(dialog).getByText(/Active work may be interrupted/)).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    fireEvent.click(screen.getByRole('button', { name: 'Requeue' }));
    dialog = await screen.findByRole('dialog', { name: /^Requeue “Payments Import 1” ·/ });
    expect(within(dialog).getByText(/Create a new job from “Payments Import 1”/)).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    // Scheduling was removed from the console: no Schedule affordance or "Run at" field.
    expect(screen.queryByRole('button', { name: 'Schedule' })).toBeNull();
    expect(document.querySelector('input[type="datetime-local"]')).toBeNull();
  });
});

describe('views, triage and the KPI strip wiring', () => {
  it('uses the chip row as the single status filter and the strip as read-only context', async () => {
    jobsMock.mockResolvedValue(listResponse({
      stateCounts: { total: 5, active: 1, queued: 0, succeeded: 2, failed: 1, stopped: 1 },
    }));
    renderPage({ initialFilters: { ...defaultFilters, range: 'all' } });
    await ready();

    const strip = screen.getByRole('region', { name: 'Job summary' });
    expect(within(strip).queryAllByRole('button')).toHaveLength(0);
    expect(within(strip).getByRole('group', { name: '1 Failed in this window' })).toBeInTheDocument();

    const chip = () => screen.getByRole('button', { name: 'Failed' });
    expect(chip()).toHaveAttribute('aria-pressed', 'false');
    fireEvent.click(chip());
    expect(filters().states).toContain('FAILED');
    expect(chip()).toHaveAttribute('aria-pressed', 'true');
    fireEvent.click(chip());
    expect(filters().states).not.toContain('FAILED');

    // No metric-shaped reset: the strip has no Total cell at all.
    expect(screen.queryByTitle(/Total/)).toBeNull();

    fireEvent.click(chip());
    fireEvent.click(screen.getByRole('button', { name: 'All states (clears the status filter)' }));
    expect(filters().states).toEqual([]);
  });
});

describe('lifecycle: first paint, polling and the return to the list', () => {
  it('drops the skeleton without a crossfade when motion is off', async () => {
    const { container } = renderPage({ shellMotion: 'off' });
    await ready();
    // No transition layer: the skeleton is gone as soon as the first payload lands.
    await waitFor(() => expect(container.querySelector('.ajm-table-skel')).toBeNull());
    expect(container.querySelector('.ajm-table-skel--leaving')).toBeNull();
    expect(container.querySelector('.ajm-table-slot')).toHaveAttribute('data-skeleton', 'false');
  });

  it('crossfades the skeleton out when motion is allowed', async () => {
    const { container } = renderPage({ shellMotion: 'full' });
    await ready();
    // The skeleton starts leaving immediately, then unmounts after the enter budget.
    await waitFor(() => expect(container.querySelector('.ajm-table-skel')).toBeNull());
  });

  it('announces a state change once, notices an arrival, and queues a change inside the window', async () => {
    jobsMock.mockResolvedValueOnce(listResponse());
    const { container } = renderPage();
    await ready();
    expect(container.querySelectorAll('[data-job-id]')).toHaveLength(3);

    const scroll = container.querySelector<HTMLElement>('.ajm-table__scroll');
    expect(scroll).not.toBeNull();
    scroll!.scrollTop = 200;
    fireEvent.scroll(scroll!);

    jobsMock.mockResolvedValue(listResponse({
      jobs: [
        job(1, { state: 'SUCCEEDED', terminal: true }),
        job(2),
        job(3),
        job(4, { created: new Date().toISOString(), state: 'ACTIVE', terminal: false }),
      ],
      summary: { ...summary, total: 4 },
    }));

    fireEvent.click(screen.getByRole('button', { name: 'Signal refresh' }));

    const pill = await screen.findByRole('button', { name: /1 new since you started/ });
    await waitFor(() => expect(announcements).toHaveLength(1));
    expect(announcements[0]).toContain('1 job change');
    expect(announcements[0]).toContain('1 succeeded');

    // Following the pill acknowledges the arrival, so it is not counted again.
    fireEvent.click(pill);
    await waitFor(() => expect(screen.queryByRole('button', { name: /new since you started/ })).toBeNull());

    // A second change inside the 30 s window is queued, not spoken: one sentence per window.
    jobsMock.mockResolvedValue(listResponse({
      jobs: [
        job(1, { state: 'SUCCEEDED', terminal: true }),
        job(2, { state: 'STOPPED', terminal: true }),
        job(3),
      ],
      summary: { ...summary, total: 3 },
    }));
    fireEvent.click(screen.getByRole('button', { name: 'Signal refresh' }));

    await waitFor(() => expect(
      container.querySelector('[data-job-id="job-2"]')?.getAttribute('data-state'),
    ).toBe('STOPPED'));
    expect(announcements).toHaveLength(1);
  });

  it('keeps the new-arrival pill hidden while the list is at the top', async () => {
    jobsMock.mockResolvedValueOnce(listResponse());
    const { container } = renderPage();
    await ready();

    jobsMock.mockResolvedValue(listResponse({
      jobs: [
        job(1, { state: 'SUCCEEDED', terminal: true }),
        job(2),
        job(3),
        job(4, { created: new Date().toISOString(), state: 'ACTIVE', terminal: false }),
      ],
      summary: { ...summary, total: 4 },
    }));
    fireEvent.click(screen.getByRole('button', { name: 'Signal refresh' }));

    await waitFor(() => expect(container.querySelectorAll('[data-job-id]')).toHaveLength(4));
    expect(screen.queryByRole('button', { name: /new since you started/ })).toBeNull();
  });

  it('returns focus to the row the job was opened from', async () => {
    const { container } = renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: /^Open / })[0]);

    const dialog = await screen.findByRole('dialog', { name: /^Job detail/ });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }));

    await waitFor(() => {
      const row = container.querySelector('[data-row-index="0"]');
      expect(row).toHaveFocus();
    });
    expect(container.querySelector('[data-row-index="0"]')).toHaveAttribute('tabindex', '0');
  });
});
