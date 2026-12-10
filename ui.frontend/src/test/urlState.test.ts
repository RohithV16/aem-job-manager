import { describe, expect, it, beforeEach } from 'vitest';
import { defaultFilters, rangeStart, readFilters, readTab, writeFilters } from '../lib/urlState';

describe('url state', () => {
  beforeEach(() => {
    window.history.replaceState(null, '', '/apps/aem-job-manager/content/dashboard.html');
  });

  it('returns defaults when no parameters are present', () => {
    expect(readFilters()).toEqual(defaultFilters);
  });

  it('round-trips filters without dropping unrelated parameters', () => {
    window.history.replaceState(null, '', '/apps/aem-job-manager/content/dashboard.html?mock=1');
    const filters = {
      ...defaultFilters,
      scope: 'vendor:acme',
      topics: ['com/acme/a', 'com/acme/b'],
      states: ['FAILED' as const],
      q: 'import',
      range: '7d' as const,
      sort: 'duration',
      order: 'asc' as const,
    };
    writeFilters(filters);
    expect(window.location.search).toContain('mock=1');
    expect(readFilters()).toEqual(filters);
  });

  it('reads the hash tab', () => {
    window.history.replaceState(null, '', '/apps/aem-job-manager/content/dashboard.html#/audit');
    expect(readTab()).toBe('audit');
  });

  it('maps time ranges to ISO instants', () => {
    expect(new Date(rangeStart('1h')!).getTime()).toBeLessThan(Date.now());
    expect(rangeStart('all')).toBeUndefined();
  });
});
