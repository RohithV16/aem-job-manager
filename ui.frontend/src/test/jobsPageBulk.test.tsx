import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useState } from 'react';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type { BulkStatus, Job, ListResponse, Meta, Summary } from '../api/types';
import { JobsPage } from '../components/JobsPage';
import { defaultFilters, type Filters } from '../lib/urlState';
import { capabilities } from './fixtures';

/**
 * T10.7 — the background recovery path.
 *
 * The interactive dialog already chunks a large selection client-side; this is the second shape the
 * doc describes: one request, a server-side batch, and a progress strip this tab polls. The tests
 * drive the real component against a mocked API boundary, so the button, the dialog, the poll and the
 * cancel are the ones an operator gets.
 */

vi.mock('../api/client', async () =>
  (await import('./apiClientMock')).apiClientMock({ apiBase: '/api', newRequestId: () => 'req-bulk' }));

import { bulkStatus, cancelBulk, fetchJob, fetchJobs, fetchQuarantine, fetchScheduled, fetchStats, planAction, postAction, startBulk } from '../api/client';

function job(index: number): Job {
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
  };
}

/** 30 failures: more than `maxBulkActions` (25), so the background path is offered. */
const jobs = Array.from({ length: 30 }, (_, index) => job(index + 1));

const summary: Summary = {
  total: 30, active: 0, queued: 0, succeeded: 0, failed: 30, stopped: 0,
};

function listResponse(): ListResponse {
  return {
    jobs,
    summary,
    topicGroups: {},
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import', vendorId: 'acme' }],
    vendors: [{ id: 'acme', name: 'Acme Payments', slaMinutes: 60, topicPatterns: ['com/acme/*'] }],
    topicStatistics: [],
    pagination: {
      returned: jobs.length, available: jobs.length, hasMore: false, cursorExpired: false,
      truncated: false, generatedAt: '2026-12-13T09:00:00Z',
    },
    warnings: [],
    partial: false,
    validStates: ['ACTIVE', 'QUEUED', 'SUCCEEDED', 'FAILED', 'STOPPED'],
    capabilities,
    generatedAt: '2026-12-13T09:00:00Z',
  };
}

function meta(): Meta {
  return {
    title: 'Jobs', version: '1.0.0', instanceId: 'instance-1', generatedAt: '2026-12-13T09:00:00Z',
    csrfTokenUrl: '/libs/granite/csrf/token.json', user: { id: 'admin', role: 'admin' },
    capabilities,
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import', vendorId: 'acme' }],
    vendors: [{ id: 'acme', name: 'Acme Payments', slaMinutes: 60, topicPatterns: ['com/acme/*'] }],
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxBulkActions: 25, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
    features: { quarantine: true },
    readOnlyMode: false,
    runModes: 'author',
  };
}

function batch(status: BulkStatus['status'], over: Partial<BulkStatus> = {}): BulkStatus {
  return {
    id: '1765670400000-a1b2c3', action: 'RETRY', status,
    total: 412, processed: status === 'QUEUED' ? 0 : 100,
    applied: status === 'QUEUED' ? 0 : 100, skipped: 0, failed: 0,
    createdBy: 'admin', createdAt: 1765670400000, finishedAt: null, message: null,
    ...over,
  };
}

let client: QueryClient;
const notify = vi.fn();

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

  vi.mocked(fetchJobs).mockResolvedValue(listResponse());
  vi.mocked(fetchJob).mockRejectedValue(new Error('not used'));
  vi.mocked(fetchStats).mockResolvedValue({
    overall: {}, topics: [], history: [], health: {}, capabilities, generatedAt: '2026-12-13T09:00:00Z',
  });
  vi.mocked(fetchScheduled).mockResolvedValue({
    items: [], total: 0, generatedAt: '2026-12-13T09:00:00Z', readOnlyMode: false, writable: true,
    canCancel: true, horizonDays: 30, note: '',
  });
  vi.mocked(fetchQuarantine).mockResolvedValue({
    records: [], total: 0, truncated: false, fingerprints: [], generatedAt: '2026-12-13T09:00:00Z',
  });
  vi.mocked(planAction).mockResolvedValue({ action: 'RETRY', dryRun: true, items: [], allowed: 0, blocked: 0 });
  vi.mocked(postAction).mockRejectedValue(new Error('the interactive path is not under test'));
  // The batch carries the 30 selected ids, so its own counts start at 30 - not at a made-up total.
  vi.mocked(startBulk).mockResolvedValue(
    batch('RUNNING', { total: 30, processed: 25, applied: 25, message: null }),
  );
  vi.mocked(bulkStatus).mockResolvedValue(
    batch('DONE', { total: 30, processed: 30, applied: 30, message: 'Applied 30, skipped 0, failed 0.' }),
  );
  vi.mocked(cancelBulk).mockResolvedValue({
    changed: true,
    batch: batch('CANCELLED', { total: 30, processed: 25, applied: 25, message: 'Cancelled after 25 jobs.' }),
  });
});

