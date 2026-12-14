import { beforeEach, describe, expect, it } from 'vitest';
import { defaultFilters, filtersFromQuery, filtersToQuery, type Filters } from '../lib/urlState';
import { jobQueryFor } from '../lib/query';
import { jobQueryString } from '../api/client';
import {
  BUILTIN_VIEWS,
  MAX_SAVED_VIEWS,
  allViews,
  applyViewFilters,
  canDeleteView,
  findView,
  normalizeViewName,
  parseSavedViews,
  readSavedViews,
  removeSavedView,
  saveView,
  serializeSavedViews,
  sharedViewDefs,
  slugViewId,
  uniqueViewName,
  viewIsActive,
  viewsStorageKey,
  writeSavedViews,
} from '../lib/views';

describe('built-in views', () => {
  it('offers the three triage presets, newest failure window first', () => {
    const [triage, running, today] = BUILTIN_VIEWS;
    expect(BUILTIN_VIEWS.map((view) => view.id)).toEqual(['needs-triage', 'running-now', 'todays-failures']);
    expect(triage.filters.states).toEqual(['FAILED']);
    expect(triage.filters.range).toBe('7d');
    expect(running.filters.states).toEqual(['ACTIVE', 'QUEUED']);
    expect(running.filters.range).toBe('6h');
    expect(today.filters.states).toEqual(['FAILED']);
    expect(today.filters.range).toBe('24h');
    // None of them is the console's own default: the plain window is untouched until a view is picked.
    for (const view of BUILTIN_VIEWS) expect(view.filters).not.toEqual(defaultFilters);
  });

  it('keeps the list scope and topics when a preset is applied', () => {
    const scoped = { ...defaultFilters, scope: 'vendor:acme', topics: ['com/acme/import'] };
    const applied = applyViewFilters(BUILTIN_VIEWS[1], scoped);
    expect(applied.states).toEqual(['ACTIVE', 'QUEUED']);
    expect(applied.range).toBe('6h');
    expect(applied.scope).toBe('vendor:acme');
    expect(applied.topics).toEqual(['com/acme/import']);
  });

  it('reports when the current filters are exactly the view', () => {
    const applied = applyViewFilters(BUILTIN_VIEWS[0], defaultFilters);
    expect(viewIsActive(BUILTIN_VIEWS[0], applied)).toBe(true);
    expect(viewIsActive(BUILTIN_VIEWS[0], { ...applied, q: 'replication' })).toBe(false);
  });
});

describe('view ids and names', () => {
  it('slugifies a name into a link-safe id', () => {
    expect(slugViewId('Needs triage')).toBe('needs-triage');
    expect(slugViewId('  My   vendor / errors ')).toBe('my-vendor-errors');
    expect(slugViewId('3rd party')).toBe('v-3rd-party');
  });

  it('never collides with a built-in or an existing id', () => {
    expect(slugViewId('Needs triage', ['needs-triage'])).toBe('needs-triage-2');
    expect(slugViewId('Retry', ['retry'])).toBe('retry-2');
  });

  it('normalises and caps the display name', () => {
    expect(normalizeViewName('  a   b  ')).toBe('a b');
    expect(normalizeViewName('x'.repeat(80))).toHaveLength(40);
  });
});

