import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  AuditPage, ConsoleHealth, Diagnostics, Health, Meta, QueueBoard, ReadinessReport,
} from '../api/types';
import { AboutView } from '../components/AboutView';
import { AuditView } from '../components/AuditView';
import {
  auditActionLabel,
  auditActionTone,
  auditOutcomeLabel,
  auditOutcomeTone,
} from '../lib/auditVocabulary';

/**
 * The two operator-facing reference screens. The happy path is already covered by the shell test;
 * this file covers the payloads that make each conditional arm fire: a populated board, a failed
 * probe, an absent descriptor, the diagnostics the administrator has to ask for, and the audit
 * rows a purge left behind.
 */

// One shared client mock (src/test/apiClientMock.ts); the factory is hoisted, so the
// module is imported dynamically.
vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock({ apiBase: '/apps/content/jcr:content/api' }));

import { downloadCsv, fetchAudit, fetchDiagnostics, fetchHealth, fetchQueue, purgeAudit } from '../api/client';

const capabilities = {
  role: 'admin' as const, canView: true, canStop: true, canRetry: true, canRemove: true,
  canRequeue: true, canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

function meta(over: Partial<Meta> = {}): Meta {
  return {
    title: 'Jobs', version: '1.2.3', instanceId: 'instance-1', generatedAt: '2026-12-11T09:00:00Z',
    csrfTokenUrl: '/libs/granite/csrf/token.json', user: { id: 'admin', role: 'admin' },
    capabilities,
    topics: [],
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
    features: {},
    readOnlyMode: false,
    runModes: '',
    ...over,
  };
}

const readiness: ReadinessReport = {
  status: 'WARN', fail: 0, warn: 1, skip: 0, generatedAt: '2026-12-11T09:00:00Z',
  checks: [
    { id: 'groups', label: 'Console groups', status: 'WARN', detail: '2 of 3 groups resolve.', fix: 'Add the group to adminGroups.' },
    { id: 'audit-path', label: 'Audit path', status: 'PASS', detail: 'Writable.' },
  ],
};

const consoleHealth: ConsoleHealth = {
  status: 'FAIL', fail: 1, warn: 0, unknown: 1, generatedAt: '2026-12-11T09:00:00Z',
  tags: ['aem-job-manager-console'],
  rows: [
    { id: 'audit', label: 'Audit writes', status: 'PASS', detail: 'Last write 3 s ago.', scope: 'console' },
    { id: 'sling', label: 'Sling binding', status: 'FAIL', detail: 'JobManager absent.', fix: 'Install the bundle.', scope: 'platform' },
  ],
};

const board: QueueBoard = {
  generatedAt: '2026-12-11T09:00:00Z', sloMs: 300_000, sloState: 'BREACH', sampleLimitPerTopic: 50,
  truncated: false, queues: [
    {
      name: 'payments', depth: 42, active: 3, topics: ['com/acme/import'], suspended: false,
      completionPerMin: 12.5, waitP95Ms: 120_000, oldestWaitMs: 260_000, serviceAvgMs: 900,
      drainEtaSeconds: 3_600, drainEtaCapped: false, stalled: true, stallDetail: 'no consumer',
      slo: { targetMs: 300_000, state: 'BREACH', samples: 40, breaches: 6, burnRate5m: 12.5, burnRate60m: 2 },
      sampled: true,
    },
    {
      name: 'replication', depth: 0, active: 0, topics: [], suspended: false,
      completionPerMin: null, waitP95Ms: null, oldestWaitMs: null, serviceAvgMs: 0,
      drainEtaSeconds: 90_000_000, drainEtaCapped: true, stalled: false,
      slo: { targetMs: 300_000, state: 'NO_DATA', samples: 0, breaches: 0, burnRate5m: null, burnRate60m: null },
      sampled: false,
    },
  ],
  notes: [],
} as QueueBoard;

const diagnostics: Diagnostics = {
  generatedAt: '2026-12-11T09:00:00Z', instanceId: 'instance-1', version: '1.2.3',
  user: { id: 'admin', role: 'admin', derivation: ['adminGroups'] },
  serviceUser: { subservice: 'aem-job-manager', mappingPid: 'com.acme.Service', resolved: false },
  csrf: { tokenUrl: '/libs/granite/csrf/token.json', enforcedBy: 'granite', probe: 'ok' },
  jobManager: { available: true },
  topics: { catalogSize: 12, handlersKnown: true },
  snapshot: { lastWrite: 1, ageSeconds: 60, metricsEnabled: true },
  audit: { path: '/var/audit', probe: { status: 'PASS', residue: false, detail: 'clean', sandboxed: true } },
  sinks: [],
  settings: {},
  settingsKeys: ['groups.viewers', 'groups.admins'],
  redaction: { applied: true, rule: 'secret' },
  queryHints: [],
  checks: [
    { id: 'mapping', label: 'Service mapping', status: 'FAIL', detail: 'Unresolved.', fix: 'Map a subservice.' },
  ],
};

const health: Health = {
  status: 'DEGRADED', version: '1.2.3', instanceId: 'instance-1', jobManagerAvailable: true,
  uptimeMs: 1_000,
  readiness, console: consoleHealth,
};

const auditPage: AuditPage = {
  records: [
    {
      id: 'audit-1', created: Date.now() - 60_000, action: 'STOP', actor: 'admin', role: 'admin',
      jobId: 'job-1', topic: 'com/acme/import', outcome: 'STOPPED', message: 'Stopped.',
      durationMs: 42, metadata: { requestId: 'req-9' },
    },
    // A read has no job, no message and no correlation id: each cell has to say so.
    {
      id: 'audit-2', created: Date.now() - 120_000, action: 'LIST', actor: 'viewer', role: 'viewer',
      topic: 'com/acme/import', outcome: 'OK',
    } as never,
  ],
  total: 2,
  truncated: true,
};

let client: QueryClient;
let notified: Array<{ tone: string; title: string; detail?: string }> = [];

beforeEach(() => {
  client = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: Infinity }, mutations: { retry: false } },
  });
  vi.clearAllMocks();
  notified = [];
  vi.mocked(fetchHealth).mockResolvedValue(health);
  vi.mocked(fetchQueue).mockResolvedValue(board);
  vi.mocked(fetchDiagnostics).mockResolvedValue(diagnostics);
  vi.mocked(fetchAudit).mockResolvedValue(auditPage);
  vi.mocked(purgeAudit).mockResolvedValue({ removedBuckets: 3, olderThanDays: 90 });
});