afterEach(() => {
  client.clear();
});

function Harness() {
  const [filters, setFilters] = useState<Filters>(defaultFilters);
  const [jobId, setJobId] = useState<string | null>(null);
  return (
    <JobsPage
      meta={meta()}
      filters={filters}
      onFilters={setFilters}
      onJobs={() => undefined}
      onAnnounce={() => undefined}
      jobId={jobId}
      onOpenJob={setJobId}
      onCloseJob={() => setJobId(null)}
      autoRefresh={0}
      refreshSignal={0}
      onStatus={() => undefined}
      notify={notify}
    />
  );
}

function renderPage() {
  return render(
    <QueryClientProvider client={client}>
      <Harness />
    </QueryClientProvider>,
  );
}

const ready = () => screen.findByRole('checkbox', { name: 'Select all visible jobs' });
const bulkBar = () => screen.getByRole('group', { name: 'Selection actions' });

/** Select everything, then open the background dialog and confirm with a reason. */
async function startBackgroundRecovery() {
  renderPage();
  await ready();
  fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));
  fireEvent.click(within(bulkBar()).getByRole('button', { name: 'Recover in background' }));

  const dialog = await screen.findByRole('dialog', { name: 'Recover 30 jobs in the background' });
  fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor recovered' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Recover in background' }));
  return dialog;
}

describe('a selection wider than one request', () => {
  it('offers the background path and submits it with the caller’s reason', async () => {
    await startBackgroundRecovery();

    await waitFor(() => expect(startBulk).toHaveBeenCalledWith(
      'RETRY', jobs.map((entry) => entry.id), 'vendor recovered', 'req-bulk',
    ));
    expect(notify).toHaveBeenCalledWith('info', 'Recovery started', expect.stringContaining('30 jobs'));
  });

  it('does not offer the background path for a selection one request can carry', async () => {
    vi.mocked(fetchJobs).mockResolvedValue({
      ...listResponse(),
      jobs: jobs.slice(0, 10),
      summary: { ...summary, total: 10, failed: 10 },
      pagination: { ...listResponse().pagination, returned: 10, available: 10 },
    });

    renderPage();
    await ready();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all visible jobs' }));

    expect(within(bulkBar()).queryByRole('button', { name: 'Recover in background' })).toBeNull();
    // The interactive button is still there for the normal case.
    expect(within(bulkBar()).getByRole('button', { name: /^Retry/ })).toBeInTheDocument();
  });
});

describe('the progress strip', () => {
  it('renders the batch’s own counts and a cancel control while it runs', async () => {
    await startBackgroundRecovery();

    const strip = await screen.findByText(/Recovery running/);
    const row = strip.closest('[data-bulk-batch]') as HTMLElement;
    expect(row).toHaveAttribute('data-bulk-batch', '1765670400000-a1b2c3');
    expect(row).toHaveTextContent('25 / 30 processed');
    expect(within(row).getByRole('button', { name: 'Cancel' })).toBeInTheDocument();
  });

  it('polls the status and reports the finished batch', async () => {
    await startBackgroundRecovery();
    await screen.findByText(/Recovery running/);

    // The strip polls every two seconds while the batch is QUEUED or RUNNING.
    await waitFor(() => expect(bulkStatus).toHaveBeenCalledWith('1765670400000-a1b2c3'), { timeout: 4000 });
    await waitFor(() => expect(screen.getByText(/Recovery done/)).toBeInTheDocument(), { timeout: 4000 });
    expect(screen.getByText(/30 \/ 30 processed/)).toBeInTheDocument();
    // A finished batch is dismissible, not cancellable.
    expect(screen.queryByRole('button', { name: 'Cancel' })).toBeNull();
    expect(notify).toHaveBeenCalledWith('info', 'Background recovery done', expect.any(String));
  }, 10_000);

  it('cancels the batch from the strip', async () => {
    await startBackgroundRecovery();
    const strip = (await screen.findByText(/Recovery running/)).closest('[data-bulk-batch]') as HTMLElement;

    fireEvent.click(within(strip).getByRole('button', { name: 'Cancel' }));

    await waitFor(() => expect(cancelBulk).toHaveBeenCalledWith('1765670400000-a1b2c3'));
    await waitFor(() => expect(screen.getByText(/Recovery cancelled/)).toBeInTheDocument());
    expect(screen.queryByRole('button', { name: 'Cancel' })).toBeNull();
  });

  it('keeps a refused start in the dialog', async () => {
    vi.mocked(startBulk).mockRejectedValue(new Error('A background recovery may contain at most 2000 jobs.'));
    await startBackgroundRecovery();

    const dialog = await screen.findByRole('dialog', { name: 'Recover 30 jobs in the background' });
    await waitFor(() => expect(within(dialog).getByText(/at most 2000 jobs/)).toBeInTheDocument());
    expect(screen.queryByText(/Recovery running/)).toBeNull();
  });
});
