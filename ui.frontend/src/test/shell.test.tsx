import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  AuditPage, Health, Job, ListResponse, Meta, QueueBoard, Stats, Summary,
} from '../api/types';
import App from '../App';
import { capabilities } from './fixtures';

/**
 * The console shell, mounted whole: `App` -> `Header` -> `JobsPage` -> the table, the detail page,
 * the audit trail and the about page, with the API module mocked at its boundary.
 *
 * This is the only test that proves the parts compose: one route in the address bar selects the
 * tab, the job and the filters, and every view reads the same meta.
 */

// One shared client mock (src/test/apiClientMock.ts); the factory is hoisted, so the
// module is imported dynamically.
vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock());

import {
  ApiError, fetchAudit, fetchDiagnostics, fetchHealth, fetchJob, fetchJobs, fetchMeta,
  fetchQueue, fetchQuarantine, fetchScheduled, fetchStats, purgeAudit,
} from '../api/client';


const summary: Summary = { total: 4, active: 1, queued: 1, succeeded: 1, failed: 1, stopped: 0 };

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
    phases: [{ number: 1, message: 'Payload received', detail: 'Payload received', status: 'COMPLETED' }],
    progressLog: ['[09:00] started'],
    properties: { queue: 'payments' },
    ...over,
  };
}

const jobs = [job(1), job(2), job(3, { state: 'ACTIVE', terminal: false }), job(4, { state: 'SUCCEEDED' })];

function listResponse(over: Partial<ListResponse> = {}): ListResponse {
  return {
    jobs,
    summary,
    // The status strip is fed the pre-filter facet counts; without them it is hidden (F2/F4).
    stateCounts: summary,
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
    title: 'Jobs',
    version: '9.9.9',
    instanceId: 'test-instance',
    generatedAt: '2026-12-11T09:00:00Z',
    csrfTokenUrl: '/libs/granite/csrf/token.json',
    user: { id: 'admin', role: 'admin' },
    capabilities,
    topics: [{ topic: 'com/acme/payments/import', label: 'Payments Import' }],
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
    features: { quarantine: true },
    readOnlyMode: false,
    runModes: 'author,dev',
    environment: { label: 'dev-author', configured: true, unresolved: false, detail: '' },
    topology: {
      profile: 'sdk', tier: 'author', mutableApps: true, selfServiceConfig: true, installPermitted: true,
      packageManager: true, cloud: false, sdk: true, author: true, publish: false, probeFailed: false,
      detail: 'run modes author,dev', links: {},
    },
    ...over,
  };
}

const stats: Stats = {
  overall: { active: 1, queued: 1, finished: 10, failed: 2 },
  topics: [],
  history: [
    { t: 1, active: 1, queued: 0, failed: 0, finished: 1, processed: 2 },
    { t: 2, active: 2, queued: 1, failed: 1, finished: 2, processed: 3 },
  ],
  health: {},
  capabilities,
  generatedAt: '2026-12-11T09:00:00Z',
};

const health: Health = {
  status: 'UP', version: '9.9.9', instanceId: 'test-instance', jobManagerAvailable: true,
  uptimeMs: 1000, environment: undefined, topology: undefined,
  console: {
    status: 'PASS', fail: 0, warn: 1, unknown: 0, generatedAt: '2026-12-11T09:00:00Z',
    tags: ['aem-job-manager-console'],
    rows: [{ id: 'audit', label: 'Audit writes', status: 'PASS', detail: 'Last write 3 s ago.', scope: 'console' }],
  },
  readiness: {
    status: 'PASS', fail: 0, warn: 0, generatedAt: '2026-12-11T09:00:00Z',
    checks: [{ id: 'groups', label: 'Console groups', status: 'PASS', detail: '3 configured groups resolve.' }],
  },
};

