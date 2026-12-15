import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { adoptStoredState, parseRoute, serializeRoute } from '../lib/route';
import { coerceFilters, defaultFilters, readFilters, readTab, writeFilters, type Filters } from '../lib/urlState';
import { FILTERS_KEY, STORAGE_VERSION, removeStored } from '../lib/storage';

/**
 * Console state: the address bar first, `localStorage` second.
 *
 * G6.1 moved the filters into the URL so a view is a link an operator can paste during an incident.
 * These are the guarantees that move has to hold: a first visit is pristine, a returning visit lands
 * where it left off, a link (old or new) keeps its filters in the address bar instead of having them
 * moved into this browser, and broken or absent storage never stops the console from loading.
 */
describe('console state: the job id is the only query parameter', () => {
  beforeEach(() => {
    window.localStorage.clear();
    window.history.replaceState(null, '', '/apps/aem-job-manager/content/dashboard.html');
  });

  afterEach(() => {
    vi.restoreAllMocks();
    window.localStorage.clear();
  });

  const filtersWith = (patch: Partial<Filters>): Filters => ({ ...defaultFilters, ...patch });

  it('opens pristine on a first visit', () => {
    const route = parseRoute('');
    expect(route.filters).toEqual(defaultFilters);
    // The specific thing an operator must not be surprised by: no state filter is pre-selected.
    expect(route.filters.states).toEqual([]);
    expect(route.jobId).toBeNull();
  });

  it('lands a returning visit where it left off', () => {
    const stored = filtersWith({ states: ['FAILED'], range: '7d', q: 'import', sort: 'duration' });
    writeFilters(stored);

    expect(readFilters()).toEqual(stored);
    // A bare address bar (or one that only names a job) still resolves the stored filters.
    expect(parseRoute('').filters).toEqual(stored);
    expect(parseRoute('?job=job-1').filters).toEqual(stored);
  });

  it('moves a stored legacy default sort to status order once', () => {
    writeFilters(filtersWith({ sort: 'created', order: 'desc', q: 'kept' }));

    const migrated = readFilters();
    expect(migrated.sort).toBe('state');
    expect(migrated.order).toBe('asc');
    expect(migrated.q).toBe('kept');

    // An explicit Newest first chosen after the migration is left alone.
    writeFilters(filtersWith({ sort: 'created', order: 'desc' }));
    expect(readFilters().sort).toBe('created');
  });

  it('does not touch the address bar when it persists filters', () => {
    window.history.replaceState(null, '', '/console?job=job-1&mock=1&state=FAILED&q=x');

    writeFilters(filtersWith({ states: ['FAILED'] }));

    // Persisting is not navigating: the URL is the route's to write, and stripping the parameters
    // here would erase the link the operator is looking at.
    const params = new URLSearchParams(window.location.search);
    expect(params.get('job')).toBe('job-1');
    expect(params.get('mock')).toBe('1');
    expect(params.get('state')).toBe('FAILED');
    expect(params.get('q')).toBe('x');
  });

  it('migrates legacy filter parameters before stripping them, keeping only the job id', () => {
    window.history.replaceState(null, '',
      '/console?state=FAILED&range=7d&view=needs-triage&motion=off&job=job-9&mock=1');

    const route = adoptStoredState();

    // The old bookmark's filters are migrated once into console state, not discarded.
    expect(route.filters.states).toEqual(['FAILED']);
    expect(route.filters.range).toBe('7d');
    expect(readFilters().states).toEqual(['FAILED']);
    expect(route.view).toBeNull();
    expect(route.jobId).toBe('job-9');

    // The parameters the console no longer reads are removed once, in place, and the job survives.
    const params = new URLSearchParams(window.location.search);
    expect(params.get('state')).toBeNull();
    expect(params.get('range')).toBeNull();
    expect(params.get('view')).toBeNull();
    expect(params.get('motion')).toBeNull();
    expect(params.get('job')).toBe('job-9');
    expect(params.get('mock')).toBe('1');
  });

  it('migrates a legacy #/audit fragment into the stored tab', () => {
    window.history.replaceState(null, '', '/console#/audit');

    const route = adoptStoredState();

    expect(route.tab).toBe('audit');
    expect(readTab()).toBe('audit');
    expect(window.location.hash).toBe('');
  });

  it('serialises only the job id', () => {
    const search = serializeRoute({
      tab: 'jobs',
      jobId: '2026/12/13/abc',
      view: 'needs-triage',
      filters: filtersWith({ states: ['FAILED'], topics: ['com/acme/a'], range: '1h' }),
    });

    expect(search).toBe('?job=2026%2F12%2F13%2Fabc');
    const params = new URLSearchParams(search);
    expect(params.has('view')).toBe(false);
    expect(params.getAll('state')).toEqual([]);
    expect(params.getAll('topic')).toEqual([]);
    expect(params.has('range')).toBe(false);
  });

  it('ignores a stored value it cannot trust', () => {
    window.localStorage.setItem(FILTERS_KEY, '{not json');
    expect(readFilters()).toEqual(defaultFilters);

    // A value from a future/previous envelope version is not half-read either.
    window.localStorage.setItem(FILTERS_KEY, JSON.stringify({ v: STORAGE_VERSION + 1, value: { range: '7d' } }));
    expect(readFilters()).toEqual(defaultFilters);

    // Fields of the wrong type fall back per field: the good ones still apply.
    window.localStorage.setItem(FILTERS_KEY, JSON.stringify({
      v: STORAGE_VERSION,
      value: { states: 'FAILED', range: 'nonsense', q: 'kept', pageSize: -5, topics: [1, 'ok'] },
    }));
    const filters = readFilters();
    expect(filters.states).toEqual([]);
    expect(filters.range).toBe(defaultFilters.range);
    expect(filters.q).toBe('kept');
    expect(filters.pageSize).toBe(0);
    expect(filters.topics).toEqual(['ok']);
  });

  it('survives a browser that refuses storage', () => {
    // jsdom's Storage ignores own-property stubs, so the prototype is what has to throw - which is
    // also true of the real thing when storage is disabled.
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('storage disabled');
    });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('quota exceeded');
    });

    expect(() => writeFilters(filtersWith({ states: ['FAILED'] }))).not.toThrow();
    expect(readFilters()).toEqual(defaultFilters);
    // And the console still routes: the job id is the only thing a URL can carry.
    const parsed = parseRoute('?job=job-1&state=FAILED');
    expect(parsed.jobId).toBe('job-1');
    expect(parsed.filters).toEqual(defaultFilters);
  });

  it('forgets a stored value on request', () => {
    writeFilters(filtersWith({ states: ['FAILED'] }));
    expect(readFilters().states).toEqual(['FAILED']);

    removeStored(FILTERS_KEY);
    expect(readFilters()).toEqual(defaultFilters);
  });

  it('treats anything that is not an object as no filters', () => {
    expect(coerceFilters(null)).toEqual(defaultFilters);
    expect(coerceFilters('FAILED')).toEqual(defaultFilters);
    expect(coerceFilters(42)).toEqual(defaultFilters);
  });
});
