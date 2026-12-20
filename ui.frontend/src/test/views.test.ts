import { describe, expect, it } from 'vitest';
import { defaultFilters, filtersFromQuery, filtersToQuery, type Filters } from '../lib/urlState';
import { jobQueryFor } from '../lib/query';
import { jobQueryString } from '../api/client';
import {
  BUILTIN_VIEWS,
  allViews,
  applyViewFilters,
  canDeleteView,
  findView,
  normalizeViewName,
  parseSharedFilters,
  sharedViewDefs,
  slugViewId,
  uniqueViewName,
  viewIsActive,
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
    const scoped = { ...defaultFilters, scope: 'ootb', topics: ['com/acme/import'] };
    const applied = applyViewFilters(BUILTIN_VIEWS[1], scoped);
    expect(applied.states).toEqual(['ACTIVE', 'QUEUED']);
    expect(applied.range).toBe('6h');
    expect(applied.scope).toBe('ootb');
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

  it('never duplicates a built-in name', () => {
    expect(uniqueViewName('Needs triage', ['Needs triage'])).toBe('Needs triage (2)');
    expect(uniqueViewName('Needs triage', ['Needs triage', 'Needs triage (2)'])).toBe('Needs triage (3)');
  });
});

describe('shared views', () => {
  const shared = [
    {
      id: 'commerce-failures', name: 'Commerce failures',
      filters: JSON.stringify(defaultFilters), createdBy: 'alice', savedAt: 1,
    },
  ];

  it('turns shared records into bar entries and finds them by id', () => {
    const team = sharedViewDefs(shared);
    const view = findView('commerce-failures', team);
    expect(view?.name).toBe('Commerce failures');
    expect(view?.kind).toBe('shared');
    expect(findView('needs-triage', team)?.name).toBe('Needs triage');
    expect(findView('nope', team)).toBeUndefined();
    expect(allViews(team)).toHaveLength(BUILTIN_VIEWS.length + 1);
  });

  it('falls back to pristine filters for an unreadable shared payload', () => {
    expect(parseSharedFilters('{not json')).toEqual(defaultFilters);
    expect(parseSharedFilters(null)).toEqual(defaultFilters);
    expect(parseSharedFilters('{"range":"decade","q":"kept"}').range).toBe(defaultFilters.range);
    expect(parseSharedFilters('{"range":"decade","q":"kept"}').q).toBe('kept');
  });

  it('drops a record whose id the route could not carry', () => {
    const defs = sharedViewDefs([
      { id: 'Not An Id', name: 'Bad', filters: '{}' },
      { id: 'fine-id', name: 'Fine', filters: '{}' },
    ]);

    expect(defs.map((def) => def.id)).toEqual(['fine-id']);
  });
});

describe('shared views restore every filter they stored (M3)', () => {
  const scoped = {
    ...defaultFilters,
    scope: 'ootb',
    topics: ['com/acme/import', 'com/acme/export'],
    states: ['FAILED' as const],
    q: 'replication',
    range: '7d' as const,
    sort: 'topic',
    order: 'asc' as const,
  };

  it('a shared view round-trips scope and topics, not just the preset fields', () => {
    const team = sharedViewDefs([
      { id: 'vendor-x-failures', name: 'Vendor X failures', filters: JSON.stringify(scoped), createdBy: 'alice' },
    ]);
    const asView = findView('vendor-x-failures', team);
    expect(asView).toBeDefined();

    // Applied from a *different* list state: the view's own scope and topics must win.
    const elsewhere = { ...defaultFilters, scope: 'all', topics: ['com/other/topic'] };
    const applied = applyViewFilters(asView!, elsewhere);
    expect(applied).toEqual(scoped);
    expect(applied.scope).toBe('ootb');
    expect(applied.topics).toEqual(['com/acme/import', 'com/acme/export']);
    expect(applied.q).toBe('replication');
    expect(applied.sort).toBe('topic');
    expect(applied.order).toBe('asc');
  });

  it('stays active only while the filters still equal the stored ones', () => {
    const team = sharedViewDefs([
      { id: 'scoped', name: 'Scoped', filters: JSON.stringify(scoped), createdBy: 'alice' },
    ]);
    const asView = findView('scoped', team)!;
    expect(viewIsActive(asView, scoped)).toBe(true);
    expect(viewIsActive(asView, { ...scoped, scope: 'all' })).toBe(false);
    expect(viewIsActive(asView, { ...scoped, topics: [] })).toBe(false);
  });

  it('a built-in preset still inherits the list scope (the documented difference)', () => {
    const applied = applyViewFilters(BUILTIN_VIEWS[0], { ...defaultFilters, scope: 'ootb', topics: ['t'] });
    expect(applied.scope).toBe('ootb');
    expect(applied.topics).toEqual(['t']);
    expect(applied.states).toEqual(['FAILED']);
  });
});

describe('shared view round trip', () => {
  const everyDimension: Filters = {
    scope: 'ootb',
    topics: ['com/acme/import', 'com/acme/export'],
    states: ['FAILED'],
    rawStates: ['GIVEN_UP'],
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

  it('gives the restored view the same URL as the saved one', () => {
    const team = sharedViewDefs([
      { id: 'everything', name: 'Everything', filters: JSON.stringify(everyDimension), createdBy: 'alice' },
    ]);
    const applied = applyViewFilters(allViews(team)[3], defaultFilters);

    expect(filtersToQuery(applied)).toBe(filtersToQuery(everyDimension));
    expect(filtersFromQuery(filtersToQuery(applied))).toEqual(everyDimension);
  });

  it('gives the restored view the same request as the saved one', () => {
    const team = sharedViewDefs([
      { id: 'everything', name: 'Everything', filters: JSON.stringify(everyDimension), createdBy: 'alice' },
    ]);
    const applied = applyViewFilters(allViews(team)[3], defaultFilters);

    const original = jobQueryString(jobQueryFor(everyDimension, 500));
    const roundTripped = jobQueryString(jobQueryFor(applied, 500));
    expect(roundTripped).toBe(original);

    const params = new URLSearchParams(roundTripped);
    expect(params.get('scope')).toBe('ootb');
    expect(params.get('vendor')).toBeNull();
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

  it('drops a value the server cannot interpret rather than keeping a dead field', () => {
    expect(parseSharedFilters(JSON.stringify({ ...everyDimension, range: 'since-forever', pageSize: -4 })).range)
      .toBe(defaultFilters.range);
    expect(parseSharedFilters(JSON.stringify({ ...everyDimension, range: 'since-forever', pageSize: -4 })).pageSize)
      .toBe(0);
  });
});

describe('who may delete a view', () => {
  const shared = [{
    id: 'commerce-failures', name: 'Commerce failures', filters: JSON.stringify(defaultFilters),
    createdBy: 'alice', savedAt: 1,
  }];
  const team = sharedViewDefs(shared);
  const mine = allViews(team).find((view) => view.id === 'commerce-failures')!;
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
    expect(canDeleteView(builtin, { canSave: true, currentUserId: 'alice', isAdmin: true })).toBe(false);
  });

  it('treats a shared record with no recorded author as the administrator’s', () => {
    const unowned = sharedViewDefs([{ id: 'unowned', name: 'Unowned', filters: '{}' }])[0];
    expect(canDeleteView(unowned, { canSave: true, currentUserId: 'alice' })).toBe(false);
    expect(canDeleteView(unowned, { canSave: true, currentUserId: 'alice', isAdmin: true })).toBe(true);
  });
});