const auditPage: AuditPage = {
  records: [
    {
      id: 'audit-1', created: Date.now() - 60_000, action: 'STOP', actor: 'admin', role: 'admin',
      jobId: 'job-1', topic: 'com/acme/payments/import', outcome: 'STOPPED', message: 'Stopped during an incident.',
      durationMs: 42, metadata: { requestId: 'req-9' },
    },
  ],
  total: 1,
  truncated: true,
};

const queueBoard: QueueBoard = {
  generatedAt: '2026-12-11T09:00:00Z', sloMs: 300_000, sloState: 'BREACH', sampleLimitPerTopic: 50,
  truncated: false, queues: [], notes: [], stale: false, ageMs: 0, staleAfterMs: 180_000,
  sampleDurationMs: 12,
} as QueueBoard;

const scheduled = {
  items: [], total: 0, generatedAt: '2026-12-11T09:00:00Z', readOnlyMode: false, writable: true,
  canCancel: true, horizonDays: 30, note: '',
};

const quarantine = {
  records: [], total: 0, truncated: false, fingerprints: [], generatedAt: '2026-12-11T09:00:00Z',
};

/* ── harness ──────────────────────────────────────────────────────────────── */

let client: QueryClient;

const metaMock = vi.mocked(fetchMeta);
const jobsMock = vi.mocked(fetchJobs);
const jobMock = vi.mocked(fetchJob);

beforeAll(() => {
  // The jobs table virtualises its rows; a fixed viewport is the minimum layout jsdom lacks.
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
  window.history.replaceState({}, '', '/');
  vi.clearAllMocks();

  metaMock.mockResolvedValue(meta());
  jobsMock.mockResolvedValue(listResponse());
  jobMock.mockImplementation(async (id: string) => {
    const found = jobs.find((candidate) => candidate.id === id);
    if (!found) throw new Error('Job not found');
    return found;
  });
  vi.mocked(fetchStats).mockResolvedValue(stats);
  vi.mocked(fetchHealth).mockResolvedValue(health);
  vi.mocked(fetchAudit).mockResolvedValue(auditPage);
  vi.mocked(fetchQueue).mockResolvedValue(queueBoard);
  vi.mocked(fetchDiagnostics).mockResolvedValue({} as never);
  vi.mocked(fetchScheduled).mockResolvedValue(scheduled);
  vi.mocked(fetchQuarantine).mockResolvedValue(quarantine);
  vi.mocked(purgeAudit).mockResolvedValue({ removedBuckets: 1, olderThanDays: 90 });
});

afterEach(() => {
  client.clear();
});

function renderShell() {
  return render(
    <QueryClientProvider client={client}>
      <App />
    </QueryClientProvider>,
  );
}

function openAdmin() {
  const system = screen.getByRole('navigation', { name: 'System' });
  fireEvent.click(within(system).getByRole('button', { name: 'Admin' }));
}

async function applyViewFromAdmin(name: string | RegExp) {
  openAdmin();
  await screen.findByRole('heading', { name: 'Admin' });
  const card = screen.getByRole('region', { name: 'Saved views' });
  fireEvent.click(within(card).getByRole('button', { name }));
  await screen.findByRole('table', { name: 'Jobs' });
}

const shell = () => document.querySelector<HTMLElement>('.ajm-shell') as HTMLElement;

/* ── the gates in front of the console ─────────────────────────────────────── */

