import {
  defaultFilters,
  filtersFromQuery,
  filtersToQuery,
  isStateFilter,
  type Filters,
  type Range,
} from './urlState';
import type { StateFilter } from '../api/types';
import { sameFilters } from './route';

/**
 * Triage views (F3.2).
 *
 * A *view* is a named filter preset. Three are built in and always available;
 * the operator can save their own, which live in this browser under the
 * instance id (two consoles on one origin do not share them). The route carries
 * the view id in `?view=` alongside the expanded filters, so a link still shows
 * the same rows for someone who has never saved that view — the id only names
 * it, the filters do the work.
 *
 * Everything except the localStorage accessors is pure and unit-tested.
 */

export interface ViewDef {
  id: string;
  name: string;
  description: string;
  builtin: boolean;
  filters: Filters;
}

export interface SavedView {
  id: string;
  name: string;
  filters: Filters;
  savedAt: number;
}

/** Same shape the route accepts for `?view=`; keeps saved ids link-safe. */
const VIEW_ID_PATTERN = /^[a-z0-9][a-z0-9-]{0,31}$/;

export const MAX_SAVED_VIEWS = 12;
export const MAX_VIEW_NAME_LENGTH = 40;

/**
 * Built-in presets. Each one keeps the *scope* of the current list when applied
 * (see `applyViewFilters`): an operator looking at one vendor's jobs who clicks
 * "Needs triage" means that vendor, not everybody.
 */
export const BUILTIN_VIEWS: readonly ViewDef[] = [
  {
    id: 'needs-triage',
    name: 'Needs triage',
    description: 'Failures from the last 7 days, newest first',
    builtin: true,
    filters: { ...defaultFilters, states: ['FAILED'], range: '7d' },
  },
  {
    id: 'running-now',
    name: 'Running now',
    description: 'Active and queued work from the last 6 hours',
    builtin: true,
    filters: { ...defaultFilters, states: ['ACTIVE', 'QUEUED'], range: '6h' },
  },
  {
    id: 'todays-failures',
    name: "Today's failures",
    description: 'Failures from the last 24 hours',
    builtin: true,
    filters: { ...defaultFilters, states: ['FAILED'], range: '24h' },
  },
];

/** The view the console lands on when the URL carries nothing at all. */
export const DEFAULT_VIEW_ID = 'needs-triage';

export const DEFAULT_VIEW: ViewDef = BUILTIN_VIEWS[0];

/** Instance-scoped, like the motion preference. */
function trimDashes(value: string): string {
  let start = 0;
  let end = value.length;
  while (start < end && value[start] === '-') start += 1;
  while (end > start && value[end - 1] === '-') end -= 1;
  return value.slice(start, end);
}

export function viewsStorageKey(instanceId: string | undefined): string {
  return `ajm.${instanceId?.trim() || 'unknown'}.views`;
}

/** Trim, collapse internal whitespace and cap the length. Returns '' for an empty name. */
export function normalizeViewName(value: string): string {
  return value.replace(/\s+/g, ' ').trim().slice(0, MAX_VIEW_NAME_LENGTH);
}

/**
 * A name that cannot be confused with a built-in or another saved view (L3). Two buttons reading
 * "Needs triage" in the bar — and two identical entries in the palette — are indistinguishable to
 * an operator, so a collision gets the smallest free numeric suffix.
 */
export function uniqueViewName(name: string, taken: readonly string[]): string {
  const clean = normalizeViewName(name);
  if (!clean) return clean;
  const used = new Set(taken.map((value) => normalizeViewName(value).toLowerCase()));
  if (!used.has(clean.toLowerCase())) return clean;
  for (let suffix = 2; suffix < 100; suffix += 1) {
    const tail = ` (${suffix})`;
    const candidate = `${clean.slice(0, MAX_VIEW_NAME_LENGTH - tail.length).trimEnd()}${tail}`;
    if (!used.has(candidate.toLowerCase())) return candidate;
  }
  return `${clean.slice(0, MAX_VIEW_NAME_LENGTH - 8).trimEnd()} (copy)`;
}

