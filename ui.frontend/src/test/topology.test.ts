import { describe, expect, it } from 'vitest';
import type { Meta } from '../api/types';
import {
  environmentBanner, isMutable, linkEnabled, linkHref, linkReason, profileLabel,
  readinessTone, safeToolHref,
} from '../lib/topology';

function meta(overrides: Partial<Meta> = {}): Meta {
  return {
    title: 'Jobs',
    version: '1.0.0',
    instanceId: 'i',
    generatedAt: '',
    csrfTokenUrl: '',
    user: { id: 'admin', role: 'admin' },
    capabilities: {
      role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true,
      canRequeue: true, canViewAudit: true, readOnlyMode: true, writable: false,
    },
    topics: [], defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
    features: {}, readOnlyMode: true, runModes: 'author',
    ...overrides,
  };
}

const aemaacs = {
  profile: 'aemaacs', tier: 'author', mutableApps: false, selfServiceConfig: false,
  installPermitted: false, packageManager: true, cloud: true, sdk: false, author: true,
  publish: false, probeFailed: false, detail: 'run modes author',
  links: {
    osgiConsole: { enabled: false, reason: 'not available on AEM as a Cloud Service' },
    crxDe: { enabled: false, reason: 'CRX/DE is not available on AEM as a Cloud Service' },
    configMgr: { enabled: false, reason: 'configuration is managed through Cloud Manager' },
  },
};

describe('topology descriptor', () => {
  it('hides every instance-admin link on AEMaaCS instead of rendering a 403', () => {
    const value = meta({ topology: aemaacs });
    expect(linkEnabled(value, 'osgiConsole')).toBe(false);
    expect(linkEnabled(value, 'crxDe')).toBe(false);
    expect(linkEnabled(value, 'configMgr')).toBe(false);
    expect(linkReason(value, 'crxDe')).toContain('not available');
  });

  it('shows the links on a mutable SDK instance', () => {
    const value = meta({
      topology: { ...aemaacs, profile: 'sdk', mutableApps: true, selfServiceConfig: true,
        links: { osgiConsole: { enabled: true, href: '/system/console' } } },
    });
    expect(linkEnabled(value, 'osgiConsole')).toBe(true);
    expect(isMutable(value)).toBe(true);
    expect(profileLabel(value)).toBe('SDK');
  });

  it('treats a missing descriptor as "not supported", never as enabled', () => {
    const value = meta();
    expect(linkEnabled(value, 'osgiConsole')).toBe(false);
    expect(isMutable(value)).toBe(false);
    expect(profileLabel(value)).toBe('detecting');
    expect(linkReason(value, 'osgiConsole')).toBeNull();
  });
});

describe('topology link validation', () => {
  it('rejects unsafe schemes, authority smuggling, backslashes and control characters', () => {
    for (const bad of [
      'javascript:alert(1)', '//evil.example.test/x', '/\\evil.example.test/x',
      '/system\\console', '/system/console\n', 'https://other.example.test/x',
    ]) {
      expect(safeToolHref(bad), bad).toBeNull();
    }
    expect(safeToolHref('/system/console/bundles')).toBe('/system/console/bundles');
  });

  it('falls back when the descriptor href is unsafe', () => {
    const value = meta({
      topology: { ...aemaacs, links: { osgiConsole: { enabled: true, href: 'javascript:alert(1)' } } },
    } as never);
    expect(linkHref(value, 'osgiConsole', '/system/console/bundles')).toBe('/system/console/bundles');
  });
});

describe('environment identity', () => {
  it('raises the banner only for a literal placeholder', () => {
    expect(environmentBanner(meta())).toBeNull();
    expect(environmentBanner(meta({
      environment: { label: '', configured: false, unresolved: false, detail: 'none' },
    }))).toBeNull();
    expect(environmentBanner(meta({
      environment: { label: '$[env:ID]', configured: true, unresolved: true, detail: 'still literal' },
    }))).toBe('still literal');
  });
});

describe('readiness tone', () => {
  it('reports the worst row and never guesses when the report is absent', () => {
    expect(readinessTone(undefined)).toBe('unknown');
    expect(readinessTone({ status: 'PASS', fail: 0, warn: 0, generatedAt: '', checks: [] })).toBe('pass');
    expect(readinessTone({ status: 'WARN', fail: 0, warn: 1, generatedAt: '', checks: [] })).toBe('warn');
    expect(readinessTone({ status: 'FAIL', fail: 1, warn: 0, generatedAt: '', checks: [] })).toBe('fail');
  });
});
