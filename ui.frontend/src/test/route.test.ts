import { describe, expect, it } from 'vitest';
import {
  DEFAULT_TAB,
  defaultRoute,
  normalizeJobId,
  normalizeTab,
  normalizeView,
  parseRoute,
  serializeRoute,
  type RouteState,
} from '../lib/route';
import { defaultFilters } from '../lib/urlState';

/**
 * F3.1 (L6): the pure half of the route contract. The comment in `lib/route.ts` claimed this file
 * existed; it now does. Unknown input must fall back, never throw, and a parsed route must survive
 * a round-trip through `serializeRoute`.
 */
describe('route contract', () => {
  const route = (patch: Partial<RouteState> = {}): RouteState => ({
    ...defaultRoute,
    filters: { ...defaultFilters },
    ...patch,
  });

  it('parses an empty address into the default route', () => {
    expect(parseRoute('')).toEqual(defaultRoute);
  });

  it('round-trips a full route through serialise and parse', () => {
    const full = route({
      tab: 'audit',
      jobId: '2026/10/27/15/18/job_1',
      view: 'triage',
      filters: {
        ...defaultFilters,
        scope: 'vendor:acme',
        topics: ['com/acme/a'],
        states: ['FAILED'],
        q: 'import',
        range: '7d',
        sort: 'duration',
        order: 'asc',
      },
    });

    const search = serializeRoute(full, '?mock=1');
    expect(search).toContain('mock=1');

    const parsed = parseRoute(search, '#/audit');
    expect(parsed.tab).toBe('audit');
    expect(parsed.jobId).toBe('2026/10/27/15/18/job_1');
    expect(parsed.view).toBe('triage');
    expect(parsed.filters).toEqual(full.filters);
  });

  it('normalises ?job= and drops it when it is empty or absurd', () => {
    expect(parseRoute('?job=%20%20').jobId).toBeNull();
    expect(parseRoute('?job=').jobId).toBeNull();
    expect(parseRoute(`?job=${'x'.repeat(201)}`).jobId).toBeNull();
    expect(normalizeJobId('  job_1  ')).toBe('job_1');
    // A control character is refused rather than silently echoed into the address bar.
    expect(normalizeJobId('job\u0000_1')).toBeNull();
  });

  it('falls back instead of throwing for unknown tab, view and filters', () => {
    const parsed = parseRoute('?range=decade&view=NOT%20A%20VIEW#/not-a-tab');
    expect(parsed.tab).toBe(DEFAULT_TAB);
    expect(parsed.view).toBeNull();
    // An unreadable range falls back to the default window; scope is a free string validated by
    // the server, so it is carried through as typed.
    expect(parsed.filters.range).toBe(defaultFilters.range);
    expect(normalizeTab('nope')).toBe(DEFAULT_TAB);
    expect(normalizeView('has spaces')).toBeNull();
    expect(normalizeView('triage')).toBe('triage');
  });

  it('omits default filters from the address bar', () => {
    expect(serializeRoute(route())).toBe('');
    expect(serializeRoute(route({ tab: 'jobs' }))).toBe('');
  });

  it('keeps a parameter the console does not own', () => {
    const search = serializeRoute(route({ jobId: 'job_1' }), '?motion=off');
    const params = new URLSearchParams(search);
    expect(params.get('motion')).toBe('off');
    expect(params.get('job')).toBe('job_1');
  });
});
