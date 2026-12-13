import { beforeEach, describe, expect, it } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import {
  DEFAULT_TAB,
  defaultRoute,
  encodeJobId,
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

/**
 * A real Sling job id is a date path — `2026/12/13/13-01-34_153` — so it has to cross the address
 * bar as one opaque value: percent-encoded when written, decoded exactly once when read. Anything
 * else and a reload or a pasted link lands on a different id, or on no job at all.
 */
describe('the open job in the address bar', () => {
  const SLASH_ID = '2026/12/13/13-01-34_153';
  const ENCODED = '?job=2026%2F12%2F13%2F13-01-34_153';

  const base = (patch: Partial<RouteState> = {}): RouteState => ({
    ...defaultRoute,
    filters: { ...defaultFilters },
    ...patch,
  });

  beforeEach(() => {
    window.localStorage.clear();
    window.history.replaceState(null, '', '/content/aem-job-manager/dashboard.html');
  });

  it('percent-encodes a job id that carries slashes', () => {
    expect(encodeJobId(SLASH_ID)).toBe('2026%2F12%2F13%2F13-01-34_153');
    // Written by hand, not by `URLSearchParams`: a raw slash would end the value for every
    // consumer that splits the query string itself, and `?job=2026/12/13/…` is not a link.
    expect(serializeRoute(base({ jobId: SLASH_ID }))).toBe(ENCODED);
  });

  it('round-trips a slash id through the address bar', () => {
    const search = serializeRoute(base({ jobId: SLASH_ID }));
    expect(parseRoute(search).jobId).toBe(SLASH_ID);
    // Idempotent: re-writing what was parsed produces the same address, so a reload cannot drift.
    expect(serializeRoute(parseRoute(search))).toBe(search);
  });

  it('decodes the job id exactly once', () => {
    // A double-encoded link names an id that does not exist. Decoding it a second time here would
    // quietly make it resolve to a real job, which is worse than showing it as unresolvable.
    const twice = `?job=${encodeURIComponent(encodeURIComponent(SLASH_ID))}`;
    expect(parseRoute(twice).jobId).toBe(encodeURIComponent(SLASH_ID));
    expect(parseRoute(twice).jobId).not.toBe(SLASH_ID);
  });

  it('keeps a space and a plus apart, so a copied link is not read as another id', () => {
    const spaced = 'import job_1';
    expect(serializeRoute(base({ jobId: spaced }))).toBe('?job=import%20job_1');
    expect(parseRoute('?job=import%20job_1').jobId).toBe(spaced);
    // The form encoding's `+` still reads as a space (a link written by the old writer), which is
    // exactly why the console never writes one.
    expect(parseRoute('?job=import+job_1').jobId).toBe(spaced);
  });

  it('writes the encoded id with the router and resolves it again after a reload', () => {
    const { result, unmount } = renderHook(() => useRoute());
    act(() => result.current.openJob(SLASH_ID));

    expect(window.location.search).toBe(ENCODED);
    expect(result.current.route.jobId).toBe(SLASH_ID);
    unmount();

    // The reload: a fresh controller reading the address bar that was just written.
    const reloaded = renderHook(() => useRoute());
    expect(reloaded.result.current.route.jobId).toBe(SLASH_ID);
    expect(window.location.search).toBe(ENCODED);
  });

  it('rewrites a link that spelled the id raw, so the address bar holds one form', () => {
    window.history.replaceState(null, '', `/content/aem-job-manager/dashboard.html?job=${SLASH_ID}`);

    const { result } = renderHook(() => useRoute());

    // The job resolves either way; the point is that the address bar is rewritten to the form that
    // survives a copy, so the next reload asks for the same thing this load did.
    expect(result.current.route.jobId).toBe(SLASH_ID);
    expect(window.location.search).toBe(ENCODED);
    expect(parseRoute(window.location.search).jobId).toBe(SLASH_ID);
  });
});

