import { useCallback, useEffect, useRef, useState } from 'react';
import {
  FILTER_KEYS, defaultFilters, filtersToQuery, legacyFiltersFromUrl, readFilters, writeFilters,
  type Filters,
} from './urlState';
import { VIEW_KEY, readStored, writeStored } from './storage';

/**
 * The route (F3.1).
 *
 * One object owns every piece of navigation state the console has: the tab, the
 * job filters, the open job and a named triage view. It is read from the address
 * bar on load, kept in sync on `popstate`, and written back with `pushState` for a
 * deliberate move that changes the address bar (open a job, switch tab) and
 * `replaceState` for everything else — a filter change rewrites the current entry,
 * because filters are stored and the URL would not change (see docs/console-state.md).
 *
 * URL contract:
 *   `?scope=&topic=&state=&q=&range=&sort=&order=`   filters (defaults omitted)
 *   `?job=<encoded job id>`                          the open job
 *   `?view=<name>`                                   a triage view (F3.2)
 *   `#/audit`, `#/about`                             the tab (omitted for jobs)
 *
 * Unknown values never throw: an unreadable tab is `jobs`, an unreadable view or
 * job id is `null`, and an unreadable filter falls back to its default (that is
 * `parseFilters`' contract in `urlState.ts`). Everything below that touches the
 * browser is a thin wrapper, so the pure half is unit-tested in `test/route.test.ts`.
 */

export const TABS = ['jobs', 'audit', 'about', 'admin'] as const;
export type Tab = (typeof TABS)[number];
export const DEFAULT_TAB: Tab = 'jobs';

export const JOB_PARAM = 'job';
export const VIEW_PARAM = 'view';

/** Longest job id we will accept from a link. Real ids are UUIDs or short paths. */
export const MAX_JOB_ID_LENGTH = 200;

/** `dashboards`-style view names: lowercase, digits and dashes, so the URL stays clean. */
const VIEW_PATTERN = /^[a-z0-9][a-z0-9-]{0,31}$/;

/** Estimate per row in px; `JobTable` stamps the same value on the virtualizer. */
export const ROW_HEIGHT = 56;

export const JOB_LIST_TITLE = 'Jobs · AEM Job Manager';

export interface RouteState {
  tab: Tab;
  filters: Filters;
  jobId: string | null;
  view: string | null;
}

export const defaultRoute: RouteState = {
  tab: DEFAULT_TAB,
  filters: defaultFilters,
  jobId: null,
  view: null,
};

/* ── normalisers ───────────────────────────────────────────────────────────── */