describe('the shell’s load states', () => {
  it('shows a loading screen while the meta request is in flight', () => {
    metaMock.mockReturnValue(new Promise<Meta>(() => undefined));
    renderShell();
    expect(screen.getByText('Connecting to the AEM job manager…')).toBeInTheDocument();
    expect(screen.queryByRole('navigation', { name: 'Sections' })).toBeNull();
  });

  it('asks for a sign-in when the session is not authenticated', async () => {
    metaMock.mockRejectedValue(new ApiError(401, 'UNAUTHENTICATED', 'Not signed in.'));
    renderShell();
    expect(await screen.findByRole('heading', { name: 'Sign in to AEM' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Sign in' })).toHaveAttribute(
      'href', expect.stringContaining('/libs/granite/core/content/login.html'),
    );
  });

  it('explains which groups grant access when the role is too low', async () => {
    metaMock.mockRejectedValue(new ApiError(403, 'FORBIDDEN', 'Not a member of a console group.'));
    renderShell();
    expect(await screen.findByRole('heading', { name: 'Jobs console access required' })).toBeInTheDocument();
    expect(screen.getByText('viewerGroups')).toBeInTheDocument();
    expect(screen.getByText('operatorGroups')).toBeInTheDocument();
    expect(screen.getByText('adminGroups')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Open AEM login' })).toBeInTheDocument();
  });

  it('shows the server’s message for a server-side failure', async () => {
    metaMock.mockRejectedValue(new ApiError(503, 'HTTP_503', 'The job manager bundle is not active.'));
    renderShell();
    expect(await screen.findByText('The job manager bundle is not active.')).toBeInTheDocument();
  });
});

/* ── the console itself ───────────────────────────────────────────────────── */

describe('the mounted console', () => {
  it('renders the rail, the topbar and the jobs list', async () => {
    renderShell();

    expect(await screen.findByRole('table', { name: 'Jobs' })).toBeInTheDocument();
    const views = screen.getByRole('navigation', { name: 'Views' });
    expect(within(views).getByRole('button', { name: /Jobs/ })).toHaveAttribute('aria-current', 'page');
    // #13: Trigger job is pinned under Jobs; the Scheduling segment is gone.
    expect(within(views).getByRole('button', { name: 'Trigger job' })).toBeInTheDocument();
    expect(within(views).queryByRole('button', { name: /Scheduled/ })).toBeNull();

    const system = screen.getByRole('navigation', { name: 'System' });
    expect(within(system).getByRole('button', { name: 'Audit' })).toBeInTheDocument();
    expect(within(system).getByRole('button', { name: 'About' })).toBeInTheDocument();
    expect(within(system).getByRole('button', { name: 'Admin' })).toBeInTheDocument();

    // Identity is in the topbar; the instance facts moved to Admin.
    expect(screen.getAllByText('admin').length).toBeGreaterThan(0);
    // The rail brands the console with the instance's own title.
    expect(document.querySelector('.ajm-rail__brand b')).toHaveTextContent('Jobs');
    // …and with the product mark: the brand asset, not initials.
    const mark = document.querySelector<HTMLImageElement>('img.ajm-rail__avatar');
    expect(mark).not.toBeNull();
    expect(mark?.getAttribute('src') ?? '').toMatch(/svg/i);
    expect(mark?.getAttribute('alt')).toBe('');
    expect(document.querySelector('.ajm-crumbs')).toHaveTextContent('Tools');
  });

  it('names the current page in the breadcrumb on every tab (F20)', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });

    const crumbs = () => screen.getByRole('navigation', { name: 'Breadcrumb' });
    // The console root and the page it is showing, never the console title on every tab.
    expect(crumbs()).toHaveTextContent('Tools · Jobs');
    expect(within(crumbs()).getByText('Jobs')).toHaveAttribute('aria-current', 'page');

    const system = screen.getByRole('navigation', { name: 'System' });
    for (const [button, heading, trail] of [
      ['Audit', 'Audit trail', 'Tools · Jobs · Audit'],
      ['About', 'About this console', 'Tools · Jobs · About'],
      ['Admin', 'Admin', 'Tools · Jobs · Admin'],
    ] as const) {
      fireEvent.click(within(system).getByRole('button', { name: button }));
      await screen.findByRole('heading', { name: heading });
      expect(crumbs()).toHaveTextContent(trail);
      expect(within(crumbs()).getByText(button)).toHaveAttribute('aria-current', 'page');
      // The trail is also the tooltip, so a topbar that ellipsises it still answers.
      expect(crumbs()).toHaveAttribute('title', trail);
    }
  });

  it('offers team views from a Views dropdown beside Preferences on every tab (#1)', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });

    // The chip bar moved out of the Jobs page into a topbar dropdown beside Preferences,
    // available on every tab; the same ViewBar also stays in Admin settings.
    const topbar = document.querySelector('.ajm-topbar') as HTMLElement;
    // The popover trigger is a `<summary>` inside the topbar's Views menu (not a <button>).
    expect(topbar.querySelector('.ajm-menu__summary[aria-label="Views"]')).not.toBeNull();
    expect(within(topbar).getByRole('region', { name: 'Views' })).toHaveTextContent('Running now');
    // The rail keeps the short name: Jobs / Trigger job / Parked are destinations, not saved filters.
    const rail = screen.getByRole('navigation', { name: 'Views' });
    expect(within(rail).getByRole('button', { name: /Jobs/ })).toHaveAttribute('aria-current', 'page');

    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });
    // Still there off the Jobs tab: the dropdown follows the operator, not just the list.
    expect(document.querySelector('.ajm-topbar .ajm-menu__summary[aria-label="Views"]')).not.toBeNull();
    const card = screen.getByRole('region', { name: 'Saved views' });
    expect(within(card).getByRole('button', { name: /Running now/ })).toBeInTheDocument();
  });

  it('shows Admin and Audit only to administrators', async () => {
    metaMock.mockResolvedValue(meta({
      user: { id: 'olga', role: 'operator' },
      capabilities: { ...capabilities, role: 'operator', canViewAudit: false },
    }));
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });
    const system = screen.getByRole('navigation', { name: 'System' });
    expect(within(system).queryByRole('button', { name: 'Audit' })).toBeNull();
    expect(within(system).queryByRole('button', { name: 'Admin' })).toBeNull();
    expect(within(system).getByRole('button', { name: 'About' })).toBeInTheDocument();
  });

  it('renders the counts, the filters and no triage lane', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });
    expect(await screen.findByRole('region', { name: 'Job summary' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Filters' })).toBeInTheDocument();
    // The lane was removed with the redesign: the table is the console.
    expect(screen.queryByRole('region', { name: 'Triage' })).toBeNull();
    expect(screen.queryByText(/24-hour trends/)).toBeNull();
    // The strip is the server's own facet counts, not the rows on screen: two rows read FAILED and
    // the window's facet says 1. (The Total cell is gone — the list heading owns the count, F22.)
    expect(screen.getByTitle('Failed: 1 in this window')).toBeInTheDocument();
  });

  it('does not offer the audit tab to a role that cannot read the trail', async () => {
    metaMock.mockResolvedValue(meta({
      capabilities: { ...capabilities, canViewAudit: false, canPurgeAudit: false, role: 'viewer' },
    }));
    renderShell();
    const views = await screen.findByRole('navigation', { name: 'Views' });
    expect(within(views).getByRole('button', { name: /Jobs/ })).toBeInTheDocument();
    const system = screen.getByRole('navigation', { name: 'System' });
    expect(within(system).queryByRole('button', { name: 'Audit' })).toBeNull();
    expect(within(system).getByRole('button', { name: 'About' })).toBeInTheDocument();
  });

  it('shows the break-glass badge while a grant is live', async () => {
    metaMock.mockResolvedValue(meta({
      capabilities: { ...capabilities, writable: true, readOnlyMode: false },
      elevation: {
        allowElevation: true, maxMinutes: 120, active: true, actor: 'admin', reason: 'incident',
        ticket: 'INC-1', expiresAt: new Date(Date.now() + 20 * 60_000).toISOString(),
      },
    }));
    renderShell();
    expect(await screen.findByText(/Writes on/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Disable' })).toBeInTheDocument();
  });

  it('offers the elevation dialog to an administrator on a frozen console', async () => {
    metaMock.mockResolvedValue(meta({
      readOnlyMode: true,
      capabilities: { ...capabilities, writable: false, readOnlyMode: true },
      elevation: { allowElevation: true, maxMinutes: 120, active: false, actor: null, reason: null, ticket: null, expiresAt: null },
    }));
    renderShell();

    fireEvent.click(await screen.findByRole('button', { name: /Enable writes/ }));
    const dialog = screen.getByRole('dialog', { name: 'Enable writes' });
    expect(dialog).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Ticket (optional)')).toBeInTheDocument();
  });

  it('switches the theme and remembers it', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });
    const before = shell().getAttribute('data-theme');

    fireEvent.click(screen.getByText('Preferences'));
    // The control names the setting it changes now, not just the value it will switch to.
    fireEvent.click(screen.getByRole('button', { name: /^Theme: / }));
    expect(shell().getAttribute('data-theme')).not.toBe(before);
    expect(JSON.parse(window.localStorage.getItem('aem.jobmanager.theme') as string)).toEqual({
      v: 1, value: shell().getAttribute('data-theme'),
    });
  });

  it('changes the auto-refresh cadence from the preferences menu', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });
    fireEvent.click(screen.getByText('Preferences'));
    const select = screen.getByLabelText('Auto-refresh');
    fireEvent.change(select, { target: { value: '60' } });
    expect(JSON.parse(window.localStorage.getItem('aem.jobmanager.refresh') as string)).toEqual({
      v: 1, value: 60,
    });
  });

  it('closes the topbar menus when the operator clicks outside them', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });

    for (const label of ['Preferences']) {
      const summary = document.querySelector<HTMLElement>(`.ajm-menu__summary[aria-label="${label}"]`);
      const menu = summary?.closest('details') as HTMLDetailsElement;
      fireEvent.click(summary!);
      expect(menu.open).toBe(true);

      // A click inside the panel is not a dismissal: a preference is changed with the menu up.
      fireEvent.mouseDown(menu.querySelector('.ajm-menu__body')!);
      expect(menu.open).toBe(true);

      // A click anywhere else closes it, so the panel cannot outlive the thing it covered.
      fireEvent.mouseDown(document.body);
      expect(menu.open).toBe(false);
    }
  });

  it('ends every dropdown trigger in the same chevron, and says so only once', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });

    for (const label of ['Preferences']) {
      const summary = document.querySelector<HTMLElement>(`.ajm-menu__summary[aria-label="${label}"]`);
      const chevrons = summary!.querySelectorAll('svg.ajm-chevron');
      // One glyph, at the end of the trigger: Preferences carries its icon and one chevron.
      expect(chevrons).toHaveLength(1);
      expect(chevrons[0]).toHaveAttribute('aria-hidden', 'true');
      // The flip is CSS on `[open] > summary`; the summary only has to carry the glyph.
      const menu = summary!.closest('details') as HTMLDetailsElement;
      fireEvent.click(summary!);
      expect(menu.open).toBe(true);
      fireEvent.mouseDown(document.body);
    }

    // The multi-select topics trigger is the third kind of dropdown in the same bar, and it carries
    // the same chevron — the native <select>s beside it draw it as a background layer.
    expect(document.querySelector('.ajm-field--button svg.ajm-chevron')).not.toBeNull();
  });
});