describe('saved views', () => {
  const filters = { ...defaultFilters, states: ['FAILED' as const], range: '7d' as const };

  it('round-trips through the stored representation', () => {
    const { views } = saveView([], 'Retry queue', filters, 1_700_000_000_000);
    expect(views).toHaveLength(1);
    expect(parseSavedViews(serializeSavedViews(views))).toEqual(views);
  });

  it('updates a view when the same name is saved again', () => {
    const first = saveView([], 'Mine', filters, 1).views;
    const second = saveView(first, 'mine', { ...filters, q: 'replication' }, 2);
    expect(second.views).toHaveLength(1);
    expect(second.views[0].filters.q).toBe('replication');
    expect(second.views[0].savedAt).toBe(2);
  });

  it('refuses an empty name and the thirteenth view', () => {
    expect(saveView([], '   ', filters).error).toMatch(/name/i);
    const many = Array.from({ length: MAX_SAVED_VIEWS }, (_, index) => ({
      id: `view-${index}`,
      name: `View ${index}`,
      filters,
      savedAt: 0,
    }));
    expect(saveView(many, 'One more', filters).error).toMatch(/Delete a view/);
  });

  it('drops corrupt entries instead of crashing', () => {
    expect(parseSavedViews('not json')).toEqual([]);
    expect(parseSavedViews('{"a":1}')).toEqual([]);
    expect(parseSavedViews('[{"id":"BAD ID","name":"x"},{"id":"ok","name":"Fine","filters":{"states":["NOPE"]}}]'))
      .toEqual([{
        id: 'ok',
        name: 'Fine',
        filters: { ...defaultFilters, states: [] },
        savedAt: 0,
      }]);
  });

  it('removes one view and leaves the rest alone', () => {
    const views = saveView(saveView([], 'One', filters).views, 'Two', filters).views;
    const left = removeSavedView(views, views[0].id);
    expect(left.map((view) => view.name)).toEqual(['Two']);
  });

  it('persists per instance and reads back', () => {
    const { views } = saveView([], 'Local', filters, 5);
    writeSavedViews('inst-a', views);
    expect(readSavedViews('inst-a')).toHaveLength(1);
    expect(readSavedViews('inst-b')).toHaveLength(0);
    expect(viewsStorageKey('inst-a')).toBe('ajm.inst-a.views');
  });
});

describe('view identity in the route', () => {
  it('finds built-ins and saved views by id', () => {
    const saved = saveView([], 'Sweep', { ...defaultFilters, q: 'sweep' }).views;
    expect(findView('needs-triage', saved)?.name).toBe('Needs triage');
    expect(findView('sweep', saved)?.name).toBe('Sweep');
    expect(findView('nope', saved)).toBeUndefined();
    expect(allViews(saved)).toHaveLength(BUILTIN_VIEWS.length + 1);
  });

  it('drops the view name as soon as the filters no longer match it', () => {
    const applied = applyViewFilters(BUILTIN_VIEWS[0], defaultFilters);
    expect(viewIsActive(BUILTIN_VIEWS[0], applied)).toBe(true);
    expect(viewIsActive(BUILTIN_VIEWS[0], { ...applied, q: 'x' })).toBe(false);
  });
});

describe('saved views restore every filter they stored (M3)', () => {
  const scoped = {
    ...defaultFilters,
    scope: 'vendor:acme',
    topics: ['com/acme/import', 'com/acme/export'],
    states: ['FAILED' as const],
    q: 'replication',
    range: '7d' as const,
    sort: 'topic',
    order: 'asc' as const,
  };

  it('a saved view round-trips scope and topics, not just the preset fields', () => {
    const saved = saveView([], 'Vendor X failures', scoped, 7).views[0];
    const asView = findView(saved.id, [saved]);
    expect(asView).toBeDefined();

    // Applied from a *different* list state: the view's own scope and topics must win.
    const elsewhere = { ...defaultFilters, scope: 'all', topics: ['com/other/topic'] };
    const applied = applyViewFilters(asView!, elsewhere);
    expect(applied).toEqual(scoped);
    expect(applied.scope).toBe('vendor:acme');
    expect(applied.topics).toEqual(['com/acme/import', 'com/acme/export']);
    expect(applied.q).toBe('replication');
    expect(applied.sort).toBe('topic');
    expect(applied.order).toBe('asc');
  });

  it('stays active only while the filters still equal the stored ones', () => {
    const saved = saveView([], 'Scoped', scoped, 8).views[0];
    const asView = findView(saved.id, [saved])!;
    expect(viewIsActive(asView, scoped)).toBe(true);
    expect(viewIsActive(asView, { ...scoped, scope: 'all' })).toBe(false);
    expect(viewIsActive(asView, { ...scoped, topics: [] })).toBe(false);
  });

  it('a built-in preset still inherits the list scope (the documented difference)', () => {
    const applied = applyViewFilters(BUILTIN_VIEWS[0], { ...defaultFilters, scope: 'vendor:acme', topics: ['t'] });
    expect(applied.scope).toBe('vendor:acme');
    expect(applied.topics).toEqual(['t']);
    expect(applied.states).toEqual(['FAILED']);
  });
});

