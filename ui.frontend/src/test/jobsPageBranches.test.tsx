import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useState } from 'react';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  ActionResponse, Job, ListResponse, Meta, QuarantineRecord, ScheduledJob, Summary,
} from '../api/types';
import { JobsPage } from '../components/JobsPage';
import { DEFAULT_VIEW } from '../lib/views';
import { defaultFilters, type Filters } from '../lib/urlState';

/**
 * The short-circuit paths `JobsPage` takes when the payload is unusual: a capped window, a refused
 * cursor, a batch response without summaries, a schedule that could not be cancelled, a selection
 * wider than the loaded window. Assertions are on what the operator sees.
 */

vi.mock('../api/client', () => ({
  fetchMeta: vi.fn(),
  fetchJobs: vi.fn(),
  fetchJob: vi.fn(),
  fetchStats: vi.fn(),
  fetchAudit: vi.fn(),
  fetchScheduled: vi.fn(),
  fetchQuarantine: vi.fn(),
  fetchQueue: vi.fn(),
  fetchDiagnostics: vi.fn(),
  fetchHealth: vi.fn(),
  postAction: vi.fn(),
  planAction: vi.fn(),
  purgeAudit: vi.fn(),
  redrive: vi.fn(),
  cancelSchedule: vi.fn(),
  grantElevation: vi.fn(),
  revokeElevation: vi.fn(),
  newRequestId: () => 'req-bulk',
  auditCsvUrl: () => '/api/audit.csv',
  apiBase: '/api',
  exportBase: '/api',
  isMockMode: () => false,
  JOB_STATES: ['ACTIVE', 'QUEUED', 'SUCCEEDED', 'FAILED', 'STOPPED'],
  ApiError: class ApiError extends Error {},
}));

import {
  cancelSchedule, fetchJob, fetchJobs, fetchQuarantine, fetchScheduled, fetchStats, planAction,
  postAction, redrive,
} from '../api/client';

const capabilities = {
  role: 'admin' as const, canView: true, canStop: true, canRetry: true, canRemove: true,
  canRequeue: true, canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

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
    blockedReasons: {},
    phases: [],
    ...over,
  };
}

const jobs = [job(1), job(2), job(3)];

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

const plan = {
  action: 'RETRY' as const, dryRun: true, allowed: 3, blocked: 0,
  items: jobs.map((entry) => ({ jobId: entry.id, action: 'RETRY' as const, allowed: true, reason: 'OK' as const })),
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
    overall: {}, topics: [], history: [], health: {}, capabilities, generatedAt: '2026-12-11T09:00:00Z',
  } as never);
  vi.mocked(fetchScheduled).mockResolvedValue({
    items: [], total: 0, generatedAt: '2026-12-11T09:00:00Z', readOnlyMode: false, writable: true,
    canCancel: true, horizonDays: 30, note: '',
  });
  vi.mocked(fetchQuarantine).mockResolvedValue({
    records: [], total: 0, truncated: false, fingerprints: [], generatedAt: '2026-12-11T09:00:00Z',
  } as never);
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
  initialView?: string | null;
  meta?: Meta;
  shellMotion?: 'full' | 'subtle' | 'off';
}

function Harness({
  initialFilters = defaultFilters, initialJobId = null, initialView = null, meta: metaProp,
  shellMotion,
}: HarnessProps) {
  const [filters, setFilters] = useState<Filters>(initialFilters);
  const [jobId, setJobId] = useState<string | null>(initialJobId);
  const [view, setView] = useState<string | null>(initialView);
  const [refreshSignal, setRefreshSignal] = useState(0);
  const content = (
    <>
      <JobsPage
        meta={metaProp ?? meta()}
        filters={filters}
        onFilters={setFilters}
        view={view}
        onApplyView={(next, nextView) => { setFilters(next); setView(nextView); }}
        onJobs={() => undefined}
        onViewsChanged={() => undefined}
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
      <output data-testid="view">{view ?? ''}</output>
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
const ready = () => screen.findByRole('checkbox', { name: 'Select all visible jobs' });
const bulkBar = () => screen.getByRole('group', { name: 'Selection actions' });

function selectAll() {
  fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
}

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
    expect(banner.closest('[role="status"]')).toHaveTextContent('Narrow the filters to see the rest.');
    expect(screen.getByRole('table', { name: 'Jobs' })).toHaveAttribute('aria-rowcount');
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
    await screen.findByRole('table', { name: 'Jobs' });

    fireEvent.click(await screen.findByRole('button', { name: /Load 297 more/ }));
    const notice = await screen.findByText('The list was reset.');
    expect(notice.closest('[data-cursor-notice]')).toHaveAttribute('data-cursor-notice', 'page');
    expect(notice.closest('[data-cursor-notice]')).toHaveTextContent(/reset to page one/);

    fireEvent.click(within(notice.closest('[data-cursor-notice]') as HTMLElement)
      .getByRole('button', { name: /Dismiss/ }));
    expect(screen.queryByText('The list was reset.')).toBeNull();
  });
});

