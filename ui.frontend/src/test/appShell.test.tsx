import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Health, ListResponse, Meta, QueueBoard, Summary } from '../api/types';
import App from '../App';
import { defaultFilters } from '../lib/urlState';
import { capabilities, job } from './fixtures';

/**
 * The shell's own wiring: the theme and cadence it remembers, the toasts it can dismiss, the
 * break-glass dialog, the clipboard fallback, and the command palette's commands — every one of
 * which is a callback in `App` that no other test opens.
 */

// One shared client mock (src/test/apiClientMock.ts); the factory is hoisted, so the
// module is imported dynamically.
vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock({ auditCsvUrl: () => '/apps/x/jcr:content/api/audit.csv' }));

import {
  ApiError, fetchAudit, fetchHealth, fetchJob, fetchJobs, fetchMeta, fetchQueue, fetchQuarantine,
  fetchScheduled, fetchStats, grantElevation, listSharedViews, revokeElevation, saveSharedView,
} from '../api/client';


const summary: Summary = { total: 2, active: 1, queued: 0, succeeded: 0, failed: 1, stopped: 0 };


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

    // Theme and cadence are preferences behind one popover in the topbar.
    fireEvent.click(screen.getByText('Preferences'));
    const cadence = screen.getByRole('combobox', { name: 'Auto-refresh' }) as HTMLSelectElement;
    expect(cadence.value).toBe('5');

    fireEvent.click(screen.getByRole('button', { name: 'Light' }));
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

  it('names an environment, a run-mode pair and a publish tier on Admin', async () => {
    vi.mocked(fetchMeta).mockResolvedValue(meta({
      runModes: 'author',
      environment: { id: 'prod', region: 'eu', label: 'prod-publish', configured: true, unresolved: false, detail: '' },
      topology: { profile: 'aemaacs', tier: 'publish', links: {} } as never,
    }));
    renderShell();

    await jobsReady();
    fireEvent.click(within(screen.getByRole('navigation', { name: 'System' })).getByRole('button', { name: 'Admin' }));

    expect(await screen.findByRole('heading', { name: 'Admin' })).toBeInTheDocument();
    expect(screen.getByText('prod-publish · eu')).toHaveAttribute('data-environment', 'prod-publish');
    expect(screen.getByText('author')).toBeInTheDocument();
    expect(screen.getByText(/publish · read-only/)).toHaveAttribute('data-tier', 'publish');
  });

  it('calls out an unresolved environment on Admin', async () => {
    vi.mocked(fetchMeta).mockResolvedValue(meta({
      environment: { id: 'dev', region: '', label: '', configured: false, unresolved: true, detail: '' },
    }));
    renderShell();

    await jobsReady();
    fireEvent.click(within(screen.getByRole('navigation', { name: 'System' })).getByRole('button', { name: 'Admin' }));
    expect(await screen.findByText('environment unresolved')).toHaveAttribute('data-environment-unresolved', 'true');
  });

  it('turns motion off when the OS asks for reduced motion, and offers no control', async () => {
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
      expect(shell()).toHaveAttribute('data-motion', 'off');
      // No Motion row in the preferences popover: the OS is the only policy. (`<details>` keeps its
      // children in the DOM while closed, so this is a real assertion, not a hidden-state one.)
      expect(screen.queryByText('Motion')).not.toBeInTheDocument();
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
    await runPaletteEntry(dialog, /Copy link to this job/);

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
    expect(await screen.findByText(/min until/)).toHaveAttribute('data-elevation-minutes');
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
  it('runs refresh and the theme switch', async () => {
    renderShell();
    await jobsReady();

    let dialog = await openPalette();
    await runPaletteEntry(dialog, /Refresh now/);
    await waitFor(() => expect(vi.mocked(fetchJobs).mock.calls.length).toBeGreaterThan(1));

    dialog = await openPalette();
    await runPaletteEntry(dialog, /Switch to the dark theme/);
    await waitFor(() => expect(shell()).toHaveAttribute('data-theme', 'dark'));
    // The theme is a preference, so it stays out of the address bar.
    expect(window.location.search).toBe('');
  });

  it('applies a saved view from the palette and can be refreshed after a new one is saved', async () => {
    window.localStorage.setItem('ajm.test-instance.views', JSON.stringify([{
      id: 'vendor-incident', name: 'Vendor incident', savedAt: 1,
      filters: { ...defaultFilters, states: ['FAILED'], q: 'import', range: '7d' },
    }]));
    // The second list call is the refetch after the save, which is where the new view comes from.
    vi.mocked(listSharedViews).mockResolvedValueOnce([]).mockResolvedValue([{
      id: 'fresh-look', name: 'Fresh look', filters: JSON.stringify({ ...defaultFilters, q: 'fresh' }),
      createdBy: 'admin', savedAt: 2,
    }]);
    vi.mocked(saveSharedView).mockResolvedValue({
      id: 'fresh-look', name: 'Fresh look', filters: '{}', createdBy: 'admin', savedAt: 2,
    });
    renderShell();
    await jobsReady();

    let dialog = await openPalette();
    await runPaletteEntry(dialog, /View · Vendor incident/);
    // Applying a view stores its filters as console state; the address bar keeps nothing but a job.
    await waitFor(() => expect(window.localStorage.getItem('aem.jobmanager.filters')).toContain('"q":"import"'));
    expect(new URLSearchParams(window.location.search).has('q')).toBe(false);
    expect(window.localStorage.getItem('aem.jobmanager.view')).toContain('vendor-incident');

    // Saving posts the team view; the bar and the palette are re-read from the server's answer.
    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Fresh look' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(vi.mocked(saveSharedView)).toHaveBeenCalled());
    expect(vi.mocked(saveSharedView).mock.calls[0][0]).toMatchObject({
      id: 'fresh-look', name: 'Fresh look',
    });

    dialog = await openPalette();
    expect(await within(dialog).findByRole('option', { name: /View · Fresh look/ })).toBeInTheDocument();
  });

  it('keeps the personal views and says so when the shared store is unreachable', async () => {
    window.localStorage.setItem('ajm.test-instance.views', JSON.stringify([{
      id: 'vendor-incident', name: 'Vendor incident', savedAt: 1,
      filters: { ...defaultFilters, q: 'import' },
    }]));
    vi.mocked(listSharedViews).mockRejectedValue(new ApiError(503, 'UNAVAILABLE', 'The views store is down.'));
    renderShell();
    await jobsReady();

    // Degrade, don't block: the personal view is still offered and the failure is named once.
    expect(await screen.findByRole('button', { name: 'Vendor incident' })).toBeInTheDocument();
    const toast = await screen.findByText('Shared views are unavailable');
    expect(toast).toBeInTheDocument();
    expect(screen.getByText(/The views store is down\./)).toBeInTheDocument();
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