/* ── the route ────────────────────────────────────────────────────────────── */

describe('the address bar owns the view', () => {
  it('opens the job named by ?job= and returns to the list', async () => {
    window.history.replaceState({}, '', '/?job=job-2');
    renderShell();

    expect(await screen.findByRole('heading', { level: 1, name: 'Payments Import 2' })).toBeInTheDocument();
    // The list is not on screen behind the detail: the route replaced it.
    expect(screen.queryByRole('grid', { name: 'Jobs' })).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: /Back to jobs/ }));
    await waitFor(() => expect(screen.getByRole('grid', { name: 'Jobs' })).toBeInTheDocument());
    expect(window.location.search).not.toContain('job=');
  });

  it('opens the popup over the list and hands the same job to the full page', async () => {
    renderShell();
    // The skeleton shares the table role; the select-all box only exists once rows have landed.
    await screen.findByRole('grid', { name: 'Jobs' });
    fireEvent.click(screen.getAllByRole('button', { name: /^Open / })[0]);

    const dialog = await screen.findByRole('dialog', { name: 'Job detail' });
    // Portalled to the body: AEM's transformed Granite panel would otherwise clip the backdrop.
    expect(dialog.closest('.ajm-dialog')?.parentElement).toBe(document.body);
    // The list stays on screen behind the popup, and the route names the job.
    expect(screen.getByRole('grid', { name: 'Jobs' })).toBeInTheDocument();
    const address = window.location.search;
    expect(address).toContain('job=');

    fireEvent.click(within(dialog).getByRole('button', { name: 'Open full page' }));

    // Same job, now as the route's page: the popup closes and the address bar does not change.
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Job detail' })).toBeNull());
    expect(screen.queryByRole('grid', { name: 'Jobs' })).toBeNull();
    expect(window.location.search).toBe(address);
    expect(await screen.findByRole('heading', { level: 1, name: 'Payments Import 1' })).toBeInTheDocument();
  });

  it('opens the audit trail from the tab and keeps it in the hash', async () => {
    renderShell();
    const nav = await screen.findByRole('navigation', { name: 'System' });
    fireEvent.click(within(nav).getByRole('button', { name: 'Audit' }));

    expect(await screen.findByRole('heading', { name: 'Audit trail' })).toBeInTheDocument();
    // The tab is console state: remembered in storage, absent from the address bar.
    expect(window.localStorage.getItem('aem.jobmanager.tab')).toContain('audit');
    expect(window.location.hash).toBe('');
    // The trail the server returned is rendered row by row.
    expect(await screen.findByText('Stopped during an incident.')).toBeInTheDocument();
    expect(screen.getByText('req-9')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Export CSV/ })).toHaveAttribute(
      'href', expect.stringContaining('audit.csv'),
    );
  });

  it('opens the about page from the tab', async () => {
    renderShell();
    const nav = await screen.findByRole('navigation', { name: 'System' });
    fireEvent.click(within(nav).getByRole('button', { name: 'About' }));

    expect(await screen.findByRole('heading', { name: 'About this console' })).toBeInTheDocument();
    expect(window.localStorage.getItem('aem.jobmanager.tab')).toContain('about');
    expect(window.location.hash).toBe('');
    expect(await screen.findByRole('heading', { name: /Your access/ })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Readiness' })).toBeInTheDocument();
    expect(screen.getByText(/Version 9.9.9/)).toBeInTheDocument();
  });

  it('shows the scope notice instead of an empty table when no topics are configured', async () => {
    jobsMock.mockResolvedValue(listResponse({
      jobs: [],
      notice: { code: 'NO_TOPICS_CONFIGURED', message: 'No application topics are registered on this instance.' },
    }));
    renderShell();

    const notice = await screen.findByText('The application-jobs scope is empty.');
    expect(notice).toBeInTheDocument();
    expect(screen.getByText('No application topics are registered on this instance.')).toBeInTheDocument();

    // F5: the notice explains the scope, it does not replace the content slot. Without the empty
    // state the shipped instance showed 540 px of blank scrollport with no way back.
    const emptySlot = document.querySelector('.ajm-table__empty') as HTMLElement;
    expect(within(emptySlot).getByRole('button', { name: /Reset filters/ })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Show all topics' }));
    // The scope is console state: persisted for the next visit, never turned into a query parameter.
    await waitFor(() => expect(window.localStorage.getItem('aem.jobmanager.filters'))
      .toContain('"scope":"all"'));
    expect(new URLSearchParams(window.location.search).has('scope')).toBe(false);
  });

  it('reports a failed list request with a retry', async () => {
    // The URL carries one explicit filter, so the failing request is the only one: one query key,
    // one error, one banner.
    window.history.replaceState({}, '', '/?state=FAILED&range=7d');
    jobsMock.mockRejectedValueOnce(new Error('The jobs query timed out.'));
    renderShell();

    const banner = await waitFor(() => {
      const found = document.querySelector<HTMLElement>('.ajm-banner--error');
      expect(found).not.toBeNull();
      return found as HTMLElement;
    });
    // The banner names the failure and repeats the server's own words beside it.
    expect(banner).toHaveTextContent('The jobs query failed.');
    expect(banner).toHaveTextContent('The jobs query timed out.');

    fireEvent.click(within(banner).getByRole('button', { name: /Retry/ }));
    await waitFor(() => expect(jobsMock.mock.calls.length).toBeGreaterThan(1));
  });

  it('drops the view when the operator clears the filters', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });

    await applyViewFromAdmin(/Running now/);
    await waitFor(() => expect(window.localStorage.getItem('aem.jobmanager.view') ?? '')
      .toContain('running-now'));

    fireEvent.click(screen.getByRole('button', { name: 'Reset filters' }));

    // The view named the preset those filters came from: clearing them clears its id in storage,
    // which is where the selection lives.
    await waitFor(() => expect(window.localStorage.getItem('aem.jobmanager.view') ?? '')
      .not.toContain('running-now'));
    expect(window.location.search).toBe('');
  });

  it('shows shared views to an operator but keeps them apply-only (Admin stays admin-only)', async () => {
    metaMock.mockResolvedValue(meta({
      user: { id: 'olga', role: 'operator' },
      // A topic-scoped operator: may retry, may not stop. Changing views is admin-only now (#1).
      capabilities: { ...capabilities, role: 'operator', canStop: false, canViewAudit: false },
    }));
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });

    // The Views bar is present — every member sees team triage views — but the save control is
    // disabled (and the server refuses ROLE_TOO_LOW for an operator anyway).
    expect(screen.getByRole('region', { name: 'Views' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Save view/ })).toBeDisabled();
    expect(screen.queryByRole('button', { name: /^Delete view / })).toBeNull();
    const system = screen.getByRole('navigation', { name: 'System' });
    expect(within(system).queryByRole('button', { name: 'Admin' })).toBeNull();
    expect(within(system).queryByRole('button', { name: 'Audit' })).toBeNull();
  });

  it('does not offer a viewer the save control, or a Delete beside a view', async () => {
    metaMock.mockResolvedValue(meta({
      user: { id: 'vic', role: 'viewer' },
      capabilities: {
        ...capabilities, role: 'viewer', canStop: false, canRetry: false, canRemove: false,
        canRequeue: false, canViewAudit: false, canPurgeAudit: false, writable: false,
      },
    }));
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });

    // A viewer sees the team views to apply them, but gets no way to change the shared set.
    expect(screen.getByRole('region', { name: 'Views' })).toHaveTextContent('Needs triage');
    expect(screen.getByRole('button', { name: /Save view/ })).toBeDisabled();
    expect(screen.queryByRole('button', { name: /^Delete view / })).toBeNull();
  });
});