describe('scheduled and parked tables with unusual rows', () => {
  const scheduled: ScheduledJob = {
    id: 'sched-1', topic: 'com/acme/payments/import', topicLabel: 'Payments Import',
    nextExecution: '2026-12-12T10:00:00Z', suspended: true,
  } as ScheduledJob;

  const parked: QuarantineRecord = {
    id: 'q-1', jobId: 'job-9', topic: 'com/acme/payments/import', topicLabel: '',
    fingerprint: 'fp-1', capturedAt: '2026-12-11T08:00:00Z', propertiesOmitted: true,
  } as QuarantineRecord;

  it('shows a suspended schedule, the singular scope hint, and cancels from the dialog’s own button', async () => {
    vi.mocked(fetchScheduled).mockResolvedValue({
      items: [scheduled], total: 2, generatedAt: '2026-12-11T09:00:00Z', readOnlyMode: false,
      writable: true, canCancel: true, horizonDays: 30, note: '', filteredOut: 1,
    } as never);
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });
    fireEvent.click(screen.getByRole('button', { name: /Scheduled/ }));

    expect(await screen.findByText('suspended')).toBeInTheDocument();
    expect(screen.getByText(/schedule is on topics outside this/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Scheduled/ })).toHaveTextContent('2');

    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    const dialog = await screen.findByRole('dialog', { name: /Cancel schedule for Payments Import/ });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(cancelSchedule).not.toHaveBeenCalled();
  });

  it('pluralises the scope hint and refreshes the schedule on demand', async () => {
    vi.mocked(fetchScheduled).mockResolvedValue({
      items: [], total: 0, generatedAt: '2026-12-11T09:00:00Z', readOnlyMode: false,
      writable: true, canCancel: false, horizonDays: 30, note: '', filteredOut: 2,
    } as never);
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });
    fireEvent.click(screen.getByRole('button', { name: /Scheduled/ }));

    expect(await screen.findByText(/schedules are on topics outside this/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancel' })).toBeNull();
    const before = vi.mocked(fetchScheduled).mock.calls.length;
    fireEvent.click(screen.getByRole('button', { name: /Refresh/ }));
    await waitFor(() => expect(vi.mocked(fetchScheduled).mock.calls.length).toBeGreaterThan(before));
  });

  it('never claims the instance has nothing scheduled while the payload withholds out-of-scope schedules', async () => {
    // The live SDK answers items:[], total:0, filteredOut:2: two schedules exist on this instance,
    // just not on a topic this console operates on. The empty state must not deny them.
    vi.mocked(fetchScheduled).mockResolvedValue({
      items: [], total: 0, generatedAt: '2026-12-11T09:00:00Z', readOnlyMode: false,
      writable: true, canCancel: false, horizonDays: 30, note: '', filteredOut: 2,
    } as never);
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });
    fireEvent.click(screen.getByRole('button', { name: /Scheduled/ }));

    expect(await screen.findByRole('heading', { name: 'Nothing in scope' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Nothing scheduled' })).toBeNull();
    expect(screen.queryByText(/No Sling job is waiting for a future time on this instance/)).toBeNull();
    expect(screen.getByText(/schedules? (is|are) on topics outside this/)).toBeInTheDocument();
  });

  it('reports a failed schedule read', async () => {
    vi.mocked(fetchScheduled).mockRejectedValue(new Error('scheduled endpoint refused'));
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });
    fireEvent.click(screen.getByRole('button', { name: /Scheduled/ }));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('scheduled endpoint refused');
  });

  it('cancels a schedule and reports the server’s verdict', async () => {
    vi.mocked(fetchScheduled).mockResolvedValue({
      items: [scheduled], total: 1, generatedAt: '2026-12-11T09:00:00Z', readOnlyMode: false,
      writable: true, canCancel: true, horizonDays: 30, note: '',
    } as never);
    vi.mocked(cancelSchedule).mockResolvedValue({ cancelled: 0, message: 'It had already fired.' } as never);
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });
    fireEvent.click(screen.getByRole('button', { name: /Scheduled/ }));

    fireEvent.click(await screen.findByRole('button', { name: 'Cancel' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'no longer needed' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel schedule' }));

    await waitFor(() => expect(notified).toContainEqual({ tone: 'info', title: 'It had already fired.', detail: undefined }));
  });

  it('reports a refused cancel instead of closing silently', async () => {
    vi.mocked(fetchScheduled).mockResolvedValue({
      items: [scheduled], total: 1, generatedAt: '2026-12-11T09:00:00Z', readOnlyMode: false,
      writable: true, canCancel: true, horizonDays: 30, note: '',
    } as never);
    vi.mocked(cancelSchedule).mockRejectedValue(new Error('The schedule is gone.'));
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });
    fireEvent.click(screen.getByRole('button', { name: /Scheduled/ }));

    fireEvent.click(await screen.findByRole('button', { name: 'Cancel' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'no longer needed' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel schedule' }));

    await waitFor(() => expect(notified).toContainEqual({
      tone: 'error', title: 'Cancel failed', detail: 'The schedule is gone.',
    }));
  });

  it('renders a parked record with no label, no message and a truncated payload', async () => {
    vi.mocked(fetchQuarantine).mockResolvedValue({
      records: [parked], total: 1, truncated: false, fingerprints: [],
      canRedrive: false, generatedAt: '2026-12-11T09:00:00Z', filteredOut: 2,
    } as never);
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });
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

  it('reports a failed parked read', async () => {
    vi.mocked(fetchQuarantine).mockRejectedValue(new Error('quarantine endpoint refused'));
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });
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
    await screen.findByRole('table', { name: 'Jobs' });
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
    await screen.findByRole('table', { name: 'Jobs' });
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

describe('a batch outcome the server describes result by result', () => {
  it('counts applied, skipped and refused rows without any summary, and keeps the record', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [job(1, { allowedActions: ['RETRY'] })] }));
    vi.mocked(postAction).mockResolvedValue({
      results: [
        { jobId: 'job-1', action: 'RETRY', outcome: 'STOP_REQUESTED', message: 'Stopping.', verified: true, auditRecorded: true },
        { jobId: 'job-2', action: 'RETRY', outcome: 'ERROR', reason: 'TERMINAL', message: 'Too late.', auditRecorded: false },
        { jobId: 'job-3', action: 'RETRY', outcome: 'VANISHED', reason: 'OK', message: 'Gone.', auditRecorded: true },
      ],
      success: true,
      message: '3 jobs considered.',
      replayed: true,
    } as unknown as ActionResponse);

    renderPage();
    await ready();
    selectAll();
    fireEvent.click(within(bulkBar()).getByRole('button', { name: /^Retry/ }));
    const dialog = await screen.findByRole('dialog');
    confirmWithReason(dialog, 'Retry');

    const result = await screen.findByText('Retry finished');
    const panel = result.closest('[data-action-result]') as HTMLElement;
    expect(panel).toHaveTextContent('1 applied');
    expect(panel).toHaveTextContent('1 skipped');
    expect(panel).toHaveTextContent('1 refused');
    expect(panel).toHaveTextContent('The job has to finish first');

    // The toast names what was applied, what was skipped, and why the rest was refused.
    const outcome = notified.find((entry) => entry.title.includes('applied'));
    expect(outcome?.title).toContain('1 stop requested');
    expect(outcome?.detail).toContain('job-2: TERMINAL: Too late.');
    // A non-applied outcome with reason OK is explained by its outcome instead.
    expect(outcome?.detail).toContain('job-3: VANISHED: Gone.');
    expect(notified).toContainEqual({
      tone: 'info', title: 'Replayed',
      detail: 'This request was already applied; the stored result was returned and nothing ran again.',
    });
    expect(notified).toContainEqual({
      tone: 'warning', title: 'Audit incomplete',
      detail: '1 action(s) were not recorded; check the audit service user mapping.',
    });

    fireEvent.click(within(panel).getByRole('button', { name: /Dismiss/ }));
    expect(screen.queryByText('Retry finished')).toBeNull();
  });

  it('splits a batch the server would cap and reports how many requests it took', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [job(1), job(2), job(3)] }));
    renderPage({ meta: meta({ limits: { ...meta().limits, maxBulkActions: 2 } }) });
    await ready();
    selectAll();
    fireEvent.click(within(bulkBar()).getByRole('button', { name: /^Retry/ }));

    const dialog = await screen.findByRole('dialog');
    confirmWithReason(dialog, 'Retry');

    await waitFor(() => expect(postAction).toHaveBeenCalledTimes(2));
    expect(notified).toContainEqual({
      tone: 'info', title: 'Submitting in batches', detail: '3 jobs in 2 requests of up to 2.',
    });
    // Each request carries its own replay id so a retry replays only that batch.
    expect(vi.mocked(postAction).mock.calls[0][4]).toEqual({ requestId: 'req-bulk:0' });
    expect(vi.mocked(postAction).mock.calls[1][4]).toEqual({ requestId: 'req-bulk:1' });
    const outcome = notified.find((entry) => entry.title.includes('applied'));
    expect(outcome?.title).toContain('2 batches');
  });

  it('keeps the dialog open when a later batch fails', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [job(1), job(2), job(3)] }));
    vi.mocked(postAction)
      .mockResolvedValueOnce(actionResponse)
      .mockRejectedValueOnce(new Error('The second batch was refused.'));
    renderPage({ meta: meta({ limits: { ...meta().limits, maxBulkActions: 2 } }) });
    await ready();
    selectAll();
    fireEvent.click(within(bulkBar()).getByRole('button', { name: /^Retry/ }));

    const dialog = await screen.findByRole('dialog');
    confirmWithReason(dialog, 'Retry');

    expect(await within(await screen.findByRole('dialog')).findByText('The second batch was refused.'))
      .toBeInTheDocument();
  });

  it('closes the open job when the batch removed it from the history', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [job(1)] }));
    renderPage({ initialJobId: 'job-1' });

    fireEvent.click(await screen.findByRole('button', { name: 'Remove' }));
    const dialog = await screen.findByRole('dialog', { name: 'Remove 1 job' });
    expect(within(dialog).getByText(/Remove “Payments Import 1” from the job history/)).toBeInTheDocument();
    confirmWithReason(dialog, 'Remove');

    await waitFor(() => expect(screen.getByTestId('job')).toBeEmptyDOMElement());
  });
});