export function normalizeTab(value: string | null | undefined): Tab {
  const raw = (value ?? '').replace(/^#?\/?/, '').trim().toLowerCase();
  return (TABS as readonly string[]).includes(raw) ? (raw as Tab) : DEFAULT_TAB;
}

/**
 * A job id arrives from a link, so it is untrusted: trim it, reject control
 * characters and anything absurdly long. There is no whitelist of characters —
 * Sling ids can carry `/` and `:` — the URL layer percent-encodes whatever is left.
 */
export function normalizeJobId(value: string | null | undefined): string | null {
  if (typeof value !== 'string') return null;
  const id = value.trim();
  if (!id || id.length > MAX_JOB_ID_LENGTH) return null;
  if (/[\u0000-\u001f\u007f]/.test(id)) return null;
  return id;
}

export function normalizeView(value: string | null | undefined): string | null {
  if (typeof value !== 'string') return null;
  const view = value.trim().toLowerCase();
  return VIEW_PATTERN.test(view) ? view : null;
}

/* ── serialise / parse ─────────────────────────────────────────────────────── */

function tabFromHash(hash: string): string {
  return (hash || '').replace(/^#\/?/, '');
}

/**
 * Read a route out of a `search` + `hash` pair. Pure: the caller passes
 * `window.location.search` / `window.location.hash` (or a fixture).
 *
 * Filters and the triage view come from storage — the address bar carries the open job and, for a
 * link written before that move, the filters it was created with. A link wins over stored state,
 * because someone who pasted it asked for exactly that view.
 */
export function parseRoute(search: string, hash = ''): RouteState {
  const params = new URLSearchParams(search.startsWith('?') ? search.slice(1) : search);
  return {
    tab: normalizeTab(tabFromHash(hash)),
    filters: legacyFiltersFromUrl(search) ?? readFilters(),
    // Decoded exactly once, by `URLSearchParams` itself. Adding a `decodeURIComponent` here would
    // be a second pass and would turn a `%2F` that belongs to an id into a path separator.
    jobId: normalizeJobId(params.get(JOB_PARAM)),
    view: normalizeView(params.get(VIEW_PARAM)) ?? readStoredView(),
  };
}

/**
 * Adopt a legacy link once: persist what it asked for, then take those parameters out of the
 * address bar so the URL contract holds from the next render on. Safe to call on every load — with
 * nothing to adopt it does nothing.
 */
export function adoptStoredState(search = window.location.search,
                                 hash = window.location.hash): RouteState {
  const params = new URLSearchParams(search.startsWith('?') ? search.slice(1) : search);
  const legacyFilters = legacyFiltersFromUrl(search);
  if (legacyFilters) {
    writeFilters(legacyFilters);          // persists, and strips the filter parameters
  }
  const urlView = normalizeView(params.get(VIEW_PARAM));
  if (urlView) {
    writeStored(VIEW_KEY, urlView);
    dropFromUrl(VIEW_PARAM);
  }
  canonicalizeJobParam();
  return parseRoute(search, hash);
}

/**
 * Rewrite the job parameter into its canonical encoding. A link can spell the id raw
 * (`?job=2026/12/13/…`) or in the form encoding (`+` for a space); both resolve, but the address
 * bar should hold the one form that survives a copy and a reload, so the entry is rewritten in
 * place. A canonical link is left alone — no redundant history write.
 */
function canonicalizeJobParam(): void {
  const params = new URLSearchParams(window.location.search);
  const jobId = normalizeJobId(params.get(JOB_PARAM));
  if (!jobId) {
    return;
  }
  params.delete(JOB_PARAM);
  const kept = params.toString();
  const search = `?${kept ? `${kept}&` : ''}${JOB_PARAM}=${encodeJobId(jobId)}`;
  if (search === window.location.search) {
    return;
  }
  window.history.replaceState(null, '',
    `${window.location.pathname}${search}${window.location.hash}`);
}

function dropFromUrl(name: string): void {
  const params = new URLSearchParams(window.location.search);
  if (!params.has(name)) {
    return;
  }
  params.delete(name);
  const query = params.toString();
  window.history.replaceState(null, '',
    `${window.location.pathname}${query ? `?${query}` : ''}${window.location.hash}`);
}

/** The selected triage view, or null when none is stored or the value is unreadable. */
export function readStoredView(): string | null {
  const stored = readStored<unknown>(VIEW_KEY);
  return normalizeView(typeof stored === 'string' ? stored : null);
}

/**
 * Percent-encode a job id for the address bar, so it stays one opaque parameter value.
 *
 * `encodeURIComponent` rather than `URLSearchParams`, because `URLSearchParams` writes the form
 * encoding: a space becomes `+`, and `+` is also a legal character in an id — the two are then
 * indistinguishable once anything (an email client, a chat app, a ticket) treats `+` literally.
 * Slashes (`2026/12/13/13-01-34_153`) have to become `%2F` either way: a raw one would end the
 * value for every consumer that splits the query string itself.
 */
export function encodeJobId(id: string): string {
  return encodeURIComponent(id);
}

/**
 * Write a route back to a query string, replacing only the parameters the console owns. `base` is
 * the current search, so unrelated parameters — `mock` — survive a filter change or a job open.
 * Returns `?…` or `''` when everything is default.
 *
 * The console's own state is not in here on purpose: filters and the triage view live in
 * `localStorage` (see `lib/storage.ts`), and the address bar keeps the open job. Motion is not a
 * preference at all — it follows `prefers-reduced-motion` (`lib/motion.ts`).
 */
export function serializeRoute(route: RouteState, base = ''): string {
  const params = new URLSearchParams(base.startsWith('?') ? base.slice(1) : base);
  FILTER_KEYS.forEach((key) => params.delete(key));
  params.delete(JOB_PARAM);
  params.delete(VIEW_PARAM);
  // A link written when motion was still a preference may carry a `motion` parameter. It is no
  // longer read, so drop it rather than let a dead parameter ride along (`stripFiltersFromUrl`
  // does the same).
  params.delete('motion');
  const jobId = normalizeJobId(route.jobId);
  const kept = params.toString();
  // The job id is appended by hand so it keeps `encodeJobId`'s encoding instead of the form
  // encoding `toString()` would apply to it.
  const query = jobId ? `${kept ? `${kept}&` : ''}${JOB_PARAM}=${encodeJobId(jobId)}` : kept;
  return query ? `?${query}` : '';
}

export function hashForTab(tab: Tab): string {
  return tab === DEFAULT_TAB ? '' : `#/${tab}`;
}

/** The address-bar value for a route. */
export function routeUrl(pathname: string, route: RouteState, base = ''): string {
  return `${pathname}${serializeRoute(route, base)}${hashForTab(route.tab)}`;
}

/* ── equality (used to skip redundant history writes) ──────────────────────── */

/**
 * Two filter states are equal when they serialise to the same query. Comparing the serialised form
 * means a dimension added to `Filters` cannot be forgotten here — the old hand-written field list
 * was the reason a new filter could change the table but not count as a change.
 */
export function sameFilters(a: Filters, b: Filters): boolean {
  return filtersToQuery(a) === filtersToQuery(b);
}

/** True when two filter states differ only in the free-text query — i.e. typing. */
export function filtersEqualExceptQuery(a: Filters, b: Filters): boolean {
  return sameFilters({ ...a, q: '' }, { ...b, q: '' });
}

export function sameRoute(a: RouteState, b: RouteState): boolean {
  return a.tab === b.tab && a.jobId === b.jobId && a.view === b.view && sameFilters(a.filters, b.filters);
}

/* ── the return contract (scroll + focus) ──────────────────────────────────── */

export interface TableReturn {
  /** The row the user opened, if it came from the table. */
  jobId: string | null;
  /** Its index in the list at the moment it was opened. */
  index: number;
  /** `scrollTop` of the table viewport at the moment it was opened. */
  scrollTop: number;
}

/** Where the table scroller has to sit for row `index` to be at the top is not modelled here:
 *  the virtualizer owns the offset (`scrollToIndex`), and a second copy of the arithmetic was a
 *  maintenance trap (L4). */

export function captureTableReturn(jobId: string | null, index: number, scrollTop: number): TableReturn {
  return {
    jobId: normalizeJobId(jobId),
    index: Math.max(0, Math.floor(index)),
    scrollTop: Math.max(0, Math.round(scrollTop)),
  };
}

export type ReturnFocus = { kind: 'row'; jobId: string } | { kind: 'table' };

/**
 * Focus goes back to the row the user opened when it is still on screen; when the
 * row is gone (filter changed, job expired, window moved on) it goes to the table
 * itself, so keyboard focus never lands back on `<body>`.
 */
export function returnFocusTarget(state: TableReturn | null, visibleIds: readonly string[]): ReturnFocus {
  if (state?.jobId && visibleIds.includes(state.jobId)) return { kind: 'row', jobId: state.jobId };
  return { kind: 'table' };
}

export function jobDocumentTitle(topicLabel: string | null | undefined): string {
  const label = topicLabel?.trim();
  return label ? `${label} · AEM Job Manager` : JOB_LIST_TITLE;
}

/* ── the controller ────────────────────────────────────────────────────────── */

export interface RouteController {
  route: RouteState;
  /** A deliberate move: pushes a history entry. */
  navigate: (next: RouteState) => void;
  /** Typing: rewrites the current entry instead of adding one. */
  replace: (next: RouteState) => void;
  setTab: (tab: string) => void;
  setFilters: (filters: Filters, options?: { replace?: boolean }) => void;
  setView: (view: string | null) => void;
  /**
   * Apply a named view: its filters and its id land in **one** history entry, so Back
   * returns to the list the operator left instead of stepping through the preset.
   */
  applyView: (filters: Filters, view: string | null, options?: { replace?: boolean }) => void;
  openJob: (jobId: string) => void;
  closeJob: () => void;
}

/**
 * Reads the route once, then owns it: every mutation updates React state *and* the
 * address bar, and `popstate` copies the address bar back into state. `hashchange`
 * is listened to as well so a hand-edited `#/audit` is honoured.
 */
export function useRoute(initial?: RouteState): RouteController {
  const [route, setRoute] = useState<RouteState>(
    () => initial ?? parseRoute(window.location.search, window.location.hash),
  );
  const routeRef = useRef(route);
  routeRef.current = route;
  /** True while the current history entry was pushed by `openJob` in this document. */
  const openedInApp = useRef(false);

  const commit = useCallback((next: RouteState, mode: 'push' | 'replace') => {
    const current = routeRef.current;
    if (sameRoute(current, next)) return;
    routeRef.current = next;
    setRoute(next);
    // Persist first: the console's state lives in storage, so a reload must land here even if the
    // history write below is refused (e.g. a sandboxed frame).
    writeFilters(next.filters);
    writeStored(VIEW_KEY, next.view);
    const url = routeUrl(window.location.pathname, next, window.location.search);
    if (mode === 'push') window.history.pushState({ ajmRoute: true }, '', url);
    else window.history.replaceState({ ajmRoute: true }, '', url);
  }, []);

  useEffect(() => {
    // One-time: adopt a link written before state moved to storage, then drop those parameters.
    adoptStoredState();
  }, []);

  useEffect(() => {
    const sync = () => {
      const next = parseRoute(window.location.search, window.location.hash);
      if (!next.jobId) openedInApp.current = false;
      if (sameRoute(routeRef.current, next)) return;
      routeRef.current = next;
      setRoute(next);
    };
    window.addEventListener('popstate', sync);
    window.addEventListener('hashchange', sync);
    return () => {
      window.removeEventListener('popstate', sync);
      window.removeEventListener('hashchange', sync);
    };
  }, []);

  const navigate = useCallback((next: RouteState) => commit(next, 'push'), [commit]);
  const replace = useCallback((next: RouteState) => commit(next, 'replace'), [commit]);

  const setTab = useCallback(
    (tab: string) => {
      const current = routeRef.current;
      const next = normalizeTab(tab);
      // Leaving the jobs tab closes the open job: the URL never claims to show a
      // detail the current tab is not rendering.
      commit({ ...current, tab: next, jobId: next === DEFAULT_TAB ? current.jobId : null }, 'push');
    },
    [commit],
  );

  const setFilters = useCallback(
    (filters: Filters, options?: { replace?: boolean }) => {
      commit({ ...routeRef.current, filters }, options?.replace ? 'replace' : 'push');
    },
    [commit],
  );

  const setView = useCallback(
    // The view name lives in storage, so the address bar does not change: a pushed entry would be a
    // Back step that re-renders the same view. Same reason as a filter change.
    (view: string | null) => commit({ ...routeRef.current, view: normalizeView(view) }, 'replace'),
    [commit],
  );

  const applyView = useCallback(
    (filters: Filters, view: string | null, options?: { replace?: boolean }) => {
      // Filters and the view name are both stored, not in the URL, so applying a view modifies no
      // address and must not push an entry: Back has to leave the view, not step through presets.
      const replace = options?.replace ?? true;
      commit(
        { ...routeRef.current, filters, view: normalizeView(view) },
        replace ? 'replace' : 'push',
      );
    },
    [commit],
  );

  const openJob = useCallback(
    (jobId: string) => {
      const id = normalizeJobId(jobId);
      if (!id) return;
      openedInApp.current = true;
      commit({ ...routeRef.current, jobId: id, tab: DEFAULT_TAB }, 'push');
    },
    [commit],
  );

  const closeJob = useCallback(() => {
    // Back to the list. When this document is the one that pushed the job entry,
    // step the history back so the stack does not grow (and Forward re-opens the
    // job, which is what Forward means). A job opened from a pasted link has no
    // such entry — closing it rewrites the current one instead, so Back still
    // leaves the console instead of bouncing between two list URLs.
    if (openedInApp.current) {
      openedInApp.current = false;
      window.history.back();
      return;
    }
    commit({ ...routeRef.current, jobId: null }, 'replace');
  }, [commit]);

  return { route, navigate, replace, setTab, setFilters, setView, applyView, openJob, closeJob };
}