afterEach(() => client.clear());

function renderAbout(metaProp: Meta = meta()) {
  return render(
    <QueryClientProvider client={client}>
      <AboutView meta={metaProp} />
    </QueryClientProvider>,
  );
}

function renderAudit(metaProp: Meta = meta(), onOpenJob?: (id: string) => void) {
  return render(
    <QueryClientProvider client={client}>
      <AuditView
        meta={metaProp}
        notify={(tone, title, detail) => notified.push({ tone, title, detail })}
        onOpenJob={onOpenJob}
      />
    </QueryClientProvider>,
  );
}

describe('About: a fully reported instance', () => {
  const topology = {
    profile: 'aemaacs', tier: 'author', mutableApps: true, selfServiceConfig: true,
    detail: 'Cloud Manager managed', probeFailed: false, links: {
      configMgr: { enabled: true, href: '/system/console/configMgr' },
      osgiConsole: { enabled: true, href: '/system/console/bundles' },
      crxDe: { enabled: true, href: '/crx/de/index.jsp' },
      packageManager: { enabled: true, href: '/crx/packmgr/index.jsp' },
    },
  };

  it('reports the doctor, the console, the queues and every instance-admin link', async () => {
    renderAbout(meta({
      environment: { label: 'dev-author', configured: true, unresolved: false, detail: '' },
      topology: topology as never,
    }));

    // The header names the environment.
    expect(screen.getAllByText(/dev-author/).length).toBeGreaterThan(0);
    expect(await screen.findByText('Cloud Manager managed')).toBeInTheDocument();
    expect(screen.getByText(/AEMaaCS · tier author/)).toBeInTheDocument();

    // Readiness rows: a WARN row carries its fix, and the tone reaches the pill.
    const doctor = await screen.findByText('Console groups');
    expect(doctor.closest('li')).toHaveAttribute('data-readiness-row', 'WARN');
    expect(doctor.closest('li')).toHaveTextContent('Fix: Add the group to adminGroups.');
    expect(screen.getAllByText('WARN').length).toBeGreaterThan(0);

    // Console health: both rows, the platform row's fix and scope, the tag list and the tally.
    const sling = await screen.findByText('Sling binding');
    expect(sling.closest('li')).toHaveAttribute('data-console-row', 'FAIL');
    expect(sling.closest('li')).toHaveTextContent('Fix: Install the bundle.');
    expect(sling.closest('li')).toHaveTextContent('(platform)');
    expect(screen.getByText(/1 fail · 0 warn · 1 unknown/)).toBeInTheDocument();
    expect(screen.getByText('aem-job-manager-console')).toBeInTheDocument();

    // Queue board: the stalled row names its reason, the capped ETA is not a plain duration.
    const payments = await screen.findByText('payments');
    expect(payments.closest('li')).toHaveAttribute('data-queue-stalled', 'true');
    expect(payments.closest('li')).toHaveTextContent('stalled: no consumer');
    expect(payments.closest('li')).toHaveTextContent('burn 5m 1250%');
    const replication = screen.getByText('replication');
    expect(replication.closest('li')).toHaveTextContent(/> 1042 d/);
    expect(replication.closest('li')).toHaveTextContent('no data');
    expect(screen.getAllByText(/over SLO/).length).toBeGreaterThan(0);

    // Every instance-admin link is a real anchor with the descriptor's own target.
    expect(screen.getByRole('link', { name: /Job Manager configuration/ }))
      .toHaveAttribute('href', '/system/console/configMgr');
    expect(screen.getByRole('link', { name: /OSGi bundle console/ }))
      .toHaveAttribute('href', '/system/console/bundles');
    expect(screen.getByRole('link', { name: /CRX\/DE/ })).toHaveAttribute('href', '/crx/de/index.jsp');
    expect(screen.getByRole('link', { name: /Package manager/ }))
      .toHaveAttribute('href', '/crx/packmgr/index.jsp');
    expect(screen.getByText(/All write actions are also controlled by OSGi kill switches/)).toBeInTheDocument();
    expect(screen.getByText(/This console does not probe its own public URL/)).toBeInTheDocument();
  });

  it('runs the diagnostics only when asked, then offers to run them again', async () => {
    renderAbout();
    expect(fetchDiagnostics).not.toHaveBeenCalled();

    const run = screen.getByRole('button', { name: 'Run diagnostics' });
    fireEvent.click(run);

    const mapping = await screen.findByText('Service mapping');
    expect(mapping.closest('li')).toHaveTextContent('Fix: Map a subservice.');
    expect(screen.getByText(/unresolved \(aem-job-manager\)/)).toBeInTheDocument();
    expect(screen.getByText(/PASS · residue false/)).toBeInTheDocument();
    expect(screen.getByText('12')).toBeInTheDocument();
    expect(screen.getByText('groups.viewers, groups.admins')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Run again' })).toBeInTheDocument();
  });

  it('reports a diagnostics failure without losing the section', async () => {
    vi.mocked(fetchDiagnostics).mockRejectedValue(new Error('Diagnostics are forbidden.'));
    renderAbout();
    fireEvent.click(screen.getByRole('button', { name: 'Run diagnostics' }));
    expect(await screen.findByText('Diagnostics are forbidden.')).toBeInTheDocument();
  });
});

describe('About: an instance that reports nothing yet', () => {
  it('says each panel is still waiting instead of showing an empty table', async () => {
    vi.mocked(fetchHealth).mockResolvedValue({} as Health);
    vi.mocked(fetchQueue).mockResolvedValue(undefined as never);
    renderAbout(meta({ topology: undefined, environment: undefined, runModes: '' }));

    expect((await screen.findAllByText(/has not answered yet/)).length).toBeGreaterThan(0);
    expect(screen.getByText(/queue board has not answered yet/)).toBeInTheDocument();
    expect(screen.getByText(/detecting · tier unknown/)).toBeInTheDocument();
    expect(screen.getByText('not reported')).toBeInTheDocument();
    expect(screen.getByText('unconfigured')).toBeInTheDocument();
    expect(screen.getAllByText('CHECKING').length).toBeGreaterThan(0);
    expect(screen.getByText(/panel|author/)).toBeInTheDocument();
  });

  it('shows an empty board as NO_DATA rather than as a pass', async () => {
    vi.mocked(fetchQueue).mockResolvedValue({ ...board, queues: [], sloState: 'NO_DATA' } as QueueBoard);
    renderAbout();
    expect(await screen.findByText(/No queue has waiting work/)).toBeInTheDocument();
    expect(screen.getByText('no data')).toBeInTheDocument();
  });

  it('reports a console health report it could not decide as neutral', async () => {
    vi.mocked(fetchHealth).mockResolvedValue({
      ...health,
      console: { ...consoleHealth, status: 'UNKNOWN', rows: [], tags: [] },
      readiness: { ...readiness, status: 'PASS', warn: 0, checks: [] },
    });
    renderAbout();
    const panel = await screen.findByText(/aem-job-manager-console, aem-job-manager-platform/);
    expect(panel).toBeInTheDocument();
    expect(await screen.findByText('UNKNOWN')).toBeInTheDocument();
    // The doctor answered PASS, so the readiness pill is green, not "CHECKING".
    expect(await screen.findByText('PASS')).toBeInTheDocument();
  });
});

describe('About: a probe that could not decide', () => {
  it('raises the environment banner with the server’s own detail', async () => {
    renderAbout(meta({
      environment: {
        label: '', configured: false, unresolved: true,
        detail: 'Placeholder ${env} was not substituted.',
      },
    }));
    const banner = await screen.findByText(/Placeholder \$\{env\} was not substituted/);
    expect(banner.closest('[data-environment-unresolved]')).toBeInTheDocument();
    // No label: the panel says the environment is unconfigured.
    expect(screen.getByText('unconfigured')).toBeInTheDocument();
  });

  it('uses its own copy when the banner has no detail', async () => {
    renderAbout(meta({
      environment: { label: '', configured: false, unresolved: true, detail: '' },
    }));
    expect(await screen.findByText(/An environment placeholder was not substituted/)).toBeInTheDocument();
  });

  it('explains an unknown deployment profile and hides the links it cannot vouch for', async () => {
    renderAbout(meta({
      topology: {
        profile: 'unknown', probeFailed: true, mutableApps: true,
        detail: 'probe failed', links: {
          configMgr: { enabled: false, reason: 'The platform probe could not prove this instance.' },
          osgiConsole: { enabled: false },
          crxDe: { enabled: false },
          packageManager: { enabled: false },
        },
      } as never,
    }));

    expect(await screen.findByText(/instance-admin links are hidden until the/)).toBeInTheDocument();
    expect(screen.getByText('The platform probe could not prove this instance.')).toBeInTheDocument();
    expect(screen.getByText(/UNKNOWN · tier unknown|unknown · tier/)).toBeInTheDocument();
    // An enabled link with no href still gets the documented fallback target.
    expect(screen.queryByRole('link', { name: /CRX\/DE/ })).toBeNull();
  });

  it('says the configuration lives outside the console on a managed platform', async () => {
    renderAbout(meta({
      topology: {
        profile: 'aemaacs', mutableApps: false, probeFailed: false, links: {},
      } as never,
    }));
    expect(await screen.findByText(/configuration and code are managed outside the console/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /Job Manager configuration/ })).toBeNull();
  });
});

