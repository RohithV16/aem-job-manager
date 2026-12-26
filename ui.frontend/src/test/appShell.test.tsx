import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Health, ListResponse, Meta, QueueBoard, Summary } from '../api/types';
import App from '../App';
import { Topbar, canOfferEnableWrites } from '../components/Topbar';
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
  ApiError, deleteSharedView, fetchAudit, fetchHealth, fetchJob, fetchJobs, fetchMeta, fetchQueue, fetchQuarantine,
  fetchStats, fetchTriggerTemplate, grantElevation, listSharedViews, revokeElevation, saveSharedView,
} from '../api/client';
import { TIMEZONE_KEY } from '../lib/timezone';
import { publishStatus } from '../lib/statusStore';

const summary: Summary = { total: 2, active: 1, queued: 0, succeeded: 0, failed: 1, stopped: 0 };


const jobs = [job(1), job(2)];

function listResponse(over: Partial<ListResponse> = {}): ListResponse {
  return {
    jobs,
    summary,
    topicGroups: {},
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import' }],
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
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import' }],
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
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
  // statusStore is a module singleton: reset it so a prior test's in-flight poll never
  // leaves the Topbar refresh button disabled.
  publishStatus({ busy: 0, refreshing: false });
  vi.clearAllMocks();

  vi.mocked(fetchMeta).mockResolvedValue(meta());
  vi.mocked(fetchJobs).mockResolvedValue(listResponse());
  vi.mocked(fetchJob).mockImplementation(async (id: string) => {
    const found = jobs.find((candidate) => candidate.id === id);
    if (!found) throw new Error('Job not found');
    return found;
  });
  vi.mocked(fetchStats).mockResolvedValue({ overall: {}, topics: [], health: {}, capabilities, generatedAt: '2026-12-11T09:00:00Z' } as never);
  vi.mocked(fetchHealth).mockResolvedValue(health);
  vi.mocked(fetchAudit).mockResolvedValue({ records: [], total: 0, truncated: false });
  vi.mocked(fetchQueue).mockResolvedValue({ queues: [], sloState: 'NO_DATA' } as unknown as QueueBoard);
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
const jobsReady = () => screen.findByRole('grid', { name: 'Jobs' });

function openAdmin() {
  const system = screen.getByRole('navigation', { name: 'System' });
  fireEvent.click(within(system).getByRole('button', { name: 'Admin' }));
}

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
    window.localStorage.setItem('aem.jobmanager.theme', JSON.stringify({ v: 1, value: 'dark' }));
    window.localStorage.setItem('aem.jobmanager.refresh', JSON.stringify({ v: 1, value: 5 }));
    renderShell();

    await jobsReady();
    expect(shell()).toHaveAttribute('data-theme', 'dark');

    // Theme and cadence are preferences behind one popover in the topbar.
    fireEvent.click(screen.getByText('Preferences'));
    const cadence = screen.getByRole('combobox', { name: 'Auto-refresh' }) as HTMLSelectElement;
    expect(cadence.value).toBe('5');

    fireEvent.click(screen.getByRole('button', { name: /^Theme: / }));
    expect(shell()).toHaveAttribute('data-theme', 'light');
    expect(JSON.parse(window.localStorage.getItem('aem.jobmanager.theme') as string)).toEqual({
      v: 1, value: 'light',
    });

    fireEvent.change(screen.getByRole('combobox', { name: 'Auto-refresh' }), { target: { value: '60' } });
    expect(JSON.parse(window.localStorage.getItem('aem.jobmanager.refresh') as string)).toEqual({
      v: 1, value: 60,
    });
  });

  it('starts light when the OS asks for dark and no Spectrum theme is stored', async () => {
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
      // No explicit override is written on mount, so a later Spectrum theme can still apply.
      expect(window.localStorage.getItem('aem.jobmanager.theme')).toBeNull();
    } finally {
      delete (window as unknown as Record<string, unknown>).matchMedia;
    }
  });

  it('adopts dark when Spectrum saved darkest, and an operator toggle overrides it', async () => {
    window.localStorage.setItem('spectrumTheme', JSON.stringify({ '3782162603': 'darkest' }));
    const first = renderShell();
    await jobsReady();
    expect(shell()).toHaveAttribute('data-theme', 'dark');

    fireEvent.click(screen.getByText('Preferences'));
    fireEvent.click(screen.getByRole('button', { name: /^Theme: / }));
    expect(shell()).toHaveAttribute('data-theme', 'light');
    expect(JSON.parse(window.localStorage.getItem('aem.jobmanager.theme') as string)).toEqual({
      v: 1, value: 'light',
    });

    first.unmount();
    renderShell();
    await jobsReady();
    // The explicit light choice still wins while Spectrum remains darkest.
    expect(shell()).toHaveAttribute('data-theme', 'light');
  });

  it('defaults auto-refresh to 30 s on a fresh browser and survives refused storage', async () => {
    const getItem = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('storage disabled');
    });
    const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('quota exceeded');
    });
    try {
      renderShell();
      await jobsReady();
      fireEvent.click(screen.getByText('Preferences'));
      expect(screen.getByRole('combobox', { name: 'Auto-refresh' })).toHaveValue('30');
    } finally {
      getItem.mockRestore();
      setItem.mockRestore();
    }
  });

  it('returns to the sign-in screen when a later query loses its session', async () => {
    renderShell();
    await jobsReady();
    vi.mocked(fetchJobs).mockRejectedValueOnce(new ApiError(401, 'SESSION_EXPIRED', 'Your AEM session has expired.'));
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    expect(await screen.findByRole('heading', { name: 'Sign in to AEM' })).toBeInTheDocument();
    // The sign-in link keeps the open job in its resource parameter.
    expect(screen.getByRole('link', { name: 'Sign in' })).toHaveAttribute(
      'href', expect.stringContaining(encodeURIComponent(window.location.pathname + window.location.search)),
    );
  });

  it('names an environment, a run-mode pair and a publish tier on Admin', async () => {
    vi.mocked(fetchMeta).mockResolvedValue(meta({
      runModes: 'author',
      environment: { label: 'prod-publish', configured: true, unresolved: false, detail: '' },
      topology: { profile: 'aemaacs', tier: 'publish', links: {} } as never,
    }));
    renderShell();

    await jobsReady();
    fireEvent.click(within(screen.getByRole('navigation', { name: 'System' })).getByRole('button', { name: 'Admin' }));

    expect(await screen.findByRole('heading', { name: 'Admin' })).toBeInTheDocument();
    expect(screen.getByText('prod-publish')).toHaveAttribute('data-environment', 'prod-publish');
    expect(screen.getByText('author')).toBeInTheDocument();
    expect(screen.getByText(/publish · read-only/)).toHaveAttribute('data-tier', 'publish');
  });

  it('calls out an unresolved environment on Admin', async () => {
    vi.mocked(fetchMeta).mockResolvedValue(meta({
      environment: { label: '', configured: false, unresolved: true, detail: '' },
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

describe('the access screen error states', () => {
  it('offers Retry for a timeout instead of mislabelling it as a permission error', async () => {
    vi.mocked(fetchMeta).mockRejectedValueOnce(new ApiError(0, 'REQUEST_TIMEOUT', 'The request timed out.'));
    renderShell();

    expect(await screen.findByRole('heading', { name: 'The job manager is unavailable' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Jobs console access required' })).toBeNull();
    expect(screen.getByText(/could not reach AEM in time/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(vi.mocked(fetchMeta).mock.calls.length).toBeGreaterThanOrEqual(2));
    expect(await jobsReady()).toBeInTheDocument();
  });

  it('offers Retry for a 5xx failure and shows the server message', async () => {
    vi.mocked(fetchMeta).mockRejectedValueOnce(
      new ApiError(503, 'HTTP_503', 'The job manager bundle is not active.'),
    );
    renderShell();

    expect(await screen.findByText('The job manager bundle is not active.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await jobsReady()).toBeInTheDocument();
  });

  it('treats a network failure like an unavailable server, not a missing group', async () => {
    vi.mocked(fetchMeta).mockRejectedValueOnce(new TypeError('Failed to fetch'));
    renderShell();

    expect(await screen.findByRole('heading', { name: 'The job manager is unavailable' })).toBeInTheDocument();
    expect(screen.getByText(/did not answer/)).toBeInTheDocument();
    expect(screen.queryByText('viewerGroups')).toBeNull();
  });

  it('names the groups a forbidden user is missing, with no retry to offer', async () => {
    vi.mocked(fetchMeta).mockRejectedValueOnce(new ApiError(403, 'FORBIDDEN', 'Not a member.'));
    renderShell();

    expect(await screen.findByRole('heading', { name: 'Jobs console access required' })).toBeInTheDocument();
    expect(screen.getByText('viewerGroups')).toBeInTheDocument();
    expect(screen.getByText('operatorGroups')).toBeInTheDocument();
    expect(screen.getByText('adminGroups')).toBeInTheDocument();
    // A permission refusal will not heal on retry; the way out is the sign-in link.
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
    expect(screen.getByRole('link', { name: 'Open AEM login' })).toBeInTheDocument();
  });

  it('tells an unauthenticated user to sign in rather than retrying', async () => {
    // Any 401 flips the shell to the session-expired screen, whatever the code says.
    vi.mocked(fetchMeta).mockRejectedValueOnce(new ApiError(401, 'UNAUTHORIZED', 'Authentication required.'));
    renderShell();

    expect(await screen.findByRole('heading', { name: 'Sign in to AEM' })).toBeInTheDocument();
    expect(screen.getByText(/session has expired/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
  });

  it('explains an expired session without losing the open job', async () => {
    vi.mocked(fetchMeta).mockRejectedValueOnce(new ApiError(401, 'SESSION_EXPIRED', ''));
    renderShell();

    expect(await screen.findByRole('heading', { name: 'Sign in to AEM' })).toBeInTheDocument();
    expect(screen.getByText(/session has expired/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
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

    const fallback = screen.getByLabelText('Link to this page') as HTMLInputElement;
    expect(fallback).toHaveAttribute('readonly');
    expect(fallback.value).toBe(window.location.href);
    // Focusing it selects the whole value, so the operator can copy it by hand.
    fireEvent.focus(fallback);
    expect(fallback.selectionEnd).toBe(fallback.value.length);

    fireEvent.click(screen.getByRole('button', { name: 'Dismiss: Copy is unavailable on this origin' }));
    await waitFor(() => expect(screen.queryByText('Copy is unavailable on this origin')).toBeNull());

    const fallbackBanner = document.querySelector('[data-copy-fallback]') as HTMLElement;
    fireEvent.click(within(fallbackBanner).getByRole('button', { name: /Dismiss/ }));
    await waitFor(() => expect(screen.queryByLabelText('Link to this page')).toBeNull());
  });
});

describe('shared view deletion and save failures', () => {
  const sharedView = {
    id: 'team-view', name: 'Team view', filters: JSON.stringify({ ...defaultFilters, q: 'team' }),
    createdBy: 'admin', savedAt: 3,
  };

  it('deletes a shared view through the server and says so', async () => {
    vi.mocked(listSharedViews).mockResolvedValue([sharedView]);
    vi.mocked(deleteSharedView).mockResolvedValue({ id: 'team-view', deleted: true });
    renderShell();
    await jobsReady();

    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });
    // The Views bar mounts in both the topbar dropdown and the Admin card; the Admin card is the
    // one this test drives (the topbar duplicate is the same wiring).
    const admin = screen.getByRole('main');
    fireEvent.click(await within(admin).findByRole('button', { name: 'Delete view Team view' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete view' }));

    await waitFor(() => expect(vi.mocked(deleteSharedView)).toHaveBeenCalledWith('team-view'));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(await screen.findByText('View deleted')).toBeInTheDocument();
    expect(screen.getByText(/"Team view" is gone for everyone/)).toBeInTheDocument();
  });

  it('reports a refused shared-view delete instead of pretending it worked', async () => {
    vi.mocked(listSharedViews).mockResolvedValue([sharedView]);
    vi.mocked(deleteSharedView).mockRejectedValue(new ApiError(403, 'FORBIDDEN', 'Only the creator may delete it.'));
    renderShell();
    await jobsReady();

    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });
    const admin = screen.getByRole('main');
    fireEvent.click(await within(admin).findByRole('button', { name: 'Delete view Team view' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete view' }));

    expect(await screen.findByText('The view was not deleted')).toBeInTheDocument();
    expect(screen.getAllByText('Only the creator may delete it.').length).toBeGreaterThan(0);
    // The confirmation stays open with the refusal instead of closing as if it succeeded.
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    // The view is still there: a failed delete must not clear it from the bar.
    expect(within(admin).getByRole('button', { name: 'Delete view Team view' })).toBeInTheDocument();
  });

  it('keeps the save form open with the server’s refusal when the shared store refuses', async () => {
    vi.mocked(saveSharedView).mockRejectedValue(new ApiError(503, 'UNAVAILABLE', 'The views store is down.'));
    renderShell();
    await jobsReady();

    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });
    fireEvent.click(within(screen.getByRole('main')).getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Fresh look' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('The shared view could not be saved.')).toBeInTheDocument();
    expect(await screen.findByText('The view was not saved')).toBeInTheDocument();
    expect(screen.getByText('The views store is down.')).toBeInTheDocument();
    // The form stays open with the name intact, so the operator can retry without retyping.
    expect(screen.getByLabelText('View name')).toHaveValue('Fresh look');
  });

  it('refuses a filter set too large to share before any round trip', async () => {
    renderShell();
    await jobsReady();

    // A search term long enough to push the serialised filters past the shared cap.
    const search = screen.getByPlaceholderText(/Search id, topic, queue or result/);
    fireEvent.change(search, { target: { value: 'x'.repeat(5000) } });
    // The search box debounces into the filter state; wait for the long term to land there.
    await waitFor(() => expect(window.localStorage.getItem('aem.jobmanager.filters')).toContain('xxxx'));

    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });
    fireEvent.click(within(screen.getByRole('main')).getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Huge' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText(/That filter set is too large to share/)).toBeInTheDocument();
    expect(vi.mocked(saveSharedView)).not.toHaveBeenCalled();
  });
});

describe('editing a shared view through the shell', () => {
  const sharedView = {
    id: 'team-view', name: 'Team view', filters: JSON.stringify({ ...defaultFilters, q: 'team' }),
    createdBy: 'admin', savedAt: 3,
  };
  const otherView = {
    id: 'vendor-view', name: 'Vendor view', filters: JSON.stringify(defaultFilters),
    createdBy: 'admin', savedAt: 4,
  };

  async function openEdit(views = [sharedView]) {
    vi.mocked(listSharedViews).mockResolvedValue(views);
    renderShell();
    await jobsReady();
    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });
    const admin = screen.getByRole('main');
    fireEvent.click(await within(admin).findByRole('button', { name: 'Edit view Team view' }));
    return admin;
  }

  it('renames a view and replaces its stored filters when asked', async () => {
    vi.mocked(saveSharedView).mockResolvedValue({ ...sharedView, name: 'Renamed view' });
    const admin = await openEdit();

    fireEvent.change(within(admin).getByLabelText('Edit view name'), { target: { value: 'Renamed view' } });
    fireEvent.click(within(admin).getByRole('checkbox', { name: /Replace filters with the current filters/ }));
    fireEvent.click(within(admin).getByRole('button', { name: 'Save changes' }));

    await waitFor(() => expect(vi.mocked(saveSharedView)).toHaveBeenCalledWith({
      id: 'team-view', name: 'Renamed view', filters: JSON.stringify(defaultFilters),
    }));
    expect(await screen.findByText('View updated')).toBeInTheDocument();
    expect(screen.getByText(/"Renamed view" is updated for everyone/)).toBeInTheDocument();
  });

  it('keeps the stored filters when the replace checkbox is left off', async () => {
    vi.mocked(saveSharedView).mockResolvedValue({ ...sharedView, name: 'Renamed view' });
    const admin = await openEdit();

    fireEvent.change(within(admin).getByLabelText('Edit view name'), { target: { value: 'Renamed view' } });
    fireEvent.click(within(admin).getByRole('button', { name: 'Save changes' }));

    await waitFor(() => expect(vi.mocked(saveSharedView)).toHaveBeenCalledWith({
      id: 'team-view', name: 'Renamed view', filters: sharedView.filters,
    }));
  });

  it('refuses a blank or clashing name before saving', async () => {
    const admin = await openEdit([sharedView, otherView]);
    const form = within(admin).getByLabelText('Edit view name').closest('form')!;

    fireEvent.change(within(admin).getByLabelText('Edit view name'), { target: { value: '   ' } });
    fireEvent.submit(form);
    expect(await within(admin).findByText('Give the view a name.')).toBeInTheDocument();

    fireEvent.change(within(admin).getByLabelText('Edit view name'), { target: { value: 'Vendor view' } });
    fireEvent.click(within(admin).getByRole('button', { name: 'Save changes' }));
    expect(await within(admin).findByText('Another view is already named "Vendor view".')).toBeInTheDocument();
    expect(vi.mocked(saveSharedView)).not.toHaveBeenCalled();
  });

  it('refuses replacing filters with a too-large current filter set', async () => {
    vi.mocked(listSharedViews).mockResolvedValue([sharedView]);
    renderShell();
    await jobsReady();
    // The current filters are too large once a long search term lands in console state.
    const search = screen.getByPlaceholderText(/Search id, topic, queue or result/);
    fireEvent.change(search, { target: { value: 'y'.repeat(5000) } });
    await waitFor(() => expect(window.localStorage.getItem('aem.jobmanager.filters')).toContain('yyyy'));

    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });
    const admin = screen.getByRole('main');
    fireEvent.click(await within(admin).findByRole('button', { name: 'Edit view Team view' }));
    fireEvent.click(within(admin).getByRole('checkbox', { name: /Replace filters with the current filters/ }));
    fireEvent.click(within(admin).getByRole('button', { name: 'Save changes' }));
    expect(await within(admin).findByText(/That filter set is too large to share/)).toBeInTheDocument();
    expect(vi.mocked(saveSharedView)).not.toHaveBeenCalled();
  });

  it('reports a refused update from the server and keeps the edit form open', async () => {
    vi.mocked(saveSharedView).mockRejectedValue(new ApiError(403, 'FORBIDDEN', 'Only the creator may edit it.'));
    const admin = await openEdit();

    fireEvent.change(within(admin).getByLabelText('Edit view name'), { target: { value: 'Renamed view' } });
    fireEvent.click(within(admin).getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText('The view was not updated')).toBeInTheDocument();
    expect(screen.getByText('Only the creator may edit it.')).toBeInTheDocument();
    expect(within(admin).getByText('The shared view could not be saved.')).toBeInTheDocument();
    expect(within(admin).getByLabelText('Edit view name')).toHaveValue('Renamed view');
  });

  it('reports a non-API update failure with the generic endpoint detail', async () => {
    vi.mocked(saveSharedView).mockRejectedValue(new Error('socket closed'));
    const admin = await openEdit();

    fireEvent.change(within(admin).getByLabelText('Edit view name'), { target: { value: 'Renamed view' } });
    fireEvent.click(within(admin).getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText('The views endpoint did not answer.')).toBeInTheDocument();
  });
});

describe('the copy-link command', () => {
  it('confirms the copy when the clipboard accepts the link', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    try {
      renderShell();
      await jobsReady();

      const dialog = await openPalette();
      await runPaletteEntry(dialog, /Copy link to this job/);

      expect(writeText).toHaveBeenCalledWith(window.location.href);
      expect(await screen.findByText('Link copied')).toBeInTheDocument();
      expect(screen.queryByLabelText('Link to this page')).toBeNull();
    } finally {
      vi.unstubAllGlobals();
    }
  });
});

describe('remembered shell preferences', () => {
  it('persists the screen-reader announcement toggle per instance', async () => {
    renderShell();
    await jobsReady();

    fireEvent.click(screen.getByText('Preferences'));
    const toggle = screen.getByRole('checkbox', { name: 'Announce job changes to the screen reader' });
    expect(toggle).toBeChecked();
    fireEvent.click(toggle);
    expect(toggle).not.toBeChecked();
    expect(window.localStorage.getItem('ajm.test-instance.announce')).toBe('off');

    fireEvent.click(toggle);
    expect(window.localStorage.getItem('ajm.test-instance.announce')).toBe('on');
  });

  it('follows a Spectrum theme change from another tab until the operator overrides it', async () => {
    renderShell();
    await jobsReady();
    expect(shell()).toHaveAttribute('data-theme', 'light');

    window.localStorage.setItem('spectrumTheme', JSON.stringify({ '3782162603': 'darkest' }));
    fireEvent(window, new StorageEvent('storage', { key: 'spectrumTheme' }));
    await waitFor(() => expect(shell()).toHaveAttribute('data-theme', 'dark'));

    // An explicit choice wins: later Spectrum changes no longer move the console.
    fireEvent.click(screen.getByText('Preferences'));
    fireEvent.click(screen.getByRole('button', { name: /^Theme: / }));
    expect(shell()).toHaveAttribute('data-theme', 'light');
    window.localStorage.setItem('spectrumTheme', JSON.stringify({ '3782162603': 'lightest' }));
    fireEvent(window, new StorageEvent('storage', { key: 'spectrumTheme' }));
    expect(shell()).toHaveAttribute('data-theme', 'light');

    // Unrelated storage keys do not re-sync the theme.
    window.localStorage.removeItem('aem.jobmanager.theme');
    fireEvent(window, new StorageEvent('storage', { key: 'unrelated' }));
    expect(shell()).toHaveAttribute('data-theme', 'light');
  });

  it('dismisses the narrow mobile rail drawer on Escape and returns focus to the toggle', async () => {
    const query = {
      matches: true,
      media: '(max-width: 900px)',
      onchange: null,
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
    };
    Object.defineProperty(window, 'matchMedia', {
      configurable: true,
      value: () => query,
    });
    try {
      renderShell();
      await jobsReady();
      const rail = () => document.querySelector('.ajm-rail') as HTMLElement;
      const toggle = () => document.querySelector('.ajm-rail__toggle') as HTMLButtonElement;
      expect(rail()).toHaveClass('ajm-rail--collapsed');

      fireEvent.click(toggle());
      await waitFor(() => expect(screen.getByRole('button', { name: 'Close sidebar' })).toBeInTheDocument());
      fireEvent.keyDown(document, { key: 'Escape' });
      await waitFor(() => expect(rail()).toHaveClass('ajm-rail--collapsed'));
      expect(screen.queryByRole('button', { name: 'Close sidebar' })).toBeNull();
      await waitFor(() => expect(toggle()).toHaveFocus());
    } finally {
      delete (window as unknown as Record<string, unknown>).matchMedia;
    }
  });

  it('collapses the rail on a narrow viewport and expands it again when the window grows', async () => {
    // One stable query object: the effect reads `query.matches` when the change fires, so the
    // stub must flip the flag on the object the effect captured, not on a fresh one per call.
    const listeners = new Set<(event: { matches: boolean }) => void>();
    const query = {
      matches: true,
      media: '(max-width: 900px)',
      onchange: null,
      addEventListener: (_event: string, listener: (event: { matches: boolean }) => void) => listeners.add(listener),
      removeEventListener: (_event: string, listener: (event: { matches: boolean }) => void) => listeners.delete(listener),
    };
    Object.defineProperty(window, 'matchMedia', {
      configurable: true,
      value: () => query,
    });
    try {
      renderShell();
      await jobsReady();
      const rail = () => document.querySelector('.ajm-rail') as HTMLElement;
      expect(rail()).toHaveClass('ajm-rail--collapsed');

      query.matches = false;
      listeners.forEach((listener) => listener({ matches: false }));
      await waitFor(() => expect(rail()).not.toHaveClass('ajm-rail--collapsed'));
    } finally {
      delete (window as unknown as Record<string, unknown>).matchMedia;
    }
  });
});

describe('portalled notifications', () => {
  it('keeps live regions and toasts outside the inert shell subtree', async () => {
    renderShell();
    await jobsReady();

    const polite = document.querySelector('[data-live="polite"]') as HTMLElement;
    const toasts = document.querySelector('.ajm-toasts') as HTMLElement;
    expect(polite).not.toBeNull();
    expect(toasts).not.toBeNull();
    expect(polite.closest('.ajm-shell')).toBeNull();
    expect(toasts.closest('.ajm-shell')).toBeNull();
  });
});

describe('the break-glass dialog', () => {
  const frozen = meta({
    capabilities: { ...capabilities, writable: false, readOnlyMode: true },
    elevation: { maxMinutes: 120, active: false },
  });

  const elevated = meta({
    capabilities: { ...capabilities, writable: false, readOnlyMode: true },
    elevation: {
      maxMinutes: 120, active: true, id: 'grant-1',
      userId: 'admin', ticket: 'CHG-7', expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
    },
  });

  it('grants writes, records them in the audit trail, and turns them off again', async () => {
    vi.mocked(fetchMeta).mockResolvedValueOnce(frozen).mockResolvedValue(elevated);
    renderShell();
    await jobsReady();

    vi.mocked(fetchJobs).mockClear();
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
    await waitFor(() => expect(fetchJobs).toHaveBeenCalled());

    vi.mocked(fetchJobs).mockClear();
    fireEvent.click(screen.getByRole('button', { name: 'Disable' }));
    await waitFor(() => expect(revokeElevation).toHaveBeenCalled());
    expect(await screen.findByText('Writes disabled')).toBeInTheDocument();
    await waitFor(() => expect(fetchJobs).toHaveBeenCalled());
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

describe('the Admin tools list', () => {
  const topology = {
    profile: 'sdk', tier: 'author', mutableApps: true, selfServiceConfig: true,
    installPermitted: true, packageManager: true, cloud: false, sdk: true,
    author: true, publish: false, probeFailed: false, detail: 'run modes author,dev',
    links: {
      // The keys `DeploymentProfileService` actually emits, in its own order, plus one this release
      // does not know: an unknown key must stay the server's spelling, never a guessed product name.
      osgiConsole: { enabled: true, href: '/system/console' },
      configMgr: { enabled: true, href: '/system/console/configMgr' },
      crxDe: { enabled: true, href: '/crx/de/index.jsp' },
      packageManager: { enabled: false, reason: 'needs console admin' },
      widgets: { enabled: true, href: '/system/widgets' },
    },
  };

  it('names each destination the way the product does, and says what it is for', async () => {
    vi.mocked(fetchMeta).mockResolvedValue(meta({ topology: topology as never }));
    renderShell();
    await jobsReady();
    fireEvent.click(within(screen.getByRole('navigation', { name: 'System' })).getByRole('button', { name: 'Admin' }));

    const tools = await waitFor(() => {
      const list = document.querySelector<HTMLElement>('.ajm-admin__tools');
      expect(list).not.toBeNull();
      return list as HTMLElement;
    });

    // Each link carries its own purpose, so four links are four explained destinations.
    expect(within(tools).getByRole('link', { name: /OSGi Console bundle and configuration state/ }))
      .toHaveAttribute('href', '/system/console');
    expect(within(tools).getByRole('link', { name: /CRX DE inspect repository content/ }))
      .toHaveAttribute('href', '/crx/de/index.jsp');
    expect(within(tools).getByText('this console’s own OSGi settings')).toBeInTheDocument();

    // The unavailable one keeps its name and purpose, and adds the server's reason.
    expect(within(tools).getByText('Package Manager')).toBeInTheDocument();
    expect(within(tools).getByText('needs console admin')).toBeInTheDocument();

    // Casing is the product's, not a camelCase split: no "Osgi Console", no "Crx De".
    expect(within(tools).queryByText(/Osgi|Crx De/)).toBeNull();

    // The server's order is kept; the unknown key sorts last, unguessed.
    expect([...tools.querySelectorAll('[data-tool]')].map((li) => li.getAttribute('data-tool')))
      .toEqual(['osgiConsole', 'configMgr', 'crxDe', 'packageManager', 'widgets']);
    expect(within(tools).getByText('widgets')).toBeInTheDocument();
  });
});

describe('the topbar chrome', () => {
  const chrome = {
    meta: meta(),
    autoRefresh: 30,
    onAutoRefresh: () => undefined,
    theme: 'light' as const,
    onTheme: () => undefined,
    refreshing: false,
    announceChanges: false,
    onAnnounceChanges: () => undefined,
    onRefresh: () => undefined,
    onPalette: () => undefined,
    onEnableWrites: () => undefined,
    onDisableWrites: () => undefined,
    elevationBusy: false,
  };

  it('names the page from its `tab` prop, and hides the view chip off the jobs tab', () => {
    render(<Topbar {...chrome} tab="audit" activeView={{ id: 'needs-triage', name: 'Needs triage' }} />);

    expect(screen.getByRole('navigation', { name: 'Breadcrumb' })).toHaveTextContent('Tools · Jobs · Audit');
    // A view filters the job list; on another tab the chip would name a preset for a list that is
    // not on screen, so it is hidden there.
    expect(document.querySelector('.ajm-view-chip')).toBeNull();
  });

  it('clears the applied view from the chip', () => {
    const onClearView = vi.fn();
    render(
      <Topbar {...chrome} tab="jobs" activeView={{ id: 'needs-triage', name: 'Needs triage' }}
        onClearView={onClearView} />,
    );

    expect(document.querySelector('.ajm-view-chip')).toHaveTextContent('View: Needs triage');
    fireEvent.click(screen.getByRole('button', { name: 'Clear view Needs triage' }));
    expect(onClearView).toHaveBeenCalledTimes(1);
  });

  it('offers Enable writes only to an administrator', () => {
    const base = meta();
    expect(canOfferEnableWrites({ ...base, capabilities: { ...base.capabilities, writable: false, role: 'admin' }, elevation: { maxMinutes: 120, active: false } })).toBe(true);
    expect(canOfferEnableWrites({ ...base, capabilities: { ...base.capabilities, writable: false, role: 'operator' }, elevation: { maxMinutes: 120, active: false } })).toBe(false);
    expect(canOfferEnableWrites({
      ...base,
      capabilities: { ...base.capabilities, writable: false, role: 'admin' },
      elevation: { maxMinutes: 120, active: false },
      impersonation: { effectiveUser: 'author', authenticatedAs: 'alice', impersonator: 'alice', impersonating: true },
    })).toBe(false);
    expect(canOfferEnableWrites({
      ...base,
      capabilities: { ...base.capabilities, writable: false, role: 'admin' },
      elevation: { maxMinutes: 120, active: false },
      topology: { tier: 'publish', publish: true } as never,
    })).toBe(false);
  });

  it('falls back to the stored tab when the shell passes none', () => {
    window.localStorage.setItem('aem.jobmanager.tab', JSON.stringify({ v: 1, value: 'admin' }));
    render(<Topbar {...chrome} />);

    expect(screen.getByRole('navigation', { name: 'Breadcrumb' })).toHaveTextContent('Tools · Jobs · Admin');
  });

  it('falls back to the stored view id when the shell passes none', () => {
    window.localStorage.setItem('aem.jobmanager.view', JSON.stringify({ v: 1, value: 'running-now' }));
    render(<Topbar {...chrome} />);

    // Resolved against the built-in presets, so the chip has a name and not an id.
    expect(document.querySelector('.ajm-view-chip')).toHaveTextContent('View: Running now');
    expect(document.querySelector('.ajm-view-chip')).toHaveAttribute('data-active-view', 'running-now');
  });

  it('shows the signed-in user as a static identity chip without a dropdown or sign-out link', () => {
    render(<Topbar {...chrome} />);
    const account = document.querySelector<HTMLElement>('.ajm-account');
    expect(account).not.toBeNull();
    expect(account).toHaveTextContent('admin');
    expect(account?.querySelector('details, summary')).toBeNull();
    expect(document.querySelector('details.ajm-account')).toBeNull();
    expect(screen.queryByRole('link', { name: /Sign out/ })).toBeNull();
  });

  it('names an impersonated session and degrades when the identity block is absent', () => {
    const { unmount } = render(<Topbar {...chrome} />);
    expect(document.querySelector('[data-impersonating]')).toBeNull();
    unmount();

    render(
      <Topbar
        {...chrome}
        meta={meta({
          impersonation: {
            effectiveUser: 'content-author', authenticatedAs: 'alice@example.com',
            impersonator: 'alice@example.com', impersonating: true,
          },
        })}
      />,
    );
    const banner = document.querySelector('[data-impersonating="true"]');
    expect(banner).toHaveTextContent(/content-author/);
    // The actor notation is "<impersonator> as <effectiveUser>", not the other way round.
    expect(banner).toHaveTextContent('alice@example.com impersonating content-author');
    expect(banner).not.toHaveTextContent(/Impersonating content-author as/);
  });

  it('shows the impersonation banner for a sling.sudo-only session without a named impersonator', () => {
    render(
      <Topbar
        {...chrome}
        meta={meta({
          impersonation: {
            effectiveUser: 'content-author', authenticatedAs: 'content-author',
            impersonator: null, impersonating: true,
          },
        })}
      />,
    );
    const banner = document.querySelector('[data-impersonating="true"]');
    expect(banner).not.toBeNull();
    expect(banner).toHaveTextContent('Impersonation session active for content-author');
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
    const vendor = {
      id: 'vendor-incident', name: 'Vendor incident',
      filters: JSON.stringify({ ...defaultFilters, states: ['FAILED'], q: 'import', range: '7d' }),
      createdBy: 'admin', savedAt: 1,
    };
    // The second list call is the refetch after the save, which is where the new view comes from.
    vi.mocked(listSharedViews).mockResolvedValueOnce([vendor]).mockResolvedValue([vendor, {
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

    // Saving posts the team view; Admin settings and the palette re-read the server's answer.
    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });
    fireEvent.click(within(screen.getByRole('main')).getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Fresh look' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(vi.mocked(saveSharedView)).toHaveBeenCalled());
    expect(vi.mocked(saveSharedView).mock.calls[0][0]).toMatchObject({
      id: 'fresh-look', name: 'Fresh look',
    });

    dialog = await openPalette();
    expect(await within(dialog).findByRole('option', { name: /View · Fresh look/ })).toBeInTheDocument();
  });

  it('switches to Jobs when a view command runs from another tab', async () => {
    renderShell();
    await jobsReady();
    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });

    const dialog = await openPalette();
    await runPaletteEntry(dialog, /View · Needs triage/);

    await screen.findByRole('heading', { name: 'Jobs' });
    expect(window.localStorage.getItem('aem.jobmanager.view')).toContain('needs-triage');
  });

  it('labels a shared view matching a preset by the applied route.view id', async () => {
    const rival = {
      id: 'vendor-triage', name: 'Vendor triage',
      filters: JSON.stringify({ ...defaultFilters, states: ['FAILED'], range: '7d', sort: 'created', order: 'desc' }),
      createdBy: 'admin', savedAt: 1,
    };
    vi.mocked(listSharedViews).mockResolvedValue([rival]);
    renderShell();
    await jobsReady();

    const dialog = await openPalette();
    await runPaletteEntry(dialog, /View · Vendor triage/);

    await waitFor(() => expect(document.querySelector('.ajm-view-chip'))
      .toHaveTextContent('View: Vendor triage'));
    expect(document.querySelector('.ajm-view-chip')).toHaveAttribute('data-active-view', 'vendor-triage');
  });

  it('keeps the built-in views and says so when the shared store is unreachable', async () => {
    vi.mocked(listSharedViews).mockRejectedValue(new ApiError(503, 'UNAVAILABLE', 'The views store is down.'));
    renderShell();
    await jobsReady();

    // Degrade, don't block: built-in views stay available and the failure is named once.
    const dialog = await openPalette();
    expect(await within(dialog).findByRole('option', { name: /View · Needs triage/ })).toBeInTheDocument();
    const toast = await screen.findByText('Shared views are unavailable');
    expect(toast).toBeInTheDocument();
    expect(screen.getByText(/Built-in views are still available\./)).toBeInTheDocument();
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

describe('the rail from a full job page', () => {
  /**
   * The bug: with a job open on its own page, clicking a rail item moved the highlight and nothing
   * else — the detail kept rendering, so every icon in the sidebar looked dead. A nav item has to
   * land on a list.
   */
  it('leaves the open job when another rail destination is chosen', async () => {
    window.history.replaceState(null, '', '/?job=job-1');
    renderShell();
    expect(await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' })).toBeInTheDocument();

    // The Trigger job page is the rail destination under Jobs now that Scheduled is gone (#13).
    fireEvent.click(screen.getByRole('button', { name: 'Trigger job' }));

    await waitFor(() => expect(screen.queryByRole('heading', { level: 1, name: 'Payments Import 1' })).toBeNull());
    expect(window.location.search).toBe('');
    // ...and the destination you asked for is the one shown, not the one you left.
    expect(screen.getByRole('button', { name: 'Trigger job' })).toHaveAttribute('aria-current', 'page');
  });

  it('returns to the list when the segment you are already on is chosen', async () => {
    window.history.replaceState(null, '', '/?job=job-1');
    renderShell();
    expect(await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' })).toBeInTheDocument();

    // "Jobs" is already the active segment: it still has to get you out of the detail page.
    fireEvent.click(screen.getByRole('button', { name: /^Jobs/ }));

    await waitFor(() => expect(screen.queryByRole('heading', { level: 1, name: 'Payments Import 1' })).toBeNull());
    expect(window.location.search).toBe('');
  });
});

describe('the refinements wired through the shell', () => {
  it('flips the display time-zone preference, persists it and follows another tab', async () => {
    renderShell();
    await jobsReady();
    const prefs = document.querySelector('.ajm-menu__summary[aria-label="Preferences"]') as HTMLElement;
    fireEvent.click(prefs);
    const select = screen.getByLabelText('Time zone for displayed times') as HTMLSelectElement;
    expect(select.value).toBe('local');
    fireEvent.change(select, { target: { value: 'utc' } });
    expect(window.localStorage.getItem(TIMEZONE_KEY)).toContain('utc');

    // Another tab rewrote the preference: the storage event syncs this tab without a reload.
    window.localStorage.setItem(TIMEZONE_KEY, JSON.stringify({ v: 1, value: 'local' }));
    fireEvent(window, new StorageEvent('storage', { key: TIMEZONE_KEY }));
    await waitFor(() => expect(select.value).toBe('local'));
  });

  it('pins and unpins a job from its full page and the rail Pinned section follows', async () => {
    window.history.replaceState(null, '', '/?job=job-1');
    renderShell();
    await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' });

    fireEvent.click(screen.getByRole('button', { name: 'Pin Payments Import 1' }));
    await waitFor(() => expect(JSON.parse(window.localStorage.getItem('ajm.test-instance.pins') ?? '[]'))
      .toHaveLength(1));
    expect(await screen.findByText('Job pinned')).toBeInTheDocument();
    const pins = await screen.findByRole('navigation', { name: 'Pinned jobs' });
    expect(within(pins).getByRole('button', { name: 'Payments Import 1, FAILED' })).toBeInTheDocument();

    // Opening from the pin keeps the same job on screen; unpinning removes the section entry.
    fireEvent.click(within(pins).getByRole('button', { name: 'Payments Import 1, FAILED' }));
    fireEvent.click(within(pins).getByRole('button', { name: 'Unpin Payments Import 1' }));
    await waitFor(() => expect(screen.queryByRole('navigation', { name: 'Pinned jobs' })).toBeNull());
    expect(JSON.parse(window.localStorage.getItem('ajm.test-instance.pins') ?? '[]')).toEqual([]);
  });

  it('refuses a new pin with a warning when this browser already holds the maximum', async () => {
    window.localStorage.setItem('ajm.test-instance.pins', JSON.stringify(
      Array.from({ length: 20 }, (_, index) => ({
        id: `old-pin-${index}`, topicLabel: `Old ${index}`, state: 'FAILED',
      })),
    ));
    window.history.replaceState(null, '', '/?job=job-1');
    renderShell();
    await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' });

    fireEvent.click(screen.getByRole('button', { name: 'Pin Payments Import 1' }));
    expect(await screen.findByText('Pin limit reached')).toBeInTheDocument();
    expect(JSON.parse(window.localStorage.getItem('ajm.test-instance.pins') ?? '[]')).toHaveLength(20);
  });

  it('updates a pin snapshot and announces when the pinned job moves state on refresh', async () => {
    window.history.replaceState(null, '', '/?job=job-1');
    renderShell();
    await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' });
    fireEvent.click(screen.getByRole('button', { name: 'Pin Payments Import 1' }));
    await waitFor(() => expect(JSON.parse(window.localStorage.getItem('ajm.test-instance.pins') ?? '[]'))
      .toHaveLength(1));

    // The shared ['job','job-1'] query now reports the job as active again; Refresh job refetches it.
    vi.mocked(fetchJob).mockImplementation(async (id: string) => {
      const found = jobs.find((candidate) => candidate.id === id);
      if (!found) throw new Error('Job not found');
      return id === 'job-1' ? job(1, { state: 'ACTIVE', terminal: false, slingState: 'ACTIVE' }) : found;
    });
    fireEvent.click(screen.getByRole('button', { name: 'Refresh job' }));

    await waitFor(() => expect(JSON.parse(window.localStorage.getItem('ajm.test-instance.pins') ?? '[]')[0].state)
      .toBe('ACTIVE'));
  });

  it('opens the Trigger page prefilled from the job detail "Trigger new job with same params"', async () => {
    vi.mocked(fetchTriggerTemplate).mockResolvedValue({
      jobId: 'job-1', topic: 'com/acme/payments/import', omitted: false, entries: [],
    });
    window.history.replaceState(null, '', '/?job=job-1');
    renderShell();
    await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' });

    // Trigger-similar is inline in the action bar now, with no More disclosure to open first.
    expect(document.querySelector('.ajm-jobdetail__more')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /Trigger new job with same params/ }));

    expect(await screen.findByRole('heading', { level: 1, name: 'Trigger job' })).toBeInTheDocument();
    await waitFor(() => expect(fetchTriggerTemplate).toHaveBeenCalledWith('job-1'));

    // The handoff is one visit only: returning to Trigger from the rail starts clean rather
    // than loading the old job's template again.
    fireEvent.click(screen.getByRole('button', { name: /^Jobs/ }));
    await jobsReady();
    fireEvent.click(screen.getByRole('button', { name: 'Trigger job' }));
    await screen.findByRole('heading', { level: 1, name: 'Trigger job' });
    expect(vi.mocked(fetchTriggerTemplate)).toHaveBeenCalledTimes(1);
  });

  it('opens a job from an audit row link, and applies a topbar view from another tab', async () => {
    vi.mocked(fetchAudit).mockResolvedValue({
      records: [{
        id: 'audit-1', created: Date.now() - 60_000, action: 'STOP', actor: 'admin', role: 'admin',
        jobId: 'job-1', topic: 'com/acme/payments/import', outcome: 'STOPPED', message: 'Stopped.',
        durationMs: 12, metadata: { requestId: 'req-1' },
      }],
      total: 1,
      truncated: false,
    });
    renderShell();
    await jobsReady();

    // Topbar views work from the Jobs tab: applying Running now runs the filtered list query.
    const topbar = document.querySelector('.ajm-topbar') as HTMLElement;
    fireEvent.click(within(topbar).getByRole('button', { name: 'Running now' }));
    await waitFor(() => expect(vi.mocked(fetchJobs).mock.calls.at(-1)?.[0].states)
      .toEqual(['ACTIVE', 'QUEUED']));
    // The view chip names the applied view and its clear control resets the filters (#1).
    fireEvent.click(screen.getByRole('button', { name: /Clear view Running now/ }));

    // The Views menu follows onto Audit; there the audit row's job id opens the job detail.
    fireEvent.click(screen.getByRole('button', { name: 'Audit' }));
    await screen.findByRole('heading', { name: 'Audit trail' });
    expect(document.querySelector('.ajm-topbar .ajm-menu__summary[aria-label="Views"]')).not.toBeNull();
    fireEvent.click(await screen.findByRole('button', { name: 'Open job job-1' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' })).toBeInTheDocument();

    // The sidebar can collapse from the toggle (its inline handler runs through App).
    fireEvent.click(screen.getByRole('button', { name: 'Collapse sidebar' }));
    expect(document.querySelector('.ajm-rail')).toHaveClass('ajm-rail--collapsed');
  });
});
