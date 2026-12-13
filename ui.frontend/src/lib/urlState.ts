import type { StateFilter } from '../api/types';
import { FILTERS_KEY, readStored, writeStored } from './storage';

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
  sort: 'created',
  order: 'desc',
  pageSize: 0,
  triage: '',
};

/**
 * Every query parameter the console owns, in the order it is written.
 * `job` and `view` belong to the route (`lib/route.ts`) but live in the same
 * namespace, so they are listed here for the delete-and-rewrite pass only.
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
 * The filters to show on load: what this browser last had, otherwise the pristine defaults.
 *
 * There is deliberately no "first run looks nice" branch — an operator's first visit has no state
 * filters, which is the behaviour the console is expected to open with. Persistence is what makes a
 * *returning* visit land where it left off.
 */
export function readFilters(): Filters {
  const stored = readStored<unknown>(FILTERS_KEY);
  return stored === null ? defaultFilters : coerceFilters(stored);
}

export function writeFilters(filters: Filters): void {
  writeStored(FILTERS_KEY, filters);
  stripFiltersFromUrl();
}

/** Filters carried by a link written before state moved to storage. */
export function legacyFiltersFromUrl(search: string): Filters | null {
  const params = new URLSearchParams(search.startsWith('?') ? search.slice(1) : search);
  const present = FILTER_KEYS.some((key) => params.has(key));
  return present ? parseFilters(params) : null;
}

/**
 * Removes every console-owned parameter from the address bar, leaving anything else alone —
 * `mock` and a link's other flags survive. The console's state is in storage; the URL carries the
 * open job, so filters, the triage view and the motion preference have no business in it.
 */
export function stripFiltersFromUrl(): void {
  const params = new URLSearchParams(window.location.search);
  let changed = false;
  [...FILTER_KEYS, 'view', 'motion'].forEach((key) => {
    if (params.has(key)) {
      params.delete(key);
      changed = true;
    }
  });
  if (!changed) {
    return;
  }
  const query = params.toString();
  window.history.replaceState(null, '',
    `${window.location.pathname}${query ? `?${query}` : ''}${window.location.hash}`);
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

export function readTab(): string {
  const hash = window.location.hash.replace(/^#\/?/, '');
  return ['jobs', 'audit', 'about'].includes(hash) ? hash : 'jobs';
}

export function writeTab(tab: string): void {
  const url = `${window.location.pathname}${window.location.search}#/${tab}`;
  window.history.replaceState(null, '', url);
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