describe('the confirm dialog’s copy for each action', () => {
  it('names the job for a stop, a requeue and a schedule, and offers a time for the schedule', async () => {
    const scheduledJob = job(1, {
      state: 'ACTIVE', terminal: false, stoppable: true,
      allowedActions: ['STOP', 'REQUEUE', 'SCHEDULE'], blockedReasons: {},
    });
    jobsMock.mockResolvedValue(listResponse({ jobs: [scheduledJob] }));
    vi.mocked(fetchJob).mockResolvedValue(scheduledJob);
    renderPage({ initialJobId: 'job-1' });

    fireEvent.click(await screen.findByRole('button', { name: 'Stop' }));
    let dialog = await screen.findByRole('dialog', { name: 'Stop 1 job' });
    expect(within(dialog).getByText(/Active work may be interrupted/)).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    fireEvent.click(screen.getByRole('button', { name: 'Requeue' }));
    dialog = await screen.findByRole('dialog', { name: 'Requeue 1 job' });
    expect(within(dialog).getByText(/Create a new job from “Payments Import 1”/)).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    fireEvent.click(screen.getByRole('button', { name: 'Schedule' }));
    dialog = await screen.findByRole('dialog', { name: 'Schedule 1 job' });
    expect(within(dialog).getByText(/It is not queued until it fires/)).toBeInTheDocument();

    const at = within(dialog).getByLabelText(/Run at|when/i);
    const when = new Date(Date.now() + 3_600_000).toISOString().slice(0, 16);
    fireEvent.change(at, { target: { value: when } });
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'later tonight' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Schedule' }));

    await waitFor(() => expect(postAction).toHaveBeenCalled());
    const sent = vi.mocked(postAction).mock.calls[0][3];
    expect(sent).toBe(new Date(when).toISOString());
  });
});

