import { useCallback, useEffect, useRef, useState } from 'react';
import {
  FILTER_KEYS, defaultFilters, filtersToQuery, parseFilters, readFilters, readTab, writeFilters,
  writeTab, type Filters,
} from './urlState';
import { VIEW_KEY, readStored, writeStored } from './storage';

/**
 * The route (F3.1, G6.1).
 *
 * One object owns every piece of navigation state the console has: the tab, the
 * job filters, the open job and a named triage view.
 *
 * **Only the job id is a query parameter — and the URL carries nothing else.** A link exists to hand a
 * colleague one job (`?job=<encoded id>`), which is the only state worth putting in an address bar.
 * The tab, the filters and the selected view are console state: they live in `localStorage` and in
 * React state, never in the URL (not even as a `#/tab` fragment), so a pasted link means exactly one
 * thing — "open this job" — and cannot carry somebody else's screen.
 *
 * Any filter, `view` or `#/tab` found in an incoming URL is legacy (it was written by an earlier
 * release) and is folded into console state once on load rather than honoured on every navigation.
 *
 * URL contract:
 *   `?job=<encoded job id>`   the open job — the only thing in the URL
 *
 * Unknown values never throw: an unreadable tab is `jobs`, an unreadable job id is `null`, and an
 * unreadable filter falls back to its default (that is `parseFilters`' contract in `urlState.ts`).
 * Everything below that touches the browser is a thin wrapper, so the pure half is unit-tested in
 * `test/route.test.ts`.
 */

export const TABS = ['jobs', 'trigger', 'audit', 'about', 'admin'] as const;
export type Tab = (typeof TABS)[number];
export const DEFAULT_TAB: Tab = 'jobs';

export const JOB_PARAM = 'job';
export const VIEW_PARAM = 'view';

function trimTrailingSlashes(value: string): string {
  let end = value.length;
  while (end > 0 && value.codePointAt(end - 1) === 47) end -= 1;
  return value.slice(0, end);
}

function appendJobParam(kept: string, jobId: string | null): string {
  if (!jobId) return kept;
  const separator = kept ? '&' : '';
  const encodedJobId = encodeJobId(jobId);
  return `${kept}${separator}${JOB_PARAM}=${encodedJobId}`;
}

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
 * Sling ids can carry `/` and `:` — the URL layer encodes query delimiters and
 * leaves the slashes readable.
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
 * Read a route out of the address bar. The search string contributes exactly one thing — the job id.
 *
 * The tab, the filters and the view are console state: they come from storage on a fresh load and
 * from the caller's current state on a history step (`options`), never from the URL. That is what
 * keeps a pasted link from carrying somebody else's screen, and what keeps Back from resurrecting a
 * tab or a filter the operator has since changed.
 *
 * `fromHistory` marks a `popstate` entry: the tab, filters and view in `options` are the ones already
 * on screen and are preserved, because stepping through history moves between places (a job) — not
 * between console states that were never entries to begin with.
 */
export function parseRoute(
  search: string,
  options: { fromHistory?: boolean; tab?: string; filters?: Filters; view?: string | null } = {},
): RouteState {
  const params = new URLSearchParams(search.startsWith('?') ? search.slice(1) : search);
  const jobId = normalizeJobId(params.get(JOB_PARAM));
  const requestedTab = options.tab !== undefined ? normalizeTab(options.tab) : normalizeTab(readTab());
  return {
    // An open job is a place of its own: it only exists on the jobs tab, even when a previous
    // visit left a different tab in storage (or a history step carries one).
    tab: jobId !== null ? DEFAULT_TAB : requestedTab,
    filters: options.filters ? { ...options.filters } : readFilters(),
    // Decoded exactly once, by `URLSearchParams` itself. Adding a `decodeURIComponent` here would
    // be a second pass and would turn a `%2F` that belongs to an id into a path separator.
    jobId,
    view: options.view !== undefined ? normalizeView(options.view) : readStoredView(),
  };
}

