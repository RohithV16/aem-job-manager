import type { StateFilter } from '../api/types';
import { FILTERS_KEY, SORT_DEFAULT_KEY, TAB_KEY, readRaw, readStored, writeRaw, writeStored } from './storage';

export type Range = '1h' | '6h' | '24h' | '7d' | 'all';

/**
 * Every dimension a list query can carry, as one object.
 *
 * A saved view stores this whole object (see `views.ts`). The rule is that a dimension that can
 * change what the table shows must survive save → clear → restore; a view that silently drops a
 * filter is a lie about the rows it names. Fields added after the first release are optional in
 * storage and default to "unset", so an older view still loads.
 */
export interface Filters {
  scope: string;
  topics: string[];
  states: StateFilter[];
  /** Raw Sling states (GIVEN_UP / DROPPED): narrower than their FAILED bucket. */
  rawStates: StateFilter[];
  /** Vendor id when the scope names one (`vendor:<id>`); '' otherwise. */
  vendor: string;
  q: string;
  range: Range;
  /** Absolute window (ISO-8601), when the operator pinned one instead of a relative range. */
  from: string;
  to: string;
  /** F5.6 ownership annotation filters. */
  site: string;
  owner: string;
  slaOnly: boolean;
  /** 'fingerprint' when identical failures are collapsed into issues; '' when they are not. */
  group: string;
  sort: string;
  order: 'asc' | 'desc';
  /** Rows per request; 0 means "the instance's maximum". */
  pageSize: number;
  /** F3.2 client-side triage refinement (`failed`, `no-progress`, …); '' when none. */
  triage: string;
}

export const defaultFilters: Filters = {
  scope: 'custom',
  topics: [],
  states: [],
  rawStates: [],
  vendor: '',
  q: '',
  range: '24h',
  from: '',
  to: '',
  site: '',
  owner: '',
  slaOnly: false,
  group: '',
  // Active first, then queued, then the terminal states: the list is a triage queue, not a
  // chronological feed, so status order is the default until the operator picks another sort.
  sort: 'state',
  order: 'asc',
  pageSize: 0,
  triage: '',
};

/**
 * Every parameter the console once owned, in the order it was written.
 *
 * Nothing here is a query parameter any more — a URL carries `job` and nothing else (`lib/route.ts`).
 * The list survives because it is the delete-and-rewrite pass for the legacy parameters found in an
 * old bookmark, and because a saved view is still stored as this string (`views.ts`).
 */
export const FILTER_KEYS = [
  'scope', 'topic', 'state', 'raw', 'q', 'range', 'from', 'to', 'vendor',
  'site', 'owner', 'slaOnly', 'group', 'sort', 'order', 'pageSize', 'triage',
] as const;

/** Parse filters out of any parameter bag. Unknown values fall back to the default, never throw. */
export function parseFilters(params: URLSearchParams): Filters {
  const range = params.get('range');
  const order = params.get('order');
  const vendor = (params.get('vendor') || '').trim();
  const scope = params.get('scope') || defaultFilters.scope;
  return {
    scope,
    topics: params.getAll('topic').filter(Boolean),
    states: params.getAll('state').filter(isStateFilter),
    rawStates: params.getAll('raw').filter(isStateFilter),
    // Kept independent of `scope`: `vendor:<id>` is the documented single-value form and
    // `jobQueryFor` derives the vendor from it. Deriving here as well made the object differ from
    // the one that was written (a round trip has to be exact, or "restore" invents a filter).
    vendor,
    q: params.get('q') || '',
    range: isRange(range) ? range : defaultFilters.range,
    from: params.get('from') || '',
    to: params.get('to') || '',
    site: params.get('site') || '',
    owner: params.get('owner') || '',
    slaOnly: params.get('slaOnly') === 'true',
    group: params.get('group') || '',
    sort: params.get('sort') || defaultFilters.sort,
    order: order === 'asc' || order === 'desc' ? order : defaultFilters.order,
    pageSize: positiveInt(params.get('pageSize')),
    triage: params.get('triage') || '',
  };
}

/**
 * Write filters into an existing parameter bag, deleting the ones that are back at their default.
 * Unrelated parameters (`mock`, `motion`, …) are left untouched on purpose: a link carries them.
 */
export function applyFilters(params: URLSearchParams, filters: Filters): void {
  FILTER_KEYS.forEach((key) => params.delete(key));
  if (filters.scope !== defaultFilters.scope) params.set('scope', filters.scope);
  if (filters.vendor) params.set('vendor', filters.vendor);
  if (filters.q) params.set('q', filters.q);
  if (filters.range !== defaultFilters.range) params.set('range', filters.range);
  if (filters.from) params.set('from', filters.from);
  if (filters.to) params.set('to', filters.to);
  if (filters.site) params.set('site', filters.site);
  if (filters.owner) params.set('owner', filters.owner);
  if (filters.slaOnly) params.set('slaOnly', 'true');
  if (filters.group) params.set('group', filters.group);
  if (filters.sort !== defaultFilters.sort) params.set('sort', filters.sort);
  if (filters.order !== defaultFilters.order) params.set('order', filters.order);
  if (filters.pageSize > 0) params.set('pageSize', String(filters.pageSize));
  if (filters.triage) params.set('triage', filters.triage);
  filters.topics.forEach((topic) => params.append('topic', topic));
  filters.states.forEach((state) => params.append('state', state));
  filters.rawStates.forEach((state) => params.append('raw', state));
}

