import {
  coerceFilters,
  defaultFilters,
  filtersFromQuery,
  filtersToQuery,
  isStateFilter,
  type Filters,
  type Range,
} from './urlState';
import type { SharedView, StateFilter } from '../api/types';
import { sameFilters } from './route';

/**
 * Triage views (F3.2, Gap #2).
 *
 * A *view* is a named filter preset. Three are built in and always available; the team's shared
 * views live in the repository (`/conf/aem-job-manager/views`) and this browser's personal views
 * live under the instance id in `localStorage`. The route carries the view id in `?view=` alongside
 * the expanded filters, so a link still shows the same rows for someone who has never saved that
 * view — the id only names it, the filters do the work.
 *
 * Everything except the localStorage accessors is pure and unit-tested.
 */

export interface ViewDef {
  id: string;
  name: string;
  description: string;
  builtin: boolean;
  /**
   * Where a non-built-in view lives: `shared` is the team-wide store, `personal` is this browser.
   * The bar says which, because "where did my view go" is a different question on another machine.
   */
  kind?: 'shared' | 'personal';
  /**
   * The operator who saved a shared view, as the store recorded it (`SharedView.createdBy`). It is
   * what the endpoint compares against the caller before it lets a view be replaced or removed.
   */
  createdBy?: string | null;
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
 * (see `applyViewFilters`): an operator looking at one scope's jobs who clicks
 * "Needs triage" means that scope, not everybody.
 *
 * None of them is applied on arrival: a URL with no filters stays that way, so the
 * console never pre-selects `state=FAILED&range=7d` before the operator asks for it.
 */
export const BUILTIN_VIEWS: readonly ViewDef[] = [
  {
    id: 'needs-triage',
    name: 'Needs triage',
    description: 'Failures from the last 7 days, newest first',
    builtin: true,
    filters: { ...defaultFilters, states: ['FAILED'], range: '7d', sort: 'created', order: 'desc' },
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
  const safeBase = /^\d/.test(base) ? `v-${base}` : base;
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

function parseSavedViewEntry(entry: unknown, seen: Set<string>): SavedView | null {
  if (!entry || typeof entry !== 'object') return null;
  const raw = entry as Partial<SavedView>;
  const id = typeof raw.id === 'string' ? raw.id.trim().toLowerCase() : '';
  const name = typeof raw.name === 'string' ? normalizeViewName(raw.name) : '';
  if (!VIEW_ID_PATTERN.test(id) || !name || seen.has(id)) return null;
  const filters = sanitizeFilters(raw.filters);
  if (!filters) return null;
  seen.add(id);
  return {
    id,
    name,
    filters,
    savedAt: typeof raw.savedAt === 'number' && Number.isFinite(raw.savedAt) ? raw.savedAt : 0,
  };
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
    const view = parseSavedViewEntry(entry, seen);
    if (view) views.push(view);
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

/**
 * A shared view's stored filter string as filters.
 *
 * The server keeps the payload as the serialised filter object, so this reuses `coerceFilters` —
 * the same validator a stored personal view and a link go through. A payload that cannot be parsed
 * is the pristine default rather than an exception: one bad record must not empty the bar.
 */
export function parseSharedFilters(json: string | null | undefined): Filters {
  if (!json) return defaultFilters;
  try {
    return coerceFilters(JSON.parse(json));
  } catch {
    return defaultFilters;
  }
}

/** The team's shared views as bar entries. Ids the route could not carry are dropped. */
export function sharedViewDefs(views: readonly SharedView[] | undefined): ViewDef[] {
  if (!Array.isArray(views)) return [];
  return views
    .filter((view) => view && typeof view.id === 'string' && VIEW_ID_PATTERN.test(view.id))
    .map((view) => ({
      id: view.id,
      name: normalizeViewName(typeof view.name === 'string' ? view.name : '') || view.id,
      description: view.createdBy
        ? `Shared view · saved by ${view.createdBy}`
        : 'Shared view · saved for this instance',
      builtin: false,
      kind: 'shared' as const,
      createdBy: view.createdBy ?? null,
      filters: parseSharedFilters(view.filters),
    }));
}

/**
 * Built-in presets, then the team's shared views, then this browser's personal ones.
 *
 * A personal view whose id or name is already taken by a shared one is dropped: two buttons reading
 * the same thing in one bar are indistinguishable to an operator, and the shared record is the one
 * the rest of the team sees.
 */
export function allViews(saved: readonly SavedView[], team: readonly ViewDef[] = []): ViewDef[] {
  const takenIds = new Set([...BUILTIN_VIEWS, ...team].map((view) => view.id));
  const takenNames = new Set([...BUILTIN_VIEWS, ...team]
    .map((view) => view.name.trim().toLowerCase()));
  const personal = saved.filter((view) => !takenIds.has(view.id)
    && !takenNames.has(normalizeViewName(view.name).toLowerCase()));
  return [
    ...BUILTIN_VIEWS,
    ...team,
    ...personal.map((view) => ({
      id: view.id,
      name: view.name,
      description: 'Saved view · this browser',
      builtin: false,
      kind: 'personal' as const,
      filters: view.filters,
    })),
  ];
}

export function findView(id: string | null | undefined, saved: readonly SavedView[],
                         team: readonly ViewDef[] = []): ViewDef | undefined {
  if (!id) return undefined;
  return allViews(saved, team).find((view) => view.id === id);
}

/**
 * Apply a view's filters.
 *
 * A **built-in** preset decides the states, range and sort but keeps the list's scope and topic
 * set: an operator looking at one scope's jobs who clicks "Needs triage" means that scope.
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

/**
 * May this caller remove this view?
 *
 * Three gates, in the order `ViewsServlet` applies them: a built-in has no record to remove; a
 * caller who may not save may not delete; and a shared view belongs to whoever saved it — only an
 * administrator (`canViewAudit` is that signal here) may remove another operator's. A personal view
 * is this browser's own file, so it needs no ownership check.
 *
 * Rendering a Delete the endpoint would refuse made the bar an invitation to a 403, and a viewer had
 * no way to know the button was never meant for them.
 */
export function canDeleteView(
  view: ViewDef,
  caller: { canSave: boolean; currentUserId?: string | null; isAdmin?: boolean },
): boolean {
  if (view.builtin || !caller.canSave) return false;
  if (caller.isAdmin) return true;
  if (view.kind !== 'shared') return true;
  if (!view.createdBy) return false;
  return Boolean(caller.currentUserId) && view.createdBy === caller.currentUserId;
}
