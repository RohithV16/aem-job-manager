import type { JobState } from '../api/types';

export type Range = '1h' | '6h' | '24h' | '7d' | 'all';

export interface Filters {
  scope: string;
  topics: string[];
  states: JobState[];
  q: string;
  range: Range;
  sort: string;
  order: 'asc' | 'desc';
}

export const defaultFilters: Filters = {
  scope: 'custom',
  topics: [],
  states: [],
  q: '',
  range: '24h',
  sort: 'created',
  order: 'desc',
};

const FILTER_KEYS = ['scope', 'topic', 'state', 'q', 'range', 'sort', 'order'];

export function readFilters(): Filters {
  const params = new URLSearchParams(window.location.search);
  const states = params.getAll('state').filter(isJobState);
  const range = params.get('range');
  const order = params.get('order');
  return {
    scope: params.get('scope') || defaultFilters.scope,
    topics: params.getAll('topic').filter(Boolean),
    states,
    q: params.get('q') || '',
    range: isRange(range) ? range : defaultFilters.range,
    sort: params.get('sort') || defaultFilters.sort,
    order: order === 'asc' || order === 'desc' ? order : defaultFilters.order,
  };
}

export function writeFilters(filters: Filters): void {
  const params = new URLSearchParams(window.location.search);
  FILTER_KEYS.forEach((key) => params.delete(key));
  if (filters.scope !== defaultFilters.scope) params.set('scope', filters.scope);
  if (filters.q) params.set('q', filters.q);
  if (filters.range !== defaultFilters.range) params.set('range', filters.range);
  if (filters.sort !== defaultFilters.sort) params.set('sort', filters.sort);
  if (filters.order !== defaultFilters.order) params.set('order', filters.order);
  filters.topics.forEach((topic) => params.append('topic', topic));
  filters.states.forEach((state) => params.append('state', state));
  const query = params.toString();
  const url = `${window.location.pathname}${query ? `?${query}` : ''}${window.location.hash}`;
  window.history.replaceState(null, '', url);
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
  return hash || 'jobs';
}

export function writeTab(tab: string): void {
  const url = `${window.location.pathname}${window.location.search}#/${tab}`;
  window.history.replaceState(null, '', url);
}

function isJobState(value: string): value is JobState {
  return ['ACTIVE', 'QUEUED', 'SUCCEEDED', 'FAILED', 'STOPPED'].includes(value);
}

function isRange(value: string | null): value is Range {
  return value === '1h' || value === '6h' || value === '24h' || value === '7d' || value === 'all';
}