/**
 * Normalise the incoming address bar once, on load: strip the legacy filter/`view`/`motion`
 * parameters and the `#/tab` fragment (console state now), and put the job id in its canonical
 * encoding. A tab named by the fragment is migrated into storage, so an old `#/audit` bookmark still
 * opens the trail.
 *
 * Everything happens in a single `replaceState`, so an old bookmark converges on the current contract
 * without a visible history entry. A URL that is already clean is left untouched — no redundant write.
 */
export function adoptStoredState(search = window.location.search,
                                 hash = window.location.hash): RouteState {
  const params = new URLSearchParams(search.startsWith('?') ? search.slice(1) : search);
  // Legacy filter parameters are migrated once into console state before being stripped, so an
  // old bookmark's filters are not silently lost.
  const hasLegacyFilters = FILTER_KEYS.some((key) => params.has(key));
  const legacyFilters = hasLegacyFilters ? parseFilters(params) : null;
  FILTER_KEYS.forEach((key) => params.delete(key));
  params.delete(VIEW_PARAM);
  // `motion` follows the OS, not a parameter; a link written under the old contract loses it.
  params.delete('motion');
  const hashTab = trimTrailingSlashes(tabFromHash(hash)).trim().toLowerCase();
  const hasLegacyTab = (TABS as readonly string[]).includes(hashTab);
  const legacyTab = hasLegacyTab ? (hashTab as Tab) : DEFAULT_TAB;
  // A named `#/jobs` is a deliberate migration too, not "no fragment": it has to overwrite whatever
  // tab this browser last stored, and the caller must still land on jobs even if storage refuses.
  if (hasLegacyTab) {
    writeTab(legacyTab);
  }
  if (legacyFilters) {
    writeFilters(legacyFilters);
  }
  const jobId = normalizeJobId(params.get(JOB_PARAM));
  params.delete(JOB_PARAM);
  const kept = params.toString();
  const job = appendJobParam(kept, jobId);
  const nextSearch = job ? `?${job}` : '';
  if (nextSearch !== search || hash) {
    window.history.replaceState(null, '',
      `${window.location.pathname}${nextSearch}`);
  }
  const parsed = parseRoute(window.location.search);
  return hasLegacyTab && parsed.jobId === null ? { ...parsed, tab: legacyTab } : parsed;
}

/** The selected triage view, or null when none is stored or the value is unreadable. */
export function readStoredView(): string | null {
  const stored = readStored<unknown>(VIEW_KEY);
  return normalizeView(typeof stored === 'string' ? stored : null);
}

/**
 * Encode a job id for the address bar, so it stays one parameter value while remaining readable.
 *
 * `encodeURIComponent` rather than `URLSearchParams`, because `URLSearchParams` writes the form
 * encoding: a space becomes `+`, and `+` is also a legal character in an id — the two are then
 * indistinguishable once anything (an email client, a chat app, a ticket) treats `+` literally.
 * Slashes (`2026/12/13/13-01-34_153`) stay raw: Sling job ids are date paths, and `%2F` in the
 * address bar is unreadable. Query delimiters (`+`, `&`, `=`, `#`, spaces) remain encoded.
 */
export function encodeJobId(id: string): string {
  return encodeURIComponent(id).replaceAll('%2F', '/');
}

/**
 * Write a route back to a query string. The console owns exactly one parameter — `job` — so
 * everything else in `base` is preserved as-is (`mock` survives) and the legacy filter/`view`
 * parameters are dropped.
 *
 * Filters and the view are deliberately absent: a URL is a link to a job, and console state belongs
 * to the console (see the docblock). Returns `?…` or `''` when there is no open job.
 */
export function serializeRoute(route: RouteState, base = ''): string {
  const params = new URLSearchParams(base.startsWith('?') ? base.slice(1) : base);
  FILTER_KEYS.forEach((key) => params.delete(key));
  params.delete(JOB_PARAM);
  params.delete(VIEW_PARAM);
  params.delete('motion');
  const jobId = normalizeJobId(route.jobId);
  const kept = params.toString();
  // The job id is appended by hand so it keeps `encodeJobId`'s encoding instead of the form
  // encoding `toString()` would apply to it.
  const query = appendJobParam(kept, jobId);
  return query ? `?${query}` : '';
}