/** `Needs triage` → `needs-triage`, made unique against the ids already taken. */
export function slugViewId(name: string, taken: readonly string[] = []): string {
  // Built by splitting and trimming rather than by backtracking regexes: a view name is user input
  // and a '-' run at either end made the old patterns quadratic on a long name.
  const base = trimDashes(
    normalizeViewName(name)
      .toLowerCase()
      .split(/[^a-z0-9]/)
      .filter(Boolean)
      .join('-')
      .slice(0, 28)) || 'view';
  const safeBase = /^[0-9]/.test(base) ? `v-${base}` : base;
  if (!taken.includes(safeBase) && VIEW_ID_PATTERN.test(safeBase)) return safeBase;
  for (let suffix = 2; suffix < 100; suffix += 1) {
    const candidate = trimDashes(`${safeBase.slice(0, 30)}-${suffix}`.slice(0, 32));
    if (!taken.includes(candidate) && VIEW_ID_PATTERN.test(candidate)) return candidate;
  }
  return trimDashes(`view-${Date.now().toString(36)}`.slice(0, 32));
}

/**
 * Rebuild a `Filters` object from whatever was stored.
 *
 * Two rules, both learned the hard way:
 *  - every dimension is carried over, not a hand-picked subset (a view that drops a filter names
 *    rows it does not show);
 *  - a field missing from an older entry is "unset" and takes its default, so an old view still
 *    loads instead of crashing or silently widening.
 *
 * The final `filtersFromQuery(filtersToQuery(...))` pass is the guarantee: whatever survives is
 * exactly what the URL can express, validated by the same parser the address bar uses.
 */
function sanitizeFilters(value: unknown): Filters | null {
  if (!value || typeof value !== 'object') return null;
  const raw = value as Record<string, unknown>;
  const merged: Filters = {
    ...defaultFilters,
    scope: string(raw.scope, defaultFilters.scope),
    topics: strings(raw.topics),
    states: stateFilters(raw.states),
    rawStates: stateFilters(raw.rawStates),
    vendor: string(raw.vendor, ''),
    q: string(raw.q, ''),
    range: rangeOr(raw.range),
    from: string(raw.from, ''),
    to: string(raw.to, ''),
    site: string(raw.site, ''),
    owner: string(raw.owner, ''),
    slaOnly: raw.slaOnly === true,
    group: string(raw.group, ''),
    sort: string(raw.sort, defaultFilters.sort),
    order: raw.order === 'asc' || raw.order === 'desc' ? raw.order : defaultFilters.order,
    pageSize: typeof raw.pageSize === 'number' && Number.isFinite(raw.pageSize) && raw.pageSize > 0
      ? Math.floor(raw.pageSize)
      : 0,
    triage: string(raw.triage, ''),
  };
  return filtersFromQuery(filtersToQuery(merged));
}

function string(value: unknown, fallback: string): string {
  return typeof value === 'string' ? value : fallback;
}

function strings(value: unknown): string[] {
  return Array.isArray(value) ? value.filter((item): item is string => typeof item === 'string') : [];
}

function stateFilters(value: unknown): StateFilter[] {
  return strings(value).filter(isStateFilter);
}

function rangeOr(value: unknown): Range {
  return value === '1h' || value === '6h' || value === '24h' || value === '7d' || value === 'all'
    ? value
    : defaultFilters.range;
}

export function parseSavedViews(json: string | null | undefined): SavedView[] {
  if (!json) return [];
  let parsed: unknown;
  try {
    parsed = JSON.parse(json);
  } catch {
    return [];
  }
  if (!Array.isArray(parsed)) return [];
  const views: SavedView[] = [];
  const seen = new Set<string>();
  for (const entry of parsed) {
    if (!entry || typeof entry !== 'object') continue;
    const raw = entry as Partial<SavedView>;
    const id = typeof raw.id === 'string' ? raw.id.trim().toLowerCase() : '';
    const name = typeof raw.name === 'string' ? normalizeViewName(raw.name) : '';
    if (!VIEW_ID_PATTERN.test(id) || !name || seen.has(id)) continue;
    const filters = sanitizeFilters(raw.filters);
    if (!filters) continue;
    seen.add(id);
    views.push({
      id,
      name,
      filters,
      savedAt: typeof raw.savedAt === 'number' && Number.isFinite(raw.savedAt) ? raw.savedAt : 0,
    });
  }
  return views.slice(0, MAX_SAVED_VIEWS);
}