describe('saved view names are unique (L3)', () => {
  it('never duplicates a built-in name', () => {
    expect(uniqueViewName('Needs triage', ['Needs triage'])).toBe('Needs triage (2)');
    expect(uniqueViewName('Needs triage', ['Needs triage', 'Needs triage (2)'])).toBe('Needs triage (3)');
  });

  it('renames a save that would shadow a built-in', () => {
    const result = saveView([], 'Needs triage', { ...defaultFilters, q: 'x' }, 1);
    expect(result.view?.name).toBe('Needs triage (2)');
    const bar = allViews(result.views).map((view) => view.name);
    expect(bar.filter((name) => name.toLowerCase() === 'needs triage')).toHaveLength(1);
  });

  it('keeps the update-in-place path for an existing name (saving twice is not a duplicate)', () => {
    const first = saveView([], 'Mine', defaultFilters, 1).views;
    const second = saveView(first, 'mine', { ...defaultFilters, q: 'x' }, 2);
    expect(second.views).toHaveLength(1);
    expect(second.view?.name).toBe('mine');
  });
});

describe('saved view storage safety', () => {
  beforeEach(() => {
    window.localStorage.clear();
  });

  it('survives storage being unavailable', () => {
    const original = window.localStorage.getItem;
    const spy = () => {
      throw new Error('denied');
    };
    window.localStorage.getItem = spy as typeof window.localStorage.getItem;
    expect(readSavedViews('inst')).toEqual([]);
    window.localStorage.getItem = original;
  });
});

describe('saved view round trip', () => {
  /**
   * Every dimension the list can carry. The point of the test is that this object - not a
   * hand-picked subset of it - is what a save → clear → restore returns.
   */
  const everyDimension: Filters = {
    scope: 'vendor:acme',
    topics: ['com/acme/import', 'com/acme/export'],
    states: ['FAILED'],
    rawStates: ['GIVEN_UP'],
    vendor: 'acme',
    q: 'nightly import',
    range: '7d',
    from: '2026-12-01T00:00:00.000Z',
    to: '2026-12-05T00:00:00.000Z',
    site: 'acme-finance',
    owner: 'ops-team',
    slaOnly: true,
    group: 'fingerprint',
    sort: 'duration',
    order: 'asc',
    pageSize: 200,
    triage: 'no-progress',
  };

  it('stores and restores every filter dimension', () => {
    const saved = saveView([], 'Everything', everyDimension);
    expect(saved.view).toBeDefined();

    // The stored form is what this browser would read back tomorrow.
    const reopened = parseSavedViews(serializeSavedViews(saved.views));
    expect(reopened).toHaveLength(1);
    const restored = reopened[0].filters;

    expect(restored).toEqual(everyDimension);
  });

  it('gives the restored view the same URL as the saved one', () => {
    const saved = saveView([], 'Everything', everyDimension);
    const reopened = parseSavedViews(serializeSavedViews(saved.views));
    const applied = applyViewFilters(allViews(reopened)[3], defaultFilters);

    expect(filtersToQuery(applied)).toBe(filtersToQuery(everyDimension));
    // And the address bar parses back to the same object.
    expect(filtersFromQuery(filtersToQuery(applied))).toEqual(everyDimension);
  });

  it('gives the restored view the same request as the saved one', () => {
    const saved = saveView([], 'Everything', everyDimension);
    const reopened = parseSavedViews(serializeSavedViews(saved.views));
    const applied = applyViewFilters(allViews(reopened)[3], defaultFilters);

    const original = jobQueryString(jobQueryFor(everyDimension, 500));
    const roundTripped = jobQueryString(jobQueryFor(applied, 500));
    expect(roundTripped).toBe(original);

    // Every dimension the endpoint accepts is actually in the request.
    const params = new URLSearchParams(roundTripped);
    expect(params.get('scope')).toBe('vendor');
    expect(params.get('vendor')).toBe('acme');
    expect(params.getAll('topic')).toEqual(['com/acme/import', 'com/acme/export']);
    expect(params.getAll('state')).toEqual(['FAILED', 'GIVEN_UP']);
    expect(params.get('q')).toBe('nightly import');
    expect(params.get('from')).toBe('2026-12-01T00:00:00.000Z');
    expect(params.get('to')).toBe('2026-12-05T00:00:00.000Z');
    expect(params.get('group')).toBe('fingerprint');
    expect(params.get('sort')).toBe('duration');
    expect(params.get('order')).toBe('asc');
    expect(params.get('limit')).toBe('200');
  });

  it('survives clear → restore, not just serialize → parse', () => {
    const saved = saveView([], 'Everything', everyDimension);
    // "Clear filters" is the reset the console offers; it replaces the whole object.
    const cleared = { ...defaultFilters };

    const restored = applyViewFilters(allViews(saved.views)[3], cleared);
    expect(restored).toEqual(everyDimension);
    expect(restored).not.toEqual(cleared);
  });

  it('loads an old view that predates the extra dimensions', () => {
    const legacy = JSON.stringify([
      {
        id: 'legacy',
        name: 'Legacy',
        savedAt: 1,
        filters: {
          scope: 'custom',
          topics: ['com/acme/import'],
          states: ['FAILED'],
          q: 'import',
          range: '7d',
          sort: 'created',
          order: 'desc',
        },
      },
    ]);
    const views = parseSavedViews(legacy);
    expect(views).toHaveLength(1);
    expect(views[0].filters.topics).toEqual(['com/acme/import']);
    // Missing fields are unset, never a crash and never a silently different filter.
    expect(views[0].filters.rawStates).toEqual([]);
    expect(views[0].filters.vendor).toBe('');
    expect(views[0].filters.pageSize).toBe(0);
    expect(views[0].filters.triage).toBe('');
    expect(views[0].filters.slaOnly).toBe(false);
  });

  it('drops a value the URL cannot express rather than keeping a dead field', () => {
    const views = parseSavedViews(JSON.stringify([
      { id: 'x', name: 'X', savedAt: 1, filters: { ...everyDimension, range: 'since-forever', pageSize: -4 } },
    ]));
    expect(views[0].filters.range).toBe(defaultFilters.range);
    expect(views[0].filters.pageSize).toBe(0);
  });
});

