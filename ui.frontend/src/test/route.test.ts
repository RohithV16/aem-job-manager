import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import {
  DEFAULT_TAB,
  adoptStoredState,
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
import { defaultFilters, readTab, writeFilters, writeTab } from '../lib/urlState';

/**
 * F3.1 (L6): the pure half of the route contract.
 *
 * A URL is a link to **one job** — `?job=<encoded id>` — and nothing else. Filters, the selected view
 * and the tab's contents are console state (storage + React state); only the job id and the tab
 * hash describe a place somebody else can be sent to. That is the contract these tests pin down:
 * serialising a route must never leak a filter, and parsing a URL must never let one win.
 *
 * Unknown input must fall back, never throw, and a parsed route must survive a round-trip through
 * `serializeRoute`.
 */
describe('route contract', () => {
  const route = (patch: Partial<RouteState> = {}): RouteState => ({
    ...defaultRoute,
    filters: { ...defaultFilters },
    ...patch,
  });

  beforeEach(() => {
    window.localStorage.clear();
    window.history.replaceState(null, '', '/content/aem-job-manager/dashboard.html');
  });

  it('parses an empty address into the default route', () => {
    expect(parseRoute('')).toEqual(defaultRoute);
  });

  it('forces the jobs tab whenever a job id is in the address bar', () => {
    writeTab('audit');
    expect(parseRoute('?job=job-1').tab).toBe(DEFAULT_TAB);
    expect(parseRoute('?job=job-1', { fromHistory: true, tab: 'audit' }).tab).toBe(DEFAULT_TAB);

    const { result } = renderHook(() => useRoute());
    expect(result.current.route.tab).toBe('audit');
    window.history.pushState(null, '', '/content/aem-job-manager/dashboard.html?job=job-1');
    act(() => { window.dispatchEvent(new PopStateEvent('popstate')); });
    expect(result.current.route.tab).toBe(DEFAULT_TAB);
    expect(result.current.route.jobId).toBe('job-1');
  });

  it('migrates a legacy #/jobs fragment over a stored non-jobs tab', () => {
    writeTab('audit');
    window.history.replaceState(null, '', '/content/aem-job-manager/dashboard.html#/jobs');

    expect(adoptStoredState().tab).toBe(DEFAULT_TAB);
    expect(readTab()).toBe(DEFAULT_TAB);
  });

  it('still returns jobs for a legacy #/jobs fragment when storage refuses writes', () => {
    writeTab('audit');
    const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('quota exceeded');
    });
    try {
      window.history.replaceState(null, '', '/content/aem-job-manager/dashboard.html#/jobs');
      expect(adoptStoredState().tab).toBe(DEFAULT_TAB);
    } finally {
      setItem.mockRestore();
    }
  });

  it('writes the filters and the view into the address bar, which still carries the job id', () => {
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

    // The job id is the whole query string, plus whatever the page already carried.
    expect(params.get('job')).toBe('2026/10/27/15/18/job_1');
    expect(params.get('mock')).toBe('1');
    // Console state stays out of the address bar: a link names a job, not somebody's filters.
    ['scope', 'topic', 'state', 'q', 'range', 'sort', 'order', 'view'].forEach((key) => {
      expect(params.has(key)).toBe(false);
    });
    // Motion is not console state at all; a link written under the old contract loses it.
    expect(params.has('motion')).toBe(false);

    // An open job is a place of its own: even a caller-supplied non-jobs tab is overridden so a
    // ?job= link never renders Audit/About/Admin instead of the job.
    expect(parseRoute(search, { tab: 'audit' }).tab).toBe('jobs');
    // With no job open, the tab is remembered in storage, which is where a reload reads it from.
    writeTab('about');
    expect(parseRoute('').tab).toBe('about');
  });

  it('never puts filters in the address bar', () => {
    const filters = { ...defaultFilters, states: ['FAILED' as const], range: '6h' as const, q: 'orders' };

    // Filters alone produce no query string at all.
    expect(serializeRoute(route({ filters }))).toBe('');
    // With a job open, the job is the only parameter — the filters are still not there.
    expect(serializeRoute(route({ filters, jobId: 'job_1' }))).toBe('?job=job_1');
  });

  it('ignores legacy filter parameters in a link and uses the console state', () => {
    writeFilters({ ...defaultFilters, q: 'stored', states: ['FAILED'], range: '1h' });

    const parsed = parseRoute('?q=fresh&state=SUCCEEDED');

    // The URL is not a filter channel any more: what is on the operator's screen is what loads.
    expect(parsed.filters.q).toBe('stored');
    expect(parsed.filters.states).toEqual(['FAILED']);
    expect(parsed.filters.range).toBe('1h');
  });

  it('keeps the view out of the address bar and remembers it for the next visit', () => {
    const { result } = renderHook(() => useRoute());

    act(() => result.current.applyView({ ...defaultFilters, states: ['FAILED'] }, 'needs-triage'));

    expect(new URLSearchParams(window.location.search).has('view')).toBe(false);
    expect(window.localStorage.getItem('aem.jobmanager.view')).toContain('needs-triage');
    expect(result.current.route.view).toBe('needs-triage');
    expect(result.current.route.filters.states).toEqual(['FAILED']);
  });

  it('falls back to stored filters for a bare URL, and for a job link', () => {
    writeFilters({ ...defaultFilters, q: 'import', states: ['FAILED'] });

    // Storage is the source, whatever else the address bar carries.
    expect(parseRoute('').filters.q).toBe('import');
    expect(parseRoute('?job=job-1').filters.q).toBe('import');
    expect(parseRoute('?mock=1').filters.q).toBe('import');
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

  it('remembers a view selection without putting it in the address bar', () => {
    const { result } = renderHook(() => useRoute());
    act(() => result.current.setView('needs-triage'));

    expect(window.localStorage.getItem('aem.jobmanager.view')).toContain('needs-triage');
    expect(new URLSearchParams(window.location.search).has('view')).toBe(false);
  });

  it('keeps a parameter the console does not own', () => {
    const search = serializeRoute(route({ jobId: 'job_1' }), '?mock=1&motion=off');
    const params = new URLSearchParams(search);
    expect(params.get('mock')).toBe('1');
    expect(params.get('job')).toBe('job_1');
    // motion is not console state any more: it follows the OS and is dropped from the URL.
    expect(params.has('motion')).toBe(false);
  });
});

/**
 * A real Sling job id is a date path — `2026/12/13/13-01-34_153` — so it has to cross the address
 * bar as one readable parameter value: slashes stay raw, query delimiters stay percent-encoded and
 * the id is decoded exactly once when read. Anything else and a reload or a pasted link lands on a
 * different id, or on no job at all.
 */
describe('the open job in the address bar', () => {
  const SLASH_ID = '2026/12/13/13-01-34_153';
  const READABLE = '?job=2026/12/13/13-01-34_153';

  const base = (patch: Partial<RouteState> = {}): RouteState => ({
    ...defaultRoute,
    filters: { ...defaultFilters },
    ...patch,
  });

  beforeEach(() => {
    window.localStorage.clear();
    window.history.replaceState(null, '', '/content/aem-job-manager/dashboard.html');
  });

  it('keeps a slash id readable while encoding query delimiters', () => {
    expect(encodeJobId(SLASH_ID)).toBe('2026/12/13/13-01-34_153');
    expect(serializeRoute(base({ jobId: SLASH_ID }))).toBe(READABLE);
    // Delimiters and spaces would end or split the query value, so they stay encoded.
    expect(encodeJobId('job id/with slash&x=1#frag+tail')).toBe('job%20id/with%20slash%26x%3D1%23frag%2Btail');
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

  it('writes the readable id with the router and resolves it again after a reload', () => {
    const { result, unmount } = renderHook(() => useRoute());
    act(() => result.current.openJob(SLASH_ID));

    expect(window.location.search).toBe(READABLE);
    expect(result.current.route.jobId).toBe(SLASH_ID);
    unmount();

    // The reload: a fresh controller reading the address bar that was just written.
    const reloaded = renderHook(() => useRoute());
    expect(reloaded.result.current.route.jobId).toBe(SLASH_ID);
    expect(window.location.search).toBe(READABLE);
  });

  it('rewrites a percent-encoded link to the readable slashes', () => {
    window.history.replaceState(null, '', `/content/aem-job-manager/dashboard.html?job=${encodeURIComponent(SLASH_ID)}`);

    const { result } = renderHook(() => useRoute());

    // Both forms resolve; the address bar is normalised to the readable form a reload keeps.
    expect(result.current.route.jobId).toBe(SLASH_ID);
    expect(window.location.search).toBe(READABLE);
    expect(parseRoute(window.location.search).jobId).toBe(SLASH_ID);
  });

  it('leaves a readable slash link untouched', () => {
    window.history.replaceState(null, '', `/content/aem-job-manager/dashboard.html${READABLE}`);

    const { result } = renderHook(() => useRoute());

    expect(result.current.route.jobId).toBe(SLASH_ID);
    expect(window.location.search).toBe(READABLE);
  });
});

/**
 * The three address-bar defects a senior review found in the route controller: a view id that
 * outlived the filters it named, a Back to an empty entry that showed the stored filters instead of
 * the default ones, and a job-to-job hop that made "Back to jobs" land on the previous job.
 */
describe('the route keeps the address bar honest', () => {
  beforeEach(() => {
    window.localStorage.clear();
    window.history.replaceState(null, '', '/content/aem-job-manager/dashboard.html');
  });

  it('drops the active view when the filters change, in storage', () => {
    const { result } = renderHook(() => useRoute());
    act(() => result.current.applyView({ ...defaultFilters, states: ['FAILED'] }, 'needs-triage'));

    expect(window.localStorage.getItem('aem.jobmanager.view')).toContain('needs-triage');

    act(() => result.current.setFilters({ ...defaultFilters, q: 'import' }));

    // The view named the preset the old filters came from; the new filters are not that preset.
    expect(result.current.route.view).toBeNull();
    expect(window.localStorage.getItem('aem.jobmanager.view')).not.toContain('needs-triage');
    // And no filter ever reached the address bar.
    expect(window.location.search).toBe('');
  });

  it('keeps the console state across a history step and follows the job id', () => {
    writeFilters({ ...defaultFilters, q: 'kept', states: ['FAILED'] });
    const { result } = renderHook(() => useRoute());

    // First load: the stored state is the documented source.
    expect(result.current.route.filters.q).toBe('kept');

    window.history.replaceState(null, '', '/content/aem-job-manager/dashboard.html');
    act(() => { window.dispatchEvent(new PopStateEvent('popstate')); });

    // A history step moves between places. The filters were never in the history to step through,
    // so they stay exactly as they are on screen instead of being reset or re-read from storage.
    expect(result.current.route.filters.q).toBe('kept');
    expect(result.current.route.filters.states).toEqual(['FAILED']);
    expect(result.current.route.jobId).toBeNull();
  });

  it('returns to the jobs route from a job reached through another job', () => {
    const back = vi.spyOn(window.history, 'back');
    const { result } = renderHook(() => useRoute());

    act(() => result.current.openJob('job-a'));
    act(() => result.current.openJob('job-b'));
    act(() => result.current.closeJob());

    // `history.back()` would land on job A: the lineage hop pushed two entries.
    expect(back).not.toHaveBeenCalled();
    expect(result.current.route.jobId).toBeNull();
    expect(window.location.search).not.toContain('job=');
    back.mockRestore();
  });

  it('seeds state from the legacy-link migration instead of discarding its result', () => {
    window.history.replaceState(null, '', '/content/aem-job-manager/dashboard.html?state=FAILED&range=7d#/audit');

    const { result } = renderHook(() => useRoute());

    expect(result.current.route.tab).toBe('audit');
    expect(result.current.route.filters.states).toEqual(['FAILED']);
    expect(result.current.route.filters.range).toBe('7d');
    expect(window.location.search).toBe('');
    expect(window.location.hash).toBe('');
  });

  it('honours a hand-edited #/tab fragment and strips it', () => {
    const { result } = renderHook(() => useRoute());
    window.history.replaceState(null, '', '/content/aem-job-manager/dashboard.html#/about');
    act(() => { window.dispatchEvent(new HashChangeEvent('hashchange')); });

    expect(result.current.route.tab).toBe('about');
    expect(window.location.hash).toBe('');
  });
});
