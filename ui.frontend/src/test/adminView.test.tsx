import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Meta } from '../api/types';
import { AdminView } from '../components/AdminView';

vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock());

import { downloadCsv, fetchHealth } from '../api/client';
import { clearToasts, getToasts } from '../lib/toastStore';

function meta(over: Partial<Meta> = {}): Meta {
  return {
    title: 'Jobs', version: '1.0.0', instanceId: 'instance-1', generatedAt: '2026-12-11T09:00:00Z',
    csrfTokenUrl: '/libs/granite/csrf/token.json', user: { id: 'admin', role: 'admin' },
    capabilities: {
      role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true,
      canRequeue: true, canViewAudit: true, readOnlyMode: false, writable: true,
    },
    topics: [],
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
    features: {},
    readOnlyMode: false,
    runModes: 'author',
    ...over,
  };
}

const health = {
  status: 'UP', version: '1.0.0', instanceId: 'instance-1', jobManagerAvailable: true, uptimeMs: 1_000,
};

let client: QueryClient;

beforeEach(() => {
  client = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: Infinity } },
  });
  vi.resetAllMocks();
  clearToasts();
  vi.mocked(fetchHealth).mockResolvedValue(health as never);
});

afterEach(() => {
  cleanup();
  client.clear();
});

function renderAdmin(metaProp: Meta) {
  return render(
    <QueryClientProvider client={client}>
      <AdminView meta={metaProp} />
    </QueryClientProvider>,
  );
}

describe('the Admin notifications card', () => {
  it('shows transport states, switches, last outcome and per-instance counters without URLs', async () => {
    const relay = {
      enabled: true, slack: true, teams: false, email: false, emailDefault: true,
      notifyFailures: true, notifyOperations: false, notifySuccesses: true,
      successCron: '0 8 * * *', successCronValid: false,
      posted: 4, refused: 1, failed: 2, sentSlack: 3, sentTeams: 0, sentEmail: 0,
      queued: 0, cap: 30, remaining: 7, failureRemaining: 12,
      lastOutcome: 'QUEUED', lastError: 'SMTP 421 temporary failure', lastErrorAt: 1_700_000_000_000,
      // Never part of the wire contract: even if a server leaked it the card must not echo it.
      slackWebhookUrl: 'https://hooks.secret.invalid/TOKEN',
    };
    renderAdmin(meta({ relay: relay as never }));

    const card = await screen.findByRole('region', { name: 'Notifications' });
    expect(await screen.findByText('QUEUED')).toBeInTheDocument();
    expect(card).toHaveTextContent('Slack');
    expect(card).toHaveTextContent('configured');
    expect(card).toHaveTextContent('Failure alerts');
    expect(card).toHaveTextContent('on (0 8 * * *, cron invalid)');
    expect(card).toHaveTextContent('4 / 1 / 2');
    expect(card).toHaveTextContent('3 / 0 / 0');
    expect(card).toHaveTextContent('7 of 30 · failures 12 · queued 0');
    expect(card).toHaveTextContent('SMTP 421 temporary failure');
    expect(within(card).getByText('Last error')).toBeInTheDocument();
    expect(within(card).getByText('Last error at')).toBeInTheDocument();
    expect(card).toHaveTextContent(/Counts reset when the instance restarts/);
    expect(card.textContent).not.toContain('hooks.secret.invalid');
    expect(card.textContent).not.toContain('https://');
  });

  it('shows the minimal state when only the base relay flags are reported', async () => {
    renderAdmin(meta({
      relay: { enabled: false, slack: false, teams: true, email: true, notifyFailures: undefined },
    }));
    const card = await screen.findByRole('region', { name: 'Notifications' });
    expect(card).toHaveTextContent('off');
    expect(card).toHaveTextContent('Teams');
    expect(card).toHaveTextContent('configured');
    // No counters reported: none of the optional rows are invented.
    expect(card).not.toHaveTextContent('Posted / refused / failed');
    expect(within(card).queryByText('Last error')).toBeNull();
  });

  it('shows bare on when the success digest has no cron details', async () => {
    renderAdmin(meta({
      relay: {
        enabled: true, slack: false, teams: false, email: false,
        notifySuccesses: true,
      },
    }));
    const card = await screen.findByRole('region', { name: 'Notifications' });
    const term = within(card).getByText('Success digest');
    expect(term.nextElementSibling).toHaveTextContent(/^on$/);
  });

  it('degrades honestly when the instance does not report relay status', async () => {
    renderAdmin(meta());
    const card = await screen.findByRole('region', { name: 'Notifications' });
    expect(card).toHaveTextContent('Notification status was not reported by this instance.');
  });
});