describe('a selection wider than the loaded window', () => {
  it('offers to select every matching row and counts the ones it has not loaded', async () => {
    jobsMock.mockResolvedValue(listResponse({
      pagination: {
        returned: 3, available: 100, hasMore: false, cursorExpired: false, truncated: false,
        generatedAt: '2026-12-11T09:00:00Z',
      },
    }));
    renderPage();
    await ready();
    selectAll();

    fireEvent.click(within(bulkBar()).getByRole('button', { name: 'Select all 100 matching' }));
    expect(within(bulkBar()).getByText('3 selected')).toBeInTheDocument();
    const summaryCell = bulkBar().querySelector('[data-selection-summary]') as HTMLElement;
    expect(summaryCell.textContent).toContain('97 matching not loaded');
  });

  it('hides an action the role may not take instead of disabling it', async () => {
    jobsMock.mockResolvedValue(listResponse({ capabilities: { ...capabilities, canRequeue: false } }));
    renderPage({ meta: meta({ capabilities: { ...capabilities, canRequeue: false } }) });
    await ready();
    selectAll();

    expect(within(bulkBar()).queryByRole('button', { name: /^Requeue/ })).toBeNull();
    expect(within(bulkBar()).getByRole('button', { name: /^Retry/ })).toBeInTheDocument();
  });

  it('explains every row a batch would skip, capped at eight named rows', async () => {
    const mixed = [
      ...Array.from({ length: 10 }, (_, index) => job(index + 1, { allowedActions: ['STOP'] })),
      job(20, { allowedActions: ['RETRY'] }),
      job(21, { allowedActions: ['RETRY'] }),
    ];
    jobsMock.mockResolvedValue(listResponse({ jobs: mixed, summary: { ...summary, total: 12 } }));
    renderPage();
    await ready();
    selectAll();

    const skipped = bulkBar().querySelector('[data-bulk-skipped]') as HTMLElement;
    // Requeue is the action with the most rows to skip, so that is the line the bar explains.
    expect(skipped).toHaveAttribute('data-bulk-skipped', 'REQUEUE');
    expect(within(skipped).getByText(/12 will be skipped for Requeue/)).toBeInTheDocument();
    expect(within(skipped).getByText('…and 4 more')).toBeInTheDocument();
    expect(skipped.querySelectorAll('li')).toHaveLength(9);
    // The selection's live-region sentence says the same thing, once.
    expect(bulkBar().querySelector('[data-selection-status]')).toHaveTextContent(/12 will be skipped/i);
  });
});

