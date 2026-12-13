import { describe, expect, it } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import {
  DEFAULT_TAB,
  defaultRoute,
  normalizeJobId,
  normalizeTab,
  normalizeView,
  parseRoute,
  serializeRoute,
  useRoute,
  type RouteState,
} from '../lib/route';
import { defaultFilters, writeFilters } from '../lib/urlState';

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

  it('keeps filters and the view out of the address bar, which carries the job id', () => {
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
    const params = new URLSearchParams(search);

    // The URL contract as of the storage move: one console-owned parameter, the open job.
    expect(params.get('job')).toBe('2026/10/27/15/18/job_1');
    expect(params.get('mock')).toBe('1');
    ['scope', 'topic', 'state', 'q', 'range', 'sort', 'order', 'view', 'motion']
      .forEach((key) => expect(params.has(key), `${key} must not be in the URL`).toBe(false));

    // Tab still lives in the hash, which is a fragment rather than a query parameter.
    expect(parseRoute(search, '#/audit').tab).toBe('audit');
  });

  it('round-trips filters through storage, not the query string', () => {
    const filters = { ...defaultFilters, scope: 'vendor:acme', states: ['FAILED' as const], q: 'import' };
    writeFilters(filters);

    const parsed = parseRoute('');
    expect(parsed.filters).toEqual(filters);
    expect(parseRoute(serializeRoute(route({ filters }))).filters).toEqual(filters);
  });

  it('lets a legacy link win over stored state, and adopts it', () => {
    writeFilters({ ...defaultFilters, range: '7d' });

    const parsed = parseRoute('?state=FAILED&range=1h');
    expect(parsed.filters.states).toEqual(['FAILED']);
    expect(parsed.filters.range).toBe('1h');
    expect(parsed.filters.q).toBe(defaultFilters.q);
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

  it('stores the view selection without touching the URL', () => {
    const { result } = renderHook(() => useRoute());
    act(() => result.current.setView('needs-triage'));

    expect(window.localStorage.getItem('aem.jobmanager.view')).toContain('needs-triage');
    expect(window.location.search).toBe('');
  });

  it('keeps a parameter the console does not own', () => {
    const search = serializeRoute(route({ jobId: 'job_1' }), '?mock=1&motion=off');
    const params = new URLSearchParams(search);
    expect(params.get('mock')).toBe('1');
    expect(params.get('job')).toBe('job_1');
    // motion is console state now: it lives in storage and is dropped from the URL.
    expect(params.has('motion')).toBe(false);
  });
});