describe('the access attestation export', () => {
  it('downloads the attestation CSV for an administrator and confirms it', async () => {
    renderAdmin(meta());

    fireEvent.click(await screen.findByRole('button', { name: /Export access attestation CSV/ }));

    await waitFor(() => expect(downloadCsv).toHaveBeenCalledWith(
      '/apps/x/jcr:content/api/attestation.csv', 'access-attestation.csv'));
    expect(getToasts().some((toast) => toast.title === 'Access attestation exported')).toBe(true);
  });

  it('reports a failed attestation export', async () => {
    vi.mocked(downloadCsv).mockRejectedValueOnce(new Error('Not allowed'));
    renderAdmin(meta());

    fireEvent.click(await screen.findByRole('button', { name: /Export access attestation CSV/ }));

    await waitFor(() => expect(getToasts().some(
      (toast) => toast.title === 'Access attestation export failed' && toast.detail === 'Not allowed',
    )).toBe(true));
  });

  it('is absent for a non-administrator', async () => {
    renderAdmin(meta({ capabilities: { ...meta().capabilities, role: 'operator' } }));

    await screen.findByRole('region', { name: 'Notifications' });
    expect(screen.queryByRole('button', { name: /Export access attestation CSV/ })).toBeNull();
  });
});

describe('admin tool link safety', () => {
  it('only renders safe same-origin links', async () => {
    renderAdmin(meta({
      topology: {
        profile: 'author', tier: 'author', mutableApps: false, selfServiceConfig: false,
        installPermitted: false, packageManager: false, cloud: false, sdk: true, author: true,
        publish: false, probeFailed: false, detail: '',
        links: {
          configMgr: { enabled: true, href: 'https://author.example.test/system/console' },
          osgiConsole: { enabled: true, href: 'javascript:alert(1)' },
          crxDe: { enabled: true, href: '/\\evil.example.test/crx' },
          packageManager: { enabled: true, href: '/crx/packmgr/index.jsp' },
        },
      } as never,
    }));
    expect((await screen.findAllByText(/not available on this instance/)).length)
      .toBeGreaterThanOrEqual(1);
    expect(screen.queryByRole('link', { name: /Configuration Manager/ })).toBeNull();
    expect(screen.queryByRole('link', { name: /OSGi Console/ })).toBeNull();
    expect(screen.queryByRole('link', { name: /CRX DE/ })).toBeNull();
    expect(screen.getByRole('link', { name: /Package Manager/ }))
      .toHaveAttribute('href', '/crx/packmgr/index.jsp');
  });
});

describe('the Admin diagnostics fallbacks', () => {
  it('retries the health probe from the error banner and names an unknown tool key', async () => {
    vi.mocked(fetchHealth)
      .mockRejectedValueOnce(new Error('probe down'))
      .mockResolvedValueOnce(health as never);
    renderAdmin(meta({
      topology: {
        profile: 'author', tier: 'author', mutableApps: false, selfServiceConfig: false,
        installPermitted: false, packageManager: false, cloud: false, sdk: true, author: true,
        publish: false, probeFailed: false, detail: '',
        links: { mysteryTool: { enabled: true, href: '/tools/mystery' } } as never,
      } as never,
    }));

    expect(await screen.findByText(/probe down/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Retry/ }));
    await waitFor(() => expect(vi.mocked(fetchHealth).mock.calls.length).toBeGreaterThan(1));

    // An unknown tool key keeps its server spelling and a neutral purpose line.
    expect(screen.getByText('mysteryTool')).toBeInTheDocument();
    expect(screen.getAllByText('reported by this instance').length).toBeGreaterThan(0);
  });
});

