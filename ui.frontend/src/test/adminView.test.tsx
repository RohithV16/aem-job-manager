import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Meta } from '../api/types';
import { AdminView } from '../components/AdminView';

vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock());

import { fetchHealth } from '../api/client';

function meta(over: Partial<Meta> = {}): Meta {
  return {
    title: 'Jobs', version: '1.0.0', instanceId: 'instance-1', generatedAt: '2026-12-11T09:00:00Z',
    csrfTokenUrl: '/libs/granite/csrf/token.json', user: { id: 'admin', role: 'admin' },
    capabilities: {
      role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true,
      canRequeue: true, canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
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

describe('the Admin notifications card (#11a)', () => {
  it('shows transport states, switches, last outcome and per-instance counters without URLs', async () => {
    const relay = {
      enabled: true, slack: true, teams: false, email: false, emailDefault: true,
      notifyFailures: true, notifyOperations: false, notifySuccesses: true,
      successCron: '0 8 * * *', successCronValid: false,
      posted: 4, refused: 1, failed: 2, sentSlack: 3, sentTeams: 0, sentEmail: 0,
      queued: 0, cap: 30, remaining: 7, failureRemaining: 12,
      lastOutcome: 'QUEUED', lastErrorAt: 1_700_000_000_000,
      // Never part of the wire contract: even if a server leaked it the card must not echo it.
      slackWebhookUrl: 'https://hooks.secret.invalid/TOKEN',
    };
    renderAdmin(meta({ relay: relay as never }));

    const card = await screen.findByRole('region', { name: 'Notifications' });
    expect(await screen.findByText('QUEUED')).toBeInTheDocument();
    expect(card).toHaveTextContent('Slack');
    expect(card).toHaveTextContent('configured');
    expect(card).toHaveTextContent('Failure alerts');
    expect(card).toHaveTextContent('on · 0 8 * * * (cron invalid)');
    expect(card).toHaveTextContent('4 / 1 / 2');
    expect(card).toHaveTextContent('3 / 0 / 0');
    expect(card).toHaveTextContent('7 of 30 · failures 12 · queued 0');
    expect(card).toHaveTextContent(/Counts are per instance since it started/);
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
  });

  it('degrades honestly when the instance does not report relay status', async () => {
    renderAdmin(meta());
    const card = await screen.findByRole('region', { name: 'Notifications' });
    expect(card).toHaveTextContent('Notification status was not reported by this instance.');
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