describe('views, triage and the KPI strip wiring', () => {
  it('applies a saved view and deletes the active one', async () => {
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Vendor incident' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    const view = await screen.findByRole('button', { name: 'Vendor incident' });
    expect(screen.getByTestId('view')).toHaveTextContent('vendor-incident');

    // Applying it keeps the name in the route.
    fireEvent.click(view);
    expect(screen.getByTestId('view')).toHaveTextContent('vendor-incident');

    // Deleting the active view clears the name too.
    fireEvent.click(screen.getByRole('button', { name: 'Delete view Vendor incident' }));
    await waitFor(() => expect(screen.getByTestId('view')).toBeEmptyDOMElement());
  });

  it('keeps the form open with the reason a view cannot be saved', async () => {
    const stored = Array.from({ length: 12 }, (_, index) => ({
      id: `saved-${index}`, name: `Saved ${index}`, savedAt: 1, filters: defaultFilters,
    }));
    window.localStorage.setItem('ajm.instance-1.views', JSON.stringify(stored));
    renderPage();
    await screen.findByRole('table', { name: 'Jobs' });

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'One too many' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Delete a view first');
  });

  it('drops a view name the table no longer matches', async () => {
    renderPage({ initialView: DEFAULT_VIEW.id, initialFilters: { ...defaultFilters, q: 'import' } });
    await waitFor(() => expect(screen.getByTestId('view')).toBeEmptyDOMElement());
  });

  it('refines the same bucket again to clear it, and clears it from the lane’s own button', async () => {
    renderPage();
    await ready();
    const lane = screen.getByRole('button', { name: /Finished with a failure/ });
    fireEvent.click(lane);
    expect(filters().triage).toBe('failed');

    fireEvent.click(screen.getByRole('button', { name: /Finished with a failure/ }));
    expect(filters().triage).toBe('');

    fireEvent.click(screen.getByRole('button', { name: /Finished with a failure/ }));
    const refinement = (await screen.findByText(/Refined to/)).closest('p') as HTMLElement;
    fireEvent.click(within(refinement).getByRole('button', { name: /Show all/ }));
    expect(filters().triage).toBe('');
  });

  it('toggles one status from the KPI strip and clears every status from the total card', async () => {
    // A non-pristine window, so the console does not land on its default preset first.
    renderPage({ initialFilters: { ...defaultFilters, range: 'all' } });
    await ready();

    const card = screen.getByRole('button', { name: 'Failed: 1. Filter by Failed' });
    fireEvent.click(card);
    expect(filters().states).toContain('FAILED');
    fireEvent.click(screen.getByRole('button', { name: 'Failed: 1. Filter by Failed' }));
    expect(filters().states).not.toContain('FAILED');

    fireEvent.click(screen.getByRole('button', { name: 'Failed: 1. Filter by Failed' }));
    fireEvent.click(screen.getByRole('button', { name: 'Total: 3. Clear status filters' }));
    expect(filters().states).toEqual([]);
  });

  it('explains an empty refinement and offers to clear it', async () => {
    jobsMock.mockResolvedValue(listResponse({ jobs: [], summary: { ...summary, total: 0 } }));
    renderPage({ initialFilters: { ...defaultFilters, triage: 'failed' } });

    expect(await screen.findByRole('heading', { name: 'Nothing in this bucket' })).toBeInTheDocument();
    fireEvent.click(screen.getAllByRole('button', { name: /Clear refinement/ }).at(-1) as HTMLElement);
    expect(filters().triage).toBe('');
  });
});