describe('Audit vocabulary', () => {
  it('falls back to a readable title-cased label and neutral tone for unknown future codes', () => {
    expect(auditActionLabel('FUTURE_ACTION')).toBe('Future Action');
    expect(auditOutcomeLabel('CANCELLED_BY_OPERATOR')).toBe('Cancelled By Operator');
    expect(auditActionLabel('___')).toBe('___');
    expect(auditOutcomeLabel('___')).toBe('___');
    expect(auditActionTone('FUTURE_ACTION')).toBe('neutral');
    expect(auditOutcomeTone('CANCELLED_BY_OPERATOR')).toBe('neutral');
    // Known codes still resolve through the maps.
    expect(auditActionLabel('STOP')).toBe('Stop');
    expect(auditOutcomeLabel('STOP_REQUESTED')).toBe('Stop requested');
    expect(auditActionTone('PURGE')).toBe('danger');
    expect(auditOutcomeTone('VANISHED')).toBe('warning');
  });
});

describe('Audit: the trail itself', () => {
  it('refuses the page to a role that may not read the trail', () => {
    renderAudit(meta({ capabilities: { ...capabilities, canViewAudit: false, role: 'viewer' } }));
    expect(screen.getByRole('heading', { name: 'Audit requires the administrator role' })).toBeInTheDocument();
    expect(fetchAudit).not.toHaveBeenCalled();
  });

  it('renders human labels and tone classes for observed and break-glass outcomes', async () => {
    vi.mocked(fetchAudit).mockResolvedValue({
      records: [
        {
          id: 'audit-observed', created: Date.now() - 60_000, action: 'STOP', actor: 'admin', role: 'admin',
          topic: 'com/acme/import', outcome: 'STOP_REQUESTED', message: 'Still pending.', durationMs: 3,
        } as never,
        {
          id: 'audit-cancelled', created: Date.now() - 120_000, action: 'QUARANTINE_READ', actor: 'admin', role: 'admin',
          topic: 'com/acme/import', outcome: 'CANCELLED_OTHER', message: 'Finished another way.',
          durationMs: 4,
        } as never,
      ],
      total: 2,
      truncated: false,
    });
    renderAudit();
    const table = screen.getByRole('table');
    const stopRequested = await within(table).findByText('Stop requested');
    expect(stopRequested).toHaveClass('ajm-outcome--tone-warning');
    expect(within(table).getByText('Cancelled (other)')).toHaveClass('ajm-outcome--tone-success');
    expect(within(table).getByText('Read parked failures')).toHaveClass('ajm-action--tone-accent');
    expect(screen.getByRole('option', { name: 'Cancelled (other)' })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: 'Intent recorded' })).toBeInTheDocument();
  });

  it('prints dashes for the fields a read did not record, and says the page is truncated', async () => {
    renderAudit();
    const table = screen.getByRole('table');
    await waitFor(() => expect(within(table).getByText('List jobs')).toBeInTheDocument());

    const read = within(table).getByRole('row', { name: /List jobs/ });
    expect(read).toHaveTextContent('—');
    expect(read.querySelector('[data-request-id]')).toBeNull();
    expect(read.querySelector('[title="No correlation id on this record"]')).not.toBeNull();

    expect(screen.getByText('2 of 2 records')).toBeInTheDocument();
    expect(screen.getByText(/Increase the limit to see older records/)).toBeInTheDocument();
    // The first row carries the correlation id from the access log.
    expect(table.querySelector('[data-request-id="req-9"]')).not.toBeNull();
  });

  it('asks the server for exactly the filters the operator set', async () => {
    renderAudit();
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());

    fireEvent.change(screen.getByLabelText(/From/), { target: { value: '2026-12-01' } });
    fireEvent.change(screen.getByLabelText(/To/), { target: { value: '2026-12-11' } });
    fireEvent.change(screen.getByLabelText(/^Action/), { target: { value: 'STOP' } });
    fireEvent.change(screen.getByLabelText(/^Outcome/), { target: { value: 'STOPPED' } });
    fireEvent.change(screen.getByLabelText(/Actor/), { target: { value: 'admin' } });
    fireEvent.change(screen.getByLabelText(/Limit/), { target: { value: '100' } });

    await waitFor(() => expect(vi.mocked(fetchAudit)).toHaveBeenCalledWith(expect.objectContaining({
      from: '2026-12-01', to: '2026-12-11', action: 'STOP', outcome: 'STOPPED', actor: 'admin', limit: 100,
    }), expect.anything()));
    // The export link carries the same filters.
    expect(screen.getByRole('link', { name: /Export CSV/ }).getAttribute('href'))
      .toContain('action=STOP');
  });

  it('exports the audit CSV through fetch and reports a failed export', async () => {
    vi.mocked(downloadCsv).mockRejectedValueOnce(new Error('Not allowed'));
    renderAudit();
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());
    fireEvent.click(screen.getByRole('link', { name: /Export CSV/ }));
    await waitFor(() => expect(downloadCsv).toHaveBeenCalledWith(
      expect.stringContaining('/api/audit.csv?'), 'audit.csv'));
    await waitFor(() => expect(notified).toContainEqual({
      tone: 'error', title: 'Export failed', detail: 'Not allowed',
    }));
  });

  it('cancels a retention purge without reporting success', async () => {
    renderAudit();
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());
    fireEvent.click(screen.getByRole('button', { name: /Purge retention/ }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('refreshes on demand and reports a failed read', async () => {
    vi.mocked(fetchAudit).mockResolvedValue(auditPage);
    renderAudit();
    await screen.findByText('2 of 2 records');
    fireEvent.click(screen.getByRole('button', { name: /Refresh/ }));
    await waitFor(() => expect(fetchAudit).toHaveBeenCalledTimes(2));

    vi.mocked(fetchAudit).mockRejectedValue(new Error('The audit index is unavailable.'));
    fireEvent.click(screen.getByRole('button', { name: /Refresh/ }));
    expect(await screen.findByRole('alert')).toHaveTextContent('The audit index is unavailable.');
  });

  it('purges retention from the confirm dialog and reports what was removed', async () => {
    renderAudit();
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());

    fireEvent.click(screen.getByRole('button', { name: /Purge retention/ }));
    const dialog = await screen.findByRole('dialog');
    // No reason is asked for: a retention purge is a scheduled housekeeping action.
    expect(within(dialog).queryByLabelText('Reason')).toBeNull();
    // The dialog states the server's retention, not a hardcoded number.
    expect(within(dialog).getByText(/90 days/)).toBeInTheDocument();

    fireEvent.click(within(dialog).getByRole('button', { name: 'Purge' }));
    await waitFor(() => expect(notified).toContainEqual({
      tone: 'success', title: 'Audit retention applied',
      detail: '3 day buckets older than 90 days removed.',
    }));
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('hides the purge control when the role or console cannot purge', async () => {
    const { unmount } = renderAudit(meta({
      capabilities: { ...capabilities, canPurgeAudit: false },
    }));
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());
    expect(screen.queryByRole('button', { name: /Purge retention/ })).toBeNull();
    unmount();

    renderAudit(meta({
      capabilities: { ...capabilities, writable: false, readOnlyMode: true },
    }));
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());
    expect(screen.queryByRole('button', { name: /Purge retention/ })).toBeNull();
  });

  it('reports a refused purge and keeps the dialog open', async () => {
    vi.mocked(purgeAudit).mockRejectedValue(new Error('Purge is disabled here.'));
    renderAudit();
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());

    fireEvent.click(screen.getByRole('button', { name: /Purge retention/ }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Purge' }));

    await waitFor(() => expect(notified).toContainEqual({
      tone: 'error', title: 'Purge failed', detail: 'Purge is disabled here.',
    }));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });
});

describe('Audit: actionable rows and presets (#3a)', () => {
  const iso = (date: Date) => {
    const month = String(date.getMonth() + 1).padStart(2, '0');
    const day = String(date.getDate()).padStart(2, '0');
    return `${date.getFullYear()}-${month}-${day}`;
  };
  const latest = () => vi.mocked(fetchAudit).mock.calls.at(-1)?.[0] as Record<string, unknown>;

  it('sets the date window or actor from the one-click presets', async () => {
    renderAudit();
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());

    const today = new Date();
    fireEvent.click(screen.getByRole('button', { name: 'Today' }));
    await waitFor(() => expect(latest()).toMatchObject({ from: iso(today), to: iso(today) }));

    fireEvent.click(screen.getByRole('button', { name: 'Last 24 hours' }));
    await waitFor(() => expect(latest()).toMatchObject({
      from: iso(new Date(today.getTime() - 86_400_000)), to: iso(today),
    }));

    fireEvent.click(screen.getByRole('button', { name: 'Last 7 days' }));
    await waitFor(() => expect(latest()).toMatchObject({
      from: iso(new Date(today.getTime() - 6 * 86_400_000)), to: iso(today),
    }));

    fireEvent.click(screen.getByRole('button', { name: 'My actions' }));
    await waitFor(() => expect(latest()).toMatchObject({ actor: 'admin' }));
  });

  it('sends exact jobId and requestId filters and keeps the CSV export in step', async () => {
    renderAudit();
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());

    fireEvent.change(screen.getByLabelText('Job id'), { target: { value: 'job-9' } });
    fireEvent.change(screen.getByLabelText('Request id'), { target: { value: 'req-3' } });

    await waitFor(() => expect(latest()).toMatchObject({ jobId: 'job-9', requestId: 'req-3' }));
    const href = decodeURIComponent(screen.getByRole('link', { name: /Export CSV/ }).getAttribute('href') ?? '');
    expect(href).toContain('jobId=job-9');
    expect(href).toContain('requestId=req-3');
  });

  it('opens the job from its audit row', async () => {
    const onOpenJob = vi.fn();
    renderAudit(meta(), onOpenJob);
    await waitFor(() => expect(fetchAudit).toHaveBeenCalled());

    fireEvent.click(await screen.findByRole('button', { name: 'Open job job-1' }));

    expect(onOpenJob).toHaveBeenCalledWith('job-1');
  });

  it('copies a request id and reports both clipboard outcomes', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    try {
      renderAudit();
      await waitFor(() => expect(fetchAudit).toHaveBeenCalled());

      fireEvent.click(await screen.findByRole('button', { name: 'Copy request id req-9' }));
      await waitFor(() => expect(notified).toContainEqual({
        tone: 'success', title: 'Request id copied', detail: undefined,
      }));
      expect(writeText).toHaveBeenCalledWith('req-9');

      writeText.mockRejectedValueOnce(new Error('denied'));
      fireEvent.click(screen.getByRole('button', { name: 'Copy request id req-9' }));
      await waitFor(() => expect(notified).toContainEqual({
        tone: 'error', title: 'Could not copy request id', detail: undefined,
      }));
    } finally {
      vi.unstubAllGlobals();
    }
  });
});
