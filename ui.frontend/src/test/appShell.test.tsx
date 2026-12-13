import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Health, Job, ListResponse, Meta, QueueBoard, Summary } from '../api/types';
import App from '../App';
import { defaultFilters } from '../lib/urlState';

/**
 * The shell's own wiring: the theme and cadence it remembers, the toasts it can dismiss, the
 * break-glass dialog, the clipboard fallback, and the command palette's commands — every one of
 * which is a callback in `App` that no other test opens.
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
  newRequestId: () => 'req-1',
  auditCsvUrl: () => '/apps/x/jcr:content/api/audit.csv',
  apiBase: '/apps/x/jcr:content/api',
  exportBase: '/apps/x/jcr:content/api',
  isMockMode: () => false,
  JOB_STATES: ['ACTIVE', 'QUEUED', 'SUCCEEDED', 'FAILED', 'STOPPED'],
  ApiError: class ApiError extends Error {
    status: number;
    code: string;

    constructor(status: number, code: string, message: string) {
      super(message);
      this.status = status;
      this.code = code;
    }
  },
}));

import {
  fetchAudit, fetchHealth, fetchJob, fetchJobs, fetchMeta, fetchQueue, fetchQuarantine,
  fetchScheduled, fetchStats, grantElevation, revokeElevation,
} from '../api/client';

const capabilities = {
  role: 'admin' as const, canView: true, canStop: true, canRetry: true, canRemove: true,
  canRequeue: true, canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

const summary: Summary = { total: 2, active: 1, queued: 0, succeeded: 0, failed: 1, stopped: 0 };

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

const jobs = [job(1), job(2)];

function listResponse(over: Partial<ListResponse> = {}): ListResponse {
  return {
    jobs,
    summary,
    topicGroups: {},
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import', vendorId: 'acme' }],
    vendors: [{ id: 'acme', name: 'Acme Payments', slaMinutes: 60, topicPatterns: ['com/acme/*'] }],
    topicStatistics: [],
    pagination: {
      returned: jobs.length, available: jobs.length, hasMore: false, cursorExpired: false,
      truncated: false, generatedAt: '2026-12-11T09:00:00Z',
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
    title: 'Jobs', version: '9.9.9', instanceId: 'test-instance',
    generatedAt: '2026-12-11T09:00:00Z', csrfTokenUrl: '/libs/granite/csrf/token.json',
    user: { id: 'admin', role: 'admin' },
    capabilities,
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import', vendorId: 'acme' }],
    vendors: [{ id: 'acme', name: 'Acme Payments', slaMinutes: 60, topicPatterns: ['com/acme/*'] }],
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxBulkActions: 25, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
    features: {},
    readOnlyMode: false,
    runModes: 'author,dev',
    ...over,
  };
}

const health: Health = {
  status: 'UP', version: '9.9.9', instanceId: 'test-instance', jobManagerAvailable: true, uptimeMs: 1,
};

let client: QueryClient;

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
  window.history.replaceState(null, '', '/');
  vi.clearAllMocks();

  vi.mocked(fetchMeta).mockResolvedValue(meta());
  vi.mocked(fetchJobs).mockResolvedValue(listResponse());
  vi.mocked(fetchJob).mockImplementation(async (id: string) => {
    const found = jobs.find((candidate) => candidate.id === id);
    if (!found) throw new Error('Job not found');
    return found;
  });
  vi.mocked(fetchStats).mockResolvedValue({ overall: {}, topics: [], history: [], health: {}, capabilities, generatedAt: '2026-12-11T09:00:00Z' } as never);
  vi.mocked(fetchHealth).mockResolvedValue(health);
  vi.mocked(fetchAudit).mockResolvedValue({ records: [], total: 0, truncated: false });
  vi.mocked(fetchQueue).mockResolvedValue({ queues: [], sloState: 'NO_DATA' } as unknown as QueueBoard);
  vi.mocked(fetchScheduled).mockResolvedValue({ items: [], total: 0, canCancel: true, note: '' } as never);
  vi.mocked(fetchQuarantine).mockResolvedValue({ records: [], total: 0, fingerprints: [] } as never);
  vi.mocked(grantElevation).mockResolvedValue({ changed: true, expiresAt: '2026-12-11T10:00:00Z' } as never);
  vi.mocked(revokeElevation).mockResolvedValue({ changed: true } as never);
});

afterEach(() => client.clear());

function renderShell() {
  return render(
    <QueryClientProvider client={client}>
      <App />
    </QueryClientProvider>,
  );
}

const shell = () => document.querySelector<HTMLElement>('.ajm-shell') as HTMLElement;
const jobsReady = () => screen.findByRole('checkbox', { name: 'Select all visible jobs' });

async function openPalette() {
  fireEvent.click(screen.getByRole('button', { name: /Search/ }));
  return screen.findByRole('dialog', { name: 'Command palette' });
}

async function runPaletteEntry(dialog: HTMLElement, name: string | RegExp) {
  const option = await within(dialog).findByRole('option', { name });
  fireEvent.mouseDown(option);
  // Commands run on the next frame, after the palette closes.
  await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Command palette' })).toBeNull());
  await new Promise((resolve) => requestAnimationFrame(() => resolve(null)));
}

describe('remembered preferences', () => {
  it('restores the saved theme and cadence, and persists a change from the header', async () => {
    window.localStorage.setItem('aem.jobmanager.theme', 'dark');
    window.localStorage.setItem('aem.jobmanager.refresh', '5');
    renderShell();

    await jobsReady();
    expect(shell()).toHaveAttribute('data-theme', 'dark');
    const cadence = screen.getByRole('combobox', { name: 'Auto-refresh' }) as HTMLSelectElement;
    expect(cadence.value).toBe('5');

    fireEvent.click(screen.getByRole('button', { name: 'Toggle theme' }));
    expect(shell()).toHaveAttribute('data-theme', 'light');
    expect(window.localStorage.getItem('aem.jobmanager.theme')).toBe('light');

    fireEvent.change(screen.getByRole('combobox', { name: 'Auto-refresh' }), { target: { value: '60' } });
    expect(window.localStorage.getItem('aem.jobmanager.refresh')).toBe('60');
  });

  it('starts light even when the OS asks for dark, and remembers that choice', async () => {
    Object.defineProperty(window, 'matchMedia', {
      configurable: true,
      value: (query: string) => ({
        matches: query.includes('prefers-color-scheme: dark'),
        media: query,
        onchange: null,
        addEventListener: () => undefined,
        removeEventListener: () => undefined,
      }),
    });
    try {
      renderShell();
      await jobsReady();
      expect(shell()).toHaveAttribute('data-theme', 'light');
      // Persisted, so a later OS appearance change cannot flip a console the operator left light.
      expect(window.localStorage.getItem('aem.jobmanager.theme')).toBe('light');
    } finally {
      delete (window as unknown as Record<string, unknown>).matchMedia;
    }
  });

  it('names an environment, a run-mode pair and a publish tier in the header', async () => {
    vi.mocked(fetchMeta).mockResolvedValue(meta({
      runModes: 'author',
      environment: { id: 'prod', region: 'eu', label: 'prod-publish', configured: true, unresolved: false, detail: '' },
      topology: { profile: 'aemaacs', tier: 'publish', links: {} } as never,
    }));
    renderShell();

    await jobsReady();
    expect(screen.getByText('prod-publish')).toHaveAttribute('data-environment', 'prod-publish');
    // Only 'author' was listed: the fallback still names the run mode.
    expect(screen.getByText('author', { selector: '.ajm-brand__meta span' })).toBeInTheDocument();
    expect(screen.getByText(/publish · read-only/)).toHaveAttribute('data-tier', 'publish');
  });

  it('calls out an unresolved environment in the header', async () => {
    vi.mocked(fetchMeta).mockResolvedValue(meta({
      environment: { id: 'dev', region: '', label: '', configured: false, unresolved: true, detail: '' },
    }));
    renderShell();

    expect(await screen.findByText('environment unresolved')).toHaveAttribute('data-environment-unresolved', 'true');
  });

  it('caps motion at subtle when the OS asks for reduced motion', async () => {
    Object.defineProperty(window, 'matchMedia', {
      configurable: true,
      value: () => ({
        matches: true,
        addEventListener: () => undefined,
        removeEventListener: () => undefined,
      }),
    });
    try {
      renderShell();
      await jobsReady();
      expect(shell()).toHaveAttribute('data-motion', 'subtle');
      // The header explains the cap in words, not only in the tooltip.
      expect(screen.getByText(/operating system requests reduced motion/)).toBeInTheDocument();
    } finally {
      delete (window as unknown as Record<string, unknown>).matchMedia;
    }
  });
});

describe('toasts and the clipboard fallback', () => {
  it('offers the link as selectable text when neither clipboard path works, and can dismiss it', async () => {
    renderShell();
    await jobsReady();

    const dialog = await openPalette();
    await runPaletteEntry(dialog, /Copy link to this view/);

    const toast = await screen.findByText('Copy is unavailable on this origin');
    expect(toast.closest('[data-toast-tone]')).toHaveAttribute('data-toast-tone', 'info');

    const fallback = screen.getByLabelText('Link to this view') as HTMLInputElement;
    expect(fallback).toHaveAttribute('readonly');
    expect(fallback.value).toBe(window.location.href);
    // Focusing it selects the whole value, so the operator can copy it by hand.
    fireEvent.focus(fallback);
    expect(fallback.selectionEnd).toBe(fallback.value.length);

    fireEvent.click(screen.getByRole('button', { name: 'Dismiss: Copy is unavailable on this origin' }));
    await waitFor(() => expect(screen.queryByText('Copy is unavailable on this origin')).toBeNull());

    const fallbackBanner = document.querySelector('[data-copy-fallback]') as HTMLElement;
    fireEvent.click(within(fallbackBanner).getByRole('button', { name: /Dismiss/ }));
    await waitFor(() => expect(screen.queryByLabelText('Link to this view')).toBeNull());
  });
});

describe('the break-glass dialog', () => {
  const frozen = meta({
    capabilities: { ...capabilities, writable: false, readOnlyMode: true },
    elevation: { allowElevation: true, maxMinutes: 120, active: false },
  });

  const elevated = meta({
    capabilities: { ...capabilities, writable: false, readOnlyMode: true },
    elevation: {
      allowElevation: true, maxMinutes: 120, active: true, id: 'grant-1',
      actor: 'admin', ticket: 'CHG-7', expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
    },
  });

  it('grants writes, records them in the audit trail, and turns them off again', async () => {
    vi.mocked(fetchMeta).mockResolvedValueOnce(frozen).mockResolvedValue(elevated);
    renderShell();
    await jobsReady();

    fireEvent.click(screen.getByRole('button', { name: /Enable writes/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Enable writes' });
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    fireEvent.change(within(dialog).getByLabelText(/Ticket/), { target: { value: 'CHG-7' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Enable writes' }));

    // The dialog's default window (30 minutes) is what the operator confirmed without changing it.
    await waitFor(() => expect(grantElevation).toHaveBeenCalledWith(30, 'vendor incident', 'CHG-7'));
    expect(await screen.findByText('Writes enabled')).toBeInTheDocument();
    expect(await screen.findByText(/Recorded in the audit trail/)).toBeInTheDocument();
    // The banner outlives the reload of meta and names the remaining window.
    expect(await screen.findByText(/min left/)).toHaveAttribute('data-elevation-minutes');
    expect(screen.getByText(/CHG-7/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Disable' }));
    await waitFor(() => expect(revokeElevation).toHaveBeenCalled());
    expect(await screen.findByText('Writes disabled')).toBeInTheDocument();
  });

  it('reports a refused grant inside the dialog and closes on cancel', async () => {
    vi.mocked(fetchMeta).mockResolvedValue(frozen);
    vi.mocked(grantElevation).mockRejectedValue(new Error('The audit path is not writable.'));
    renderShell();
    await jobsReady();

    fireEvent.click(screen.getByRole('button', { name: /Enable writes/ }));
    let dialog = await screen.findByRole('dialog', { name: 'Enable writes' });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

    fireEvent.click(screen.getByRole('button', { name: /Enable writes/ }));
    dialog = await screen.findByRole('dialog', { name: 'Enable writes' });
    fireEvent.change(within(dialog).getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Enable writes' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('The elevation failed.');
  });

  it('reports a refused revoke', async () => {
    vi.mocked(fetchMeta).mockResolvedValue(elevated);
    vi.mocked(revokeElevation).mockRejectedValue(new Error('The grant is already gone.'));
    renderShell();

    fireEvent.click(await screen.findByRole('button', { name: 'Disable' }));
    expect(await screen.findByText('Could not disable writes')).toBeInTheDocument();
  });
});

describe('the command palette’s commands', () => {
  it('runs refresh, the theme switch and the motion choice', async () => {
    renderShell();
    await jobsReady();

    let dialog = await openPalette();
    await runPaletteEntry(dialog, /Refresh now/);
    await waitFor(() => expect(vi.mocked(fetchJobs).mock.calls.length).toBeGreaterThan(1));

    dialog = await openPalette();
    await runPaletteEntry(dialog, /Switch to the dark theme/);
    await waitFor(() => expect(shell()).toHaveAttribute('data-theme', 'dark'));

    dialog = await openPalette();
    await runPaletteEntry(dialog, /Motion · off/);
    await waitFor(() => expect(shell()).toHaveAttribute('data-motion', 'off'));
    expect(window.location.search).toContain('motion=off');
  });

  it('applies a saved view from the palette and can be refreshed after a new one is saved', async () => {
    window.localStorage.setItem('ajm.test-instance.views', JSON.stringify([{
      id: 'vendor-incident', name: 'Vendor incident', savedAt: 1,
      filters: { ...defaultFilters, states: ['FAILED'], q: 'import', range: '7d' },
    }]));
    renderShell();
    await jobsReady();

    let dialog = await openPalette();
    await runPaletteEntry(dialog, /View · Vendor incident/);
    await waitFor(() => expect(window.location.search).toContain('q=import'));

    // Saving a new view bumps the shell's cache, so the palette offers it immediately.
    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Fresh look' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    dialog = await openPalette();
    expect(await within(dialog).findByRole('option', { name: /View · Fresh look/ })).toBeInTheDocument();
  });

  it('opens a job from the palette without a second request', async () => {
    renderShell();
    await jobsReady();

    const dialog = await openPalette();
    await runPaletteEntry(dialog, /Payments Import 1/);
    expect(await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' })).toBeInTheDocument();
    expect(vi.mocked(fetchJob).mock.calls[0][0]).toBe('job-1');
  });

  it('navigates to the audit trail from the palette', async () => {
    renderShell();
    await jobsReady();

    const dialog = await openPalette();
    await runPaletteEntry(dialog, /Go to audit/);
    expect(await screen.findByRole('heading', { name: 'Audit trail' })).toBeInTheDocument();
  });
});