/* ── the console's own defaults ───────────────────────────────────────────── */

describe('the console’s own defaults', () => {
  it('leaves a pristine address bar alone instead of pre-selecting a triage preset', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });
    await waitFor(() => expect(jobsMock).toHaveBeenCalled());

    // Nothing is written into the URL on arrival, and no view claims to be the current one.
    expect(window.location.search).toBe('');
    expect(document.querySelector('.ajm-views [aria-current="page"]')).toBeNull();

    // The one request is the untouched default window: every state, the last 24 hours.
    const params = jobsMock.mock.calls[0][0];
    expect(params.states).toEqual([]);
    // The relative window travels unresolved and is turned into `from` per request, so a tab left
    // open keeps meaning "the last 24 hours" instead of pinning the window to page load.
    expect(params.range).toBe('24h');
    expect(params.from).toBeUndefined();
  });

  it('applies a view and marks it as the only current one', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });
    await waitFor(() => expect(jobsMock).toHaveBeenCalled());

    await applyViewFromAdmin(/Running now/);

    await waitFor(() => expect(jobsMock.mock.calls.at(-1)?.[0].states).toEqual(['ACTIVE', 'QUEUED']));
    expect(window.localStorage.getItem('aem.jobmanager.view') ?? '').toContain('running-now');
    // The preset is console state, so it never appears in the address bar.
    expect(window.location.search).toBe('');

    // Both mounts (topbar dropdown + Admin card) mirror the same state, one active entry each.
    const topbarCurrent = document.querySelectorAll('.ajm-topbar .ajm-views [aria-current="page"]');
    expect(topbarCurrent).toHaveLength(1);
    expect(topbarCurrent[0]).toHaveTextContent('Running now');

    openAdmin();
    await screen.findByRole('heading', { name: 'Admin' });
    const adminCurrent = document.querySelectorAll('main .ajm-views [aria-current="page"]');
    expect(adminCurrent).toHaveLength(1);
    expect(adminCurrent[0]).toHaveTextContent('Running now');
  });

  it('names the applied view in the chrome, not only inside Admin settings (F26)', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });
    // Nothing applied: no chip, because a chip reading "View: every row" is noise.
    expect(document.querySelector('.ajm-view-chip')).toBeNull();

    await applyViewFromAdmin(/Needs triage/);

    await waitFor(() => expect(document.querySelector('.ajm-view-chip')).toHaveTextContent('View: Needs triage'));
    expect(document.querySelector('.ajm-view-chip')).toHaveAttribute('data-active-view', 'needs-triage');

    // Clearing the filters clears the chip with them: it names the preset the visible rows came from.
    fireEvent.click(screen.getByRole('button', { name: 'Reset filters' }));
    await waitFor(() => expect(document.querySelector('.ajm-view-chip')).toBeNull());
  });
});