/**
 * Gap #2: a shared view belongs to the operator who saved it, and `ViewsServlet` refuses a replace
 * by anyone else but an administrator. The bar used to offer Delete on every non-built-in view —
 * including to a viewer, and including another operator's record — so the button was an invitation
 * to a 403.
 */
describe('who may delete a view', () => {
  const shared = [{
    id: 'commerce-failures', name: 'Commerce failures', filters: JSON.stringify(defaultFilters),
    createdBy: 'alice', savedAt: 1,
  }];
  const team = sharedViewDefs(shared);
  const mine = allViews([], team).find((view) => view.id === 'commerce-failures')!;
  const personal = allViews([{ id: 'my-desk', name: 'My desk', filters: defaultFilters, savedAt: 1 }], team)
    .find((view) => view.id === 'my-desk')!;
  const builtin = BUILTIN_VIEWS[0];

  it('remembers who saved a shared view, so the bar can compare it with the caller', () => {
    expect(mine.createdBy).toBe('alice');
  });

  it('lets the author remove their own shared view', () => {
    expect(canDeleteView(mine, { canSave: true, currentUserId: 'alice' })).toBe(true);
  });

  it('refuses another operator’s shared view to a plain operator', () => {
    expect(canDeleteView(mine, { canSave: true, currentUserId: 'bob' })).toBe(false);
  });

  it('lets an administrator remove any shared view', () => {
    expect(canDeleteView(mine, { canSave: true, currentUserId: 'bob', isAdmin: true })).toBe(true);
  });

  it('offers nothing to a caller who may not save at all, and never to a built-in', () => {
    expect(canDeleteView(mine, { canSave: false, currentUserId: 'alice' })).toBe(false);
    expect(canDeleteView(personal, { canSave: false, currentUserId: 'alice' })).toBe(false);
    expect(canDeleteView(personal, { canSave: true, currentUserId: 'alice' })).toBe(true);
    expect(canDeleteView(builtin, { canSave: true, currentUserId: 'alice', isAdmin: true })).toBe(false);
  });

  it('treats a shared record with no recorded author as the administrator’s', () => {
    const legacy = sharedViewDefs([{ id: 'legacy', name: 'Legacy', filters: '{}' }])[0];
    expect(canDeleteView(legacy, { canSave: true, currentUserId: 'alice' })).toBe(false);
    expect(canDeleteView(legacy, { canSave: true, currentUserId: 'alice', isAdmin: true })).toBe(true);
  });
});
