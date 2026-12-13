import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { adoptStoredState, parseRoute, serializeRoute } from '../lib/route';
import { coerceFilters, defaultFilters, readFilters, writeFilters, type Filters } from '../lib/urlState';
import { FILTERS_KEY, MOTION_KEY, STORAGE_VERSION, removeStored, writeStored } from '../lib/storage';
import { readGlobalMotion, readStoredMotion } from '../lib/motion';

/**
 * Console state lives in `localStorage`; the address bar keeps the open job only.
 *
 * These are the guarantees the move has to hold: a first visit is pristine, a returning visit lands
 * where it left off, a link written under the old contract still works once, and a broken or absent
 * storage never stops the console from loading.
 */
describe('console state: storage instead of the address bar', () => {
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
    expect(parseRoute('').filters).toEqual(stored);
  });

  it('keeps the address bar to the open job', () => {
    window.history.replaceState(null, '', '/console?job=job-1&mock=1&state=FAILED&q=x&motion=off');

    writeFilters(filtersWith({ states: ['FAILED'] }));

    const params = new URLSearchParams(window.location.search);
    expect(params.get('job')).toBe('job-1');
    expect(params.get('mock')).toBe('1');
    ['state', 'q', 'range', 'motion', 'view', 'scope', 'topic', 'sort', 'order']
      .forEach((key) => expect(params.has(key), `${key} must be gone`).toBe(false));
  });

  it('adopts a legacy link once and then keeps the URL clean', () => {
    window.history.replaceState(null, '',
      '/console?state=FAILED&range=7d&view=needs-triage&motion=off&job=job-9&mock=1');

    const route = adoptStoredState();

    // The link's intent is honoured on this load…
    expect(route.filters.states).toEqual(['FAILED']);
    expect(route.filters.range).toBe('7d');
    expect(route.view).toBe('needs-triage');
    expect(route.jobId).toBe('job-9');

    // …persisted for the next one…
    expect(readFilters().states).toEqual(['FAILED']);
    expect(window.localStorage.getItem('aem.jobmanager.motion')).toContain('off');

    // …and removed from the address bar, which now carries only the job and the dev flag.
    const params = new URLSearchParams(window.location.search);
    expect(params.get('job')).toBe('job-9');
    expect(params.get('mock')).toBe('1');
    expect(params.size).toBe(2);
  });

  it('serialises only the job id, whatever the filters say', () => {
    const search = serializeRoute({
      tab: 'jobs',
      jobId: '2026/12/13/abc',
      view: 'needs-triage',
      filters: filtersWith({ states: ['FAILED'], topics: ['com/acme/a'], range: '1h' }),
    });
    expect(search).toBe('?job=2026%2F12%2F13%2Fabc');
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
    // And the console still routes: the URL layer does not depend on storage.
    expect(parseRoute('?job=job-1').jobId).toBe('job-1');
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

  it('reads motion from the shared key, then the per-instance one, then nothing', () => {
    // The per-instance key predates the move and is still honoured.
    window.localStorage.setItem('ajm.instance-7.motion', 'subtle');
    expect(readStoredMotion('instance-7')).toBe('subtle');

    // The shared key wins once it exists, because it is what the shell writes now.
    writeStored(MOTION_KEY, 'off');
    expect(readStoredMotion('instance-7')).toBe('off');

    // A hand-edited value is ignored rather than trusted.
    window.localStorage.setItem(MOTION_KEY, '{bad json');
    expect(readGlobalMotion()).toBeUndefined();
    expect(readStoredMotion('instance-7')).toBe('subtle');
  });
});