describe('Admin instance and access characterization', () => {
  it('renders publish/cloud tier, elevation, topic list, and elevated writes', async () => {
    vi.mocked(fetchHealth).mockResolvedValue({
      ...health,
      readiness: { status: 'WARN', warn: 1, fail: 2, checks: [] },
    } as never);
    renderAdmin(meta({
      runModes: 'author, publish',
      environment: { configured: true, unresolved: false, label: 'Production', detail: '' },
      topology: {
        profile: 'aemaacs', tier: 'publish', publish: true, author: false,
        cloud: true, sdk: false, mutableApps: true, selfServiceConfig: true,
        installPermitted: true, packageManager: true, probeFailed: false, detail: '',
        links: {},
      } as never,
      capabilities: {
        ...meta().capabilities,
        writable: true,
        readOnlyMode: true,
        topicPrefixes: ['com/acme/a', 'com/acme/b'],
      },
      elevation: { maxMinutes: 30, active: true, expiresAt: '2026-12-11T10:30:00Z' },
      relay: {
        enabled: true,
        slack: false,
        teams: false,
        email: false,
        notifyFailures: true,
        notifyOperations: false,
        notifySuccesses: true,
        successCron: '0 8 * * *',
        successCronValid: false,
      },
    }));

    expect(await screen.findByText(/publish tier/)).toBeInTheDocument();
    expect(screen.getByText(/Cloud/)).toBeInTheDocument();
    expect(screen.getByText(/publish\s*·?\s*read-only/i)).toBeInTheDocument();
    expect(screen.getByText('Production')).toBeInTheDocument();
    expect(screen.getByText('on (elevated)')).toBeInTheDocument();
    expect(screen.getByText('com/acme/a · com/acme/b')).toBeInTheDocument();
    expect(screen.getByText(/Elevation is available for up to 30 minutes/)).toBeInTheDocument();
    expect(screen.getByText(/your grant is active until/)).toBeInTheDocument();
    expect(screen.getAllByText('on').length).toBeGreaterThan(0);
    expect(screen.getAllByText('off').length).toBeGreaterThan(0);
    expect(screen.getByText('on (0 8 * * *, cron invalid)')).toBeInTheDocument();
    expect(await screen.findByText(/WARN/)).toBeInTheDocument();
    expect(screen.getByText(/2 failing/)).toBeInTheDocument();
    expect(screen.getByText(/1 warning/)).toBeInTheDocument();
  });

  it('characterizes SDK/author, empty and unrestricted scopes, elevation text, and alert fallbacks', async () => {
    vi.mocked(fetchHealth).mockResolvedValue({
      ...health,
      readiness: { status: 'PASS', warn: 0, fail: 0, checks: [] },
    } as never);
    const { rerender } = renderAdmin(meta({
      topology: {
        profile: 'author', tier: 'author', publish: false, author: true,
        cloud: false, sdk: true, mutableApps: true, selfServiceConfig: true,
        installPermitted: true, packageManager: true, probeFailed: false, detail: '',
        links: {},
      } as never,
      capabilities: {
        ...meta().capabilities,
        writable: false,
        readOnlyMode: true,
        topicPrefixes: [],
      },
      elevation: { maxMinutes: 0, active: false },
      relay: {
        enabled: false,
        slack: false,
        teams: false,
        email: false,
        notifyFailures: undefined,
        notifyOperations: undefined,
        notifySuccesses: undefined,
      },
    }));

    expect(await screen.findByText(/author tier/)).toBeInTheDocument();
    expect(screen.getByText(/SDK/)).toBeInTheDocument();
    expect(screen.getByText('off (read-only mode)')).toBeInTheDocument();
    expect(screen.getByText('none — no topic is in scope')).toBeInTheDocument();
    expect(screen.getByText(/Elevation is available.*no grant right now/)).toBeInTheDocument();
    expect(screen.getAllByText('—').length).toBeGreaterThan(0);
    expect(await screen.findByText(/PASS/)).toBeInTheDocument();

    rerender(
      <QueryClientProvider client={client}>
        <AdminView meta={meta({
          topology: {
            profile: 'standalone', tier: 'author', publish: false, author: false,
            cloud: false, sdk: false, mutableApps: false, selfServiceConfig: false,
            installPermitted: false, packageManager: false, probeFailed: false, detail: '',
            links: {},
          } as never,
          capabilities: {
            ...meta().capabilities,
            writable: false,
            readOnlyMode: false,
            topicPrefixes: null,
          },
          elevation: { maxMinutes: 0, active: false, expiresAt: null },
          relay: { enabled: true, slack: false, teams: false, email: false, notifySuccesses: false, successCron: '' },
        })} />
      </QueryClientProvider>,
    );
    expect(screen.getByText('all topics')).toBeInTheDocument();
    expect(screen.getByText('off (no write capability)')).toBeInTheDocument();
    expect(screen.getByText(/Elevation is available.*no grant right now/)).toBeInTheDocument();
    expect(screen.getByText('off')).toBeInTheDocument();
  });
});
