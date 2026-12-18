import { describe, expect, it, beforeEach } from 'vitest';
import { defaultFilters, rangeStart, readFilters, readTab, writeFilters, writeTab } from '../lib/urlState';

describe('url state', () => {
  beforeEach(() => {
    window.history.replaceState(null, '', '/apps/aem-job-manager/content/dashboard.html');
  });

  it('returns defaults when no parameters are present', () => {
    expect(readFilters()).toEqual(defaultFilters);
  });

  it('defaults to status order so active and queued work come first', () => {
    expect(defaultFilters.sort).toBe('state');
    expect(defaultFilters.order).toBe('asc');
  });

  it('round-trips filters without dropping unrelated parameters', () => {
    window.history.replaceState(null, '', '/apps/aem-job-manager/content/dashboard.html?mock=1');
    const filters = {
      ...defaultFilters,
      scope: 'ootb',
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

  it('remembers the tab in storage, not in the address bar', () => {
    writeTab('audit');
    expect(readTab()).toBe('audit');
    // The trigger page is a top-level tab too: a reload must land on it, not Jobs.
    writeTab('trigger');
    expect(readTab()).toBe('trigger');
    // The URL is untouched: the tab is console state, like the filters.
    expect(window.location.hash).toBe('');
  });

  it('maps time ranges to ISO instants', () => {
    expect(new Date(rangeStart('1h')!).getTime()).toBeLessThan(Date.now());
    expect(rangeStart('all')).toBeUndefined();
  });
});
