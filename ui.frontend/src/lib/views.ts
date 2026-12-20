import { coerceFilters, defaultFilters, type Filters } from './urlState';
import type { SharedView } from '../api/types';
import { sameFilters } from './route';

/**
 * Triage views (F3.2, Gap #2).
 *
 * A *view* is a named filter preset. Three are built in and always available; the team's shared
 * views live in the repository (`/conf/aem-job-manager/views`). The route carries the view id in
 * `?view=` alongside the expanded filters, so a link still shows the same rows for someone who has
 * never saved that view — the id only names it, the filters do the work.
 *
 * Everything here is pure and unit-tested.
 */

export interface ViewDef {
  id: string;
  name: string;
  description: string;
  builtin: boolean;
  /** Where a non-built-in view lives. Every saved view is the team-wide store. */
  kind?: 'shared';
  /**
   * The operator who saved a shared view, as the store recorded it (`SharedView.createdBy`). It is
   * what the endpoint compares against the caller before it lets a view be replaced or removed.
   */
  createdBy?: string | null;
  filters: Filters;
}

/** Same shape the route accepts for `?view=`; keeps saved ids link-safe. */
const VIEW_ID_PATTERN = /^[a-z0-9][a-z0-9-]{0,31}$/;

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

function trimDashes(value: string): string {
  let start = 0;
  let end = value.length;
  while (start < end && value[start] === '-') start += 1;
  while (end > start && value[end - 1] === '-') end -= 1;
  return value.slice(start, end);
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
    const tail = `-${suffix}`;
    const candidate = trimDashes(`${safeBase.slice(0, 32 - tail.length)}${tail}`);
    if (!taken.includes(candidate) && VIEW_ID_PATTERN.test(candidate)) return candidate;
  }
  return trimDashes(`view-${Date.now().toString(36)}`.slice(0, 32));
}

/**
 * A shared view's stored filter string as filters.
 *
 * The server keeps the payload as the serialised filter object, so this reuses `coerceFilters` —
 * the same validator a link goes through. A payload that cannot be parsed is the pristine default
 * rather than an exception: one bad record must not empty the bar.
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

/** Built-in presets followed by the team's shared views. */
export function allViews(team: readonly ViewDef[] = []): ViewDef[] {
  return [...BUILTIN_VIEWS, ...team];
}

export function findView(id: string | null | undefined,
                         team: readonly ViewDef[] = []): ViewDef | undefined {
  if (!id) return undefined;
  return allViews(team).find((view) => view.id === id);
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
 * administrator (`canViewAudit` is that signal here) may remove another operator's.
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
  if (!view.createdBy) return false;
  return Boolean(caller.currentUserId) && view.createdBy === caller.currentUserId;
}

/** Editing a shared view follows the same ownership gate as removing one. */
export function canEditView(
  view: ViewDef,
  caller: { canSave: boolean; currentUserId?: string | null; isAdmin?: boolean },
): boolean {
  return canDeleteView(view, caller);
}