/**
 * Filters ⇄ query string, both directions through the same code. A saved view is stored by
 * serialising this string, which is what makes the round trip lossless by construction: there is
 * no second list of fields to keep in step.
 */
export function filtersToQuery(filters: Filters): string {
  const params = new URLSearchParams();
  applyFilters(params, filters);
  return params.toString();
}

export function filtersFromQuery(query: string): Filters {
  return parseFilters(new URLSearchParams(query));
}

/**
 * Canonicalise anything that claims to be filters — a stored object, a hand-edited value, an older
 * shape. Round-tripping through the same parameter bag the URL used means there is exactly one
 * validator (`parseFilters`): an unknown state, a bad range or a negative page size falls back to
 * its default instead of reaching the query.
 */
export function coerceFilters(value: unknown): Filters {
  if (!value || typeof value !== 'object') {
    return defaultFilters;
  }
  const source = value as Record<string, unknown>;
  const text = (v: unknown): string => (typeof v === 'string' ? v : '');
  const flags = (v: unknown): boolean => v === true;
  const count = (v: unknown): number => (typeof v === 'number' && Number.isFinite(v) ? v : 0);
  const many = (v: unknown): string[] =>
    Array.isArray(v) ? v.filter((item): item is string => typeof item === 'string' && item !== '') : [];

  const params = new URLSearchParams();
  applyFilters(params, {
    scope: text(source.scope) || defaultFilters.scope,
    topics: many(source.topics),
    states: many(source.states) as StateFilter[],
    rawStates: many(source.rawStates) as StateFilter[],
    vendor: text(source.vendor),
    q: text(source.q),
    range: (text(source.range) || defaultFilters.range) as Range,
    from: text(source.from),
    to: text(source.to),
    site: text(source.site),
    owner: text(source.owner),
    slaOnly: flags(source.slaOnly),
    group: text(source.group),
    sort: text(source.sort) || defaultFilters.sort,
    order: (text(source.order) || defaultFilters.order) as Filters['order'],
    pageSize: count(source.pageSize),
    triage: text(source.triage),
  });
  return parseFilters(params);
}

/**
 * The filters to open with: the state this browser last had, otherwise the pristine defaults.
 *
 * <p>Storage is the **home** of the filter state, not a fallback: a URL carries a job id and nothing
 * else (`lib/route.ts`), so what this operator last looked at is exactly what a returning visit and a
 * pasted link both open with. Shared screens travel as a stored view, never as query parameters.</p>
 *
 * There is deliberately no "first run looks nice" branch — an operator's first visit has no state
 * filters, which is the behaviour the console is expected to open with.
 */
export function readFilters(): Filters {
  const stored = readStored<unknown>(FILTERS_KEY);
  if (stored === null) return defaultFilters;
  const filters = coerceFilters(stored);
  // The default sort used to be newest-first; a browser that still holds that default would keep
  // showing a scrambled status mix after the change. Move it once, and leave any later explicit
  // "Newest first" choice alone.
  if (readRaw(SORT_DEFAULT_KEY) !== '1') {
    writeRaw(SORT_DEFAULT_KEY, '1');
    if (filters.sort === 'created' && filters.order === 'desc') {
      const migrated = { ...filters, sort: defaultFilters.sort, order: defaultFilters.order };
      writeFilters(migrated);
      return migrated;
    }
  }
  return filters;
}

/**
 * Persist the filters for the next load. This is the only place the filter state is recorded: the
 * address bar never carries one, so there is nothing to strip and no second copy to keep in step.
 */
export function writeFilters(filters: Filters): void {
  writeStored(FILTERS_KEY, filters);
}

export function rangeStart(range: Range): string | undefined {
  const now = Date.now();
  switch (range) {
    case '1h':
      return new Date(now - 3_600_000).toISOString();
    case '6h':
      return new Date(now - 6 * 3_600_000).toISOString();
    case '24h':
      return new Date(now - 24 * 3_600_000).toISOString();
    case '7d':
      return new Date(now - 7 * 24 * 3_600_000).toISOString();
    default:
      return undefined;
  }
}

/**
 * The tab the console opens on: the one this browser was last on, otherwise jobs.
 *
 * <p>The tab is console state, like the filters — the URL carries a job id and nothing else. A
 * `#/audit` fragment found in an old link is migrated into storage once, on load (`adoptStoredState`
 * in `lib/route.ts`).</p>
 */
export function readTab(): string {
  const stored = readStored<unknown>(TAB_KEY);
  const tab = typeof stored === 'string' ? stored : '';
  return ['jobs', 'audit', 'about', 'admin'].includes(tab) ? tab : 'jobs';
}

export function writeTab(tab: string): void {
  writeStored(TAB_KEY, tab);
}

export function isStateFilter(value: string): value is StateFilter {
  return ['ACTIVE', 'QUEUED', 'SUCCEEDED', 'FAILED', 'STOPPED', 'GIVEN_UP', 'DROPPED'].includes(value);
}

function isRange(value: string | null): value is Range {
  return value === '1h' || value === '6h' || value === '24h' || value === '7d' || value === 'all';
}

function positiveInt(value: string | null): number {
  if (!value) return 0;
  const parsed = Number.parseInt(value, 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : 0;
}