/** Serialise for storage; keeps the payload minimal and the shape stable. */
export function serializeSavedViews(views: readonly SavedView[]): string {
  return JSON.stringify(
    views.slice(0, MAX_SAVED_VIEWS).map(({ id, name, filters, savedAt }) => ({ id, name, filters, savedAt })),
  );
}

export function readSavedViews(instanceId: string | undefined): SavedView[] {
  try {
    return parseSavedViews(window.localStorage.getItem(viewsStorageKey(instanceId)));
  } catch {
    return [];
  }
}

export function writeSavedViews(instanceId: string | undefined, views: readonly SavedView[]): void {
  try {
    window.localStorage.setItem(viewsStorageKey(instanceId), serializeSavedViews(views));
  } catch {
    // A view that cannot be persisted is not worth breaking the console over.
  }
}

export interface SaveViewResult {
  views: SavedView[];
  view?: SavedView;
  error?: string;
}

/**
 * Save the current filters under a name. The same name updates the existing
 * view in place — "Save view" is the operator pressing save twice, not an
 * accidental duplicate they then have to clean up.
 */
export function saveView(
  existing: readonly SavedView[],
  name: string,
  filters: Filters,
  now = Date.now(),
): SaveViewResult {
  const clean = normalizeViewName(name);
  if (!clean) return { views: [...existing], error: 'Give the view a name.' };
  const duplicate = existing.find((view) => view.name.toLowerCase() === clean.toLowerCase());
  if (duplicate) {
    const updated: SavedView = { ...duplicate, name: clean, filters: { ...filters }, savedAt: now };
    return { views: existing.map((view) => (view.id === duplicate.id ? updated : view)), view: updated };
  }
  if (existing.length >= MAX_SAVED_VIEWS) {
    return { views: [...existing], error: `Delete a view first — this browser holds ${MAX_SAVED_VIEWS}.` };
  }
  // L3: the label has to be unique, not just the id. A view may not shadow a built-in name.
  const unique = uniqueViewName(clean, [
    ...BUILTIN_VIEWS.map((view) => view.name),
    ...existing.map((view) => view.name),
  ]);
  const id = slugViewId(unique, [...BUILTIN_VIEWS.map((view) => view.id), ...existing.map((view) => view.id)]);
  const view: SavedView = { id, name: unique, filters: { ...filters }, savedAt: now };
  return { views: [...existing, view], view };
}

export function removeSavedView(views: readonly SavedView[], id: string): SavedView[] {
  return views.filter((view) => view.id !== id);
}

export function allViews(saved: readonly SavedView[]): ViewDef[] {
  return [
    ...BUILTIN_VIEWS,
    ...saved.map((view) => ({
      id: view.id,
      name: view.name,
      description: 'Saved view · this browser',
      builtin: false,
      filters: view.filters,
    })),
  ];
}

export function findView(id: string | null | undefined, saved: readonly SavedView[]): ViewDef | undefined {
  if (!id) return undefined;
  return allViews(saved).find((view) => view.id === id);
}

/**
 * Apply a view's filters.
 *
 * A **built-in** preset decides the states, range and sort but keeps the list's scope and topic
 * set: an operator looking at one vendor's jobs who clicks "Needs triage" means that vendor.
 *
 * A **saved** view stores every filter dimension it was saved with — scope and topics included —
 * and restores them all. Overwriting those two with the current values left two of the seven
 * dimensions silently dead (M3), so a view that dropped a filter was a lie.
 */
export function applyViewFilters(view: ViewDef, current: Filters): Filters {
  if (view.builtin) return { ...view.filters, scope: current.scope, topics: current.topics };
  return { ...view.filters };
}

/** True when the current filters are exactly what this view describes. */
export function viewIsActive(view: ViewDef, filters: Filters): boolean {
  return sameFilters(applyViewFilters(view, filters), filters);
}

/** Is the URL carrying nothing that a default view would overwrite? */
export function filtersArePristine(filters: Filters): boolean {
  return sameFilters(filters, defaultFilters);
}