/* ── keyboard ─────────────────────────────────────────────────────────────── */

describe('shell shortcuts', () => {
  it('opens the command palette with ⌘K and closes it with Escape', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });

    fireEvent.keyDown(document.body, { key: 'k', metaKey: true });
    const palette = await screen.findByRole('dialog', { name: 'Command palette' });
    expect(palette).toBeInTheDocument();
    // The palette searches the loaded rows, not a second request.
    await waitFor(() => expect(screen.getByRole('combobox', { name: 'Search commands and jobs' })).toBeInTheDocument());

    fireEvent.keyDown(screen.getByRole('combobox', { name: 'Search commands and jobs' }), { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Command palette' })).toBeNull());
  });

  it('opens the palette from the header button too', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });
    fireEvent.click(screen.getByRole('button', { name: /Search/ }));
    expect(await screen.findByRole('dialog', { name: 'Command palette' })).toBeInTheDocument();
  });

  it('runs a palette command against the live console', async () => {
    renderShell();
    await screen.findByRole('table', { name: 'Jobs' });
    fireEvent.keyDown(document.body, { key: 'k', ctrlKey: true });

    const input = await screen.findByRole('combobox', { name: 'Search commands and jobs' });
    fireEvent.change(input, { target: { value: 'audit' } });
    fireEvent.keyDown(input, { key: 'Enter' });

    // "Go to audit" is a real navigation, not a dead entry.
    expect(await screen.findByRole('heading', { name: 'Audit trail' })).toBeInTheDocument();
    await waitFor(() => expect(window.localStorage.getItem('aem.jobmanager.tab')).toContain('audit'));
  });
});