/** The address-bar value for a route: a job id, or nothing. The tab is console state. */
export function routeUrl(pathname: string, route: RouteState, base = ''): string {
  return `${pathname}${serializeRoute(route, base)}`;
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
    () => initial ?? adoptStoredState(),
  );
  const routeRef = useRef(route);
  routeRef.current = route;

  const commit = useCallback((next: RouteState, mode: 'push' | 'replace') => {
    const current = routeRef.current;
    if (sameRoute(current, next)) return;
    routeRef.current = next;
    setRoute(next);
    // Console state first: tab, filters and the view are persisted, never written to the address bar.
    // Both writes are best-effort; a refused storage write must not stop the state update above.
    writeTab(next.tab);
    writeFilters(next.filters);
    writeStored(VIEW_KEY, next.view);
    // The URL describes one place — the open job. Nothing else changes it, so a tab, a filter or a
    // view change writes no history entry at all.
    if (current.jobId === next.jobId) return;
    const url = routeUrl(window.location.pathname, next, window.location.search);
    if (mode === 'push') window.history.pushState({ ajmRoute: true }, '', url);
    else window.history.replaceState({ ajmRoute: true }, '', url);
  }, []);

  useEffect(() => {
    // One-time legacy migration is done by the initial state (`adoptStoredState`). A hand-edited
    // `#/audit` after load is still honoured via `hashchange`, and the fragment is stripped.
    const onHashChange = () => {
      if (!window.location.hash) return;
      const raw = trimTrailingSlashes(tabFromHash(window.location.hash)).toLowerCase();
      if (!(TABS as readonly string[]).includes(raw)) return;
      const legacyTab = raw as Tab;
      const current = routeRef.current;
      const next: RouteState = {
        ...current,
        tab: legacyTab,
        jobId: legacyTab === DEFAULT_TAB ? current.jobId : null,
      };
      commit(next, 'replace');
      if (window.location.hash) {
        window.history.replaceState(null, '',
          `${window.location.pathname}${window.location.search}`);
      }
    };
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, [commit]);

  useEffect(() => {
    const sync = () => {
      // A history step moves between places — the open job. The tab, filters and view are console
      // state and stay exactly as they are on screen.
      const current = routeRef.current;
      const next = parseRoute(window.location.search, {
        fromHistory: true,
        tab: current.tab,
        filters: current.filters,
        view: current.view,
      });
      if (sameRoute(current, next)) return;
      routeRef.current = next;
      setRoute(next);
    };
    window.addEventListener('popstate', sync);
    return () => {
      window.removeEventListener('popstate', sync);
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
      // A filter change leaves the view: its id names the preset those filters came from, so keeping
      // it would leave `?view=` claiming a preset the list no longer shows — in the URL and in
      // storage, where the next bare visit would read it back.
      commit({ ...routeRef.current, filters, view: null }, options?.replace ? 'replace' : 'push');
    },
    [commit],
  );

  const setView = useCallback(
    // The view id is written into the current entry (not pushed): it names the preset the visible
    // filters came from, so a pushed entry would be a Back step that renders the same list.
    (view: string | null) => commit({ ...routeRef.current, view: normalizeView(view) }, 'replace'),
    [commit],
  );

  const applyView = useCallback(
    (filters: Filters, view: string | null, options?: { replace?: boolean }) => {
      // Applying a view rewrites the current entry by default: Back has to leave the view, not step
      // through the presets. Filters and the view name land together, so one entry carries the whole
      // shareable state.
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
      commit({ ...routeRef.current, jobId: id, tab: DEFAULT_TAB }, 'push');
    },
    [commit],
  );

  const closeJob = useCallback(() => {
    // Back to the list — by committing the jobs route, not by stepping the history back. A job
    // reached from another job (the lineage link) pushed a second entry, and `history.back()` from
    // there landed on job A instead of the list the operator asked for. Rewriting the current entry
    // also keeps the address bar true for a job opened from a pasted link, which has no entry of its
    // own to step out of.
    commit({ ...routeRef.current, jobId: null }, 'replace');
  }, [commit]);

  return { route, navigate, replace, setTab, setFilters, setView, applyView, openJob, closeJob };
}