describe('lifecycle: first paint, polling and the return to the list', () => {
  it('drops the skeleton without a crossfade when motion is off', async () => {
    const { container } = renderPage({ shellMotion: 'off' });
    await screen.findByRole('table', { name: 'Jobs' });
    // No transition layer: the skeleton is gone as soon as the first payload lands.
    await waitFor(() => expect(container.querySelector('.ajm-table-skel')).toBeNull());
    expect(container.querySelector('.ajm-table-skel--leaving')).toBeNull();
    expect(container.querySelector('.ajm-table-slot')).toHaveAttribute('data-skeleton', 'false');
  });

  it('crossfades the skeleton out when motion is allowed', async () => {
    const { container } = renderPage({ shellMotion: 'full' });
    await screen.findByRole('table', { name: 'Jobs' });
    // The skeleton starts leaving immediately, then unmounts after the enter budget.
    await waitFor(() => expect(container.querySelector('.ajm-table-skel')).toBeNull());
  });

  it('announces a state change once, notices an arrival, and queues a change inside the window', async () => {
    jobsMock.mockResolvedValueOnce(listResponse());
    const { container } = renderPage();
    await ready();
    expect(container.querySelectorAll('[data-job-id]')).toHaveLength(3);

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

  it('returns focus to the row the job was opened from', async () => {
    const { container } = renderPage();
    await ready();
    fireEvent.click(screen.getAllByRole('button', { name: 'Open details' })[0]);

    fireEvent.click(await screen.findByRole('button', { name: /Back to jobs/ }));

    await waitFor(() => {
      const row = container.querySelector('[data-row-index="0"]');
      expect(row).toHaveFocus();
    });
    expect(container.querySelector('[data-row-index="0"]')).toHaveAttribute('tabindex', '0');
  });
});
