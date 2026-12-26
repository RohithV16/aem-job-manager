import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AlertTriangle, LogIn, ShieldAlert, X } from 'lucide-react';
import { createPortal } from 'react-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  ApiError, deleteSharedView, fetchJobs, grantElevation, isRateLimitError, listSharedViews,
  onSessionExpired, revokeElevation, saveSharedView,
} from './api/client';
import type { Job, Meta } from './api/types';
import { useMeta, usePinnedJobs } from './hooks';
import { defaultFilters, type Filters } from './lib/urlState';
import { TABS, useRoute } from './lib/route';
import { useMotionPreference, type MotionLevel } from './lib/motion';
import { dialogIsOpen, focusJobSearch, useShellShortcuts } from './lib/keyboard';
import {
  allViews, applyViewFilters, normalizeViewName, sharedViewDefs, slugViewId, uniqueViewName,
  viewIsActive, type ViewDef,
} from './lib/views';
import { copyText } from './lib/clipboard';
import { publishStatus } from './lib/statusStore';
import { readAnnounceEnabled, writeAnnounceEnabled } from './lib/announce';
import { readStored, writeStored } from './lib/storage';
import {
  SPECTRUM_THEME_KEY, THEME_KEY, resolveInitialTheme, writeThemeOverride,
  type ConsoleTheme,
} from './lib/theme';
import type { PaletteEntry } from './lib/palette';
import iconUrl from './assets/icon.svg';
import { Sidebar, type Segment } from './components/Sidebar';
import { Topbar } from './components/Topbar';
import { ElevationDialog } from './components/ElevationDialog';
import { JobsPage } from './components/JobsPage';
import { AuditView } from './components/AuditView';
import { AboutView } from './components/AboutView';
import { AdminView } from './components/AdminView';
import { TriggerJobPage } from './components/TriggerJobPage';
import {
  initTimezonePreference, readTimezonePreference, writeTimezonePreference,
  TIMEZONE_KEY, type TimeZonePref,
} from './lib/timezone';
import {
  isPinned, readPins, removePin as removePinEntry, togglePin, writePins,
  MAX_PINS, type PinEntry,
} from './lib/pins';
import { CommandPalette } from './components/CommandPalette';
import { LiveRegions, useLiveRegion } from './components/LiveRegion';
import { ToastHost } from './components/ToastHost';
import { notifyToast } from './lib/toastStore';
import { closePalette, openPalette, togglePalette } from './lib/paletteStore';

const REFRESH_KEY = 'aem.jobmanager.refresh';
/** Mirrors `SharedViewStore.MAX_FILTERS_LENGTH`: a view is a query string, not a document. */
const MAX_SHARED_FILTER_LENGTH = 4096;

function isSessionError(error: unknown): boolean {
  if (!error || typeof error !== 'object') return false;
  const candidate = error as { status?: number; code?: string };
  return candidate.status === 401 || candidate.code === 'SESSION_EXPIRED';
}

export default function App() {
  /**
   * A 401 after the initial meta load used to show a generic "jobs query failed" banner
   * forever. Any query error from any request now switches the shell to the sign-in screen.
   */
  const [sessionExpired, setSessionExpired] = useState(false);
  /** 19: a calm, distinct notice when the server's per-user rate limit is hit. */
  const [rateLimited, setRateLimited] = useState(false);
  const rateLimitedRef = useRef(false);
  const metaQuery = useMeta(sessionExpired);
  // match the server's admin predicate exactly (role === 'admin').
  const isAdmin = metaQuery.data?.capabilities?.role === 'admin';
  const queryClient = useQueryClient();
  useEffect(() => {
    const unsubscribe = onSessionExpired?.(() => setSessionExpired(true));
    const queryCache = queryClient.getQueryCache();
    const check = () => {
      const errors = queryCache.getAll()
        .filter((query) => query.state.status === 'error')
        .map((query) => query.state.error);
      const expired = errors.some(isSessionError);
      if (expired) setSessionExpired(true);
      const limited = errors.some(isRateLimitError);
      if (limited !== rateLimitedRef.current) {
        rateLimitedRef.current = limited;
        setRateLimited(limited);
      }
    };
    check();
    const unsubscribeCache = queryCache.subscribe(check);
    return () => {
      unsubscribeCache();
      unsubscribe?.();
    };
  }, [queryClient]);
  // Anonymous reachability is checked from outside AEM (CI against the Dispatcher
  // URL), not by the Author JVM probing its own public URL. About explains the external check.
  // Navigation state lives in the URL: one route object, pushState for deliberate
  // moves, replaceState while typing. See `lib/route.ts` for the contract.
  const router = useRoute();
  const { route } = router;
  const { tab, filters, jobId } = route;
  const activeTab = !isAdmin && (tab === 'audit' || tab === 'admin') ? 'jobs' : tab;
  const { applyView, closeJob, openJob, setFilters, setTab } = router;
  const instanceId = (metaQuery.data as Meta | undefined)?.instanceId;

  /**
   * The team's shared views are for every role the endpoint has always served
   * any viewer, and gating the query on admin hid team triage views from the operators who need
   * them most. Only *changing* views is admin-only now (server-enforced in ViewsServlet).
   * Disabled until the instance id is known. A failure is surfaced by the effect below and
   * degrades to this browser's list — it never blocks the table.
   */
  const sharedViewsQuery = useQuery({
    queryKey: ['views', instanceId],
    queryFn: listSharedViews,
    enabled: Boolean(instanceId),
    staleTime: 60_000,
    retry: 0,
  });
  /** One motion policy — the OS query. Nothing is stored and nothing is offered as a control. */
  const { effective: motion } = useMotionPreference();
  /**
   * Appearance follows AEM/Spectrum: when `spectrumTheme` is `darkest` the console adopts the dark
   * theme. The OS appearance is deliberately not consulted. An explicit choice made with the toggle
   * (remembered per browser) overrides the automatic value.
   */
  const [theme, setTheme] = useState<ConsoleTheme>(() => resolveInitialTheme());
  const toggleTheme = useCallback(() => {
    const next: ConsoleTheme = theme === 'dark' ? 'light' : 'dark';
    writeThemeOverride(next);
    setTheme(next);
  }, [theme]);
  useEffect(() => {
    // Always resolve from storage: an explicit override still wins over Spectrum, but another
    // tab changing (or clearing) that override now reaches this tab too.
    const sync = () => setTheme(resolveInitialTheme());
    const onStorage = (event: StorageEvent) => {
      if (event.key === null || event.key === SPECTRUM_THEME_KEY || event.key === THEME_KEY) sync();
    };
    window.addEventListener('storage', onStorage);
    window.addEventListener('focus', sync);
    return () => {
      window.removeEventListener('storage', onStorage);
      window.removeEventListener('focus', sync);
    };
  }, []);
  const [autoRefresh, setAutoRefresh] = useState(() => {
    // A missing key is not 0 (Off): Number(null) is 0, which passed the whitelist and made a fresh
    // console start with auto-refresh off and persist 0 back.
    const raw = readStored<unknown>(REFRESH_KEY);
    if (raw === null || raw === undefined || (typeof raw === 'string' && raw.trim() === '')) return 30;
    const stored = Number(raw);
    return [0, 5, 10, 30, 60].includes(stored) ? stored : 30;
  });
  const [refreshSignal, setRefreshSignal] = useState(0);
  const [elevationOpen, setElevationOpen] = useState(false);
  const [elevationBusy, setElevationBusy] = useState(false);
  const [elevationError, setElevationError] = useState<string | undefined>(undefined);
  const railToggleRef = useRef<HTMLButtonElement>(null);
  const loadedJobs = useRef<Job[]>([]);
  /** The team's shared views, as bar entries. Empty until the query answers (or when it fails). */
  const sharedViews = useMemo(
    () => sharedViewDefs(sharedViewsQuery.data),
    [sharedViewsQuery.data],
  );
  /** The rail's second axis: which jobs view the sidebar selected. */
  const [segment, setSegment] = useState<Segment>('now');
  const [railCollapsed, setRailCollapsed] = useState(false);
  /** True while the rail is the ≤720px overlay drawer rather than an in-flow column. */
  const [narrowDrawer, setNarrowDrawer] = useState(false);
  const dismissRailDrawer = useCallback(() => {
    setRailCollapsed(true);
    // Focus returns to the control that opened the drawer; focus never drops to <body>.
    window.requestAnimationFrame(() => railToggleRef.current?.focus());
  }, []);
  const collapseRailForNavigation = useCallback(() => {
    if (narrowDrawer) setRailCollapsed(true);
  }, [narrowDrawer]);
  /**
   * Below 900px the expanded rail (200px) plus the console's own minimum field widths no longer
   * fit beside the content, and the page scrolled sideways instead. Narrow viewports therefore
   * start on the icon rail; the toggle still expands it when someone asks for it at that width.
   */
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return undefined;
    const query = window.matchMedia('(max-width: 900px)');
    // Track our own collapse so growing the window back expands the rail, while a collapse the
    // user asked for at a wide width is left alone.
    let autoCollapsed = false;
    const apply = () => {
      if (query.matches) {
        autoCollapsed = true;
        setRailCollapsed(true);
      } else if (autoCollapsed) {
        autoCollapsed = false;
        setRailCollapsed(false);
      }
    };
    apply();
    query.addEventListener?.('change', apply);
    return () => query.removeEventListener?.('change', apply);
  }, []);
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return undefined;
    const query = window.matchMedia('(max-width: 720px)');
    const apply = () => setNarrowDrawer(query.matches);
    apply();
    query.addEventListener?.('change', apply);
    return () => query.removeEventListener?.('change', apply);
  }, []);
  useEffect(() => {
    if (!narrowDrawer || railCollapsed) return undefined;
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.defaultPrevented || dialogIsOpen()) return;
      event.preventDefault();
      event.stopPropagation();
      dismissRailDrawer();
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [dismissRailDrawer, narrowDrawer, railCollapsed]);
  /** The sidebar's counts come from the list's own facets, so they cannot disagree with it. */
  const [jobCounts, setJobCounts] = useState({ jobs: 0, parked: 0 });
  /**
   * Everything the bar and the palette offer: built-ins and the team's shared views.
   * Declared here (not beside `activeView`) because the palette's command list reads it too.
   */
  const views = useMemo(() => allViews(sharedViews), [sharedViews]);
  const [announceChanges, setAnnounceChanges] = useState(() => readAnnounceEnabled(instanceId));
  /** display zone for absolute times. Module state in lib/timezone drives the formatters. */
  const [timezone, setTimezone] = useState<TimeZonePref>(() => initTimezonePreference());
  useEffect(() => {
    const onStorage = (event: StorageEvent) => {
      if (event.key === TIMEZONE_KEY) {
        const pref = readTimezonePreference();
        setTimezone(pref);
        writeTimezonePreference(pref);
      }
    };
    window.addEventListener('storage', onStorage);
    return () => window.removeEventListener('storage', onStorage);
  }, []);
  const onTimezone = useCallback((pref: TimeZonePref) => {
    setTimezone(pref);
    writeTimezonePreference(pref);
  }, []);
  /** This browser's pinned jobs for the sidebar rail. */
  const [pins, setPins] = useState<PinEntry[]>(() => readPins(instanceId));
  /** Handlers read the current list here and compute outside setState, so StrictMode's double
   *  updater invocation cannot double-toast or double-persist. */
  const pinsRef = useRef<PinEntry[]>(pins);
  pinsRef.current = pins;
  const pinnedJobs = usePinnedJobs(pins, autoRefresh, sessionExpired);
  /** Template job handed to the Trigger dashboard from a job detail ("same params"). */
  const [triggerTemplateId, setTriggerTemplateId] = useState<string | null>(null);
  // The handoff is for one visit: leaving the Trigger tab drops it so a later visit from the
  // sidebar starts clean instead of silently reloading an old job's template.
  useEffect(() => {
    if (activeTab !== 'trigger' && triggerTemplateId !== null) setTriggerTemplateId(null);
  }, [activeTab, triggerTemplateId]);
  /** The URL as selectable text when neither clipboard path works on this origin. */
  const [copyFallback, setCopyFallback] = useState<string | null>(null);
  /** The shell's one polite region and one assertive region. */
  const live = useLiveRegion();

  useEffect(() => {
    writeStored(REFRESH_KEY, autoRefresh);
  }, [autoRefresh]);

  // Toasts live in a small external store, so a toast appearing or timing out does not
  // re-render the jobs page or the chrome. The callback identity is the module function.
  const notify = notifyToast;

  /**
   * Degrade, don't block. A failed views request leaves the built-in presets available and
   * says so once — pretending the instance has no shared views would be a lie about what the team
   * saved.
   */
  const sharedViewsFailed = useRef(false);
  useEffect(() => {
    if (!sharedViewsQuery.isError) {
      sharedViewsFailed.current = false;
      return;
    }
    if (sharedViewsFailed.current) return;
    sharedViewsFailed.current = true;
    const detail = sharedViewsQuery.error instanceof ApiError
      ? sharedViewsQuery.error.message
      : 'The views endpoint did not answer.';
    notify('error', 'Shared views are unavailable', `${detail} Built-in views are still available.`);
  }, [notify, sharedViewsQuery.error, sharedViewsQuery.isError]);

  // The refresh state goes to the store the topbar's refresh button subscribes to, not to `App`
  // state: every poll used to re-render the whole shell to change one icon's title.
  const onStatus = useCallback((next: { lastUpdated?: string; busy: number; refreshing: boolean }) => {
    publishStatus(next);
  }, []);

  /** Refreshes every server payload whose capabilities/actions depend on the write window. */
  const refreshAfterElevation = useCallback(async () => {
    await metaQuery.refetch();
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: ['jobs'] }),
      queryClient.invalidateQueries({ queryKey: ['job'] }),
      queryClient.invalidateQueries({ queryKey: ['stats'] }),
      queryClient.invalidateQueries({ queryKey: ['quarantine'] }),
    ]);
  }, [metaQuery, queryClient]);

  const enableWrites = useCallback(async (minutes: number, reason: string, ticket: string) => {
    setElevationBusy(true);
    setElevationError(undefined);
    try {
      const result = await grantElevation(minutes, reason, ticket);
      setElevationOpen(false);
      await refreshAfterElevation();
      notify('success', 'Writes enabled', result.changed
        ? 'Recorded in the audit trail. The window lapses on its own.'
        : 'No change.');
    } catch (error) {
      setElevationError(error instanceof ApiError ? error.message : 'The elevation failed.');
    } finally {
      setElevationBusy(false);
    }
  }, [notify, refreshAfterElevation]);

  const disableWrites = useCallback(async () => {
    setElevationBusy(true);
    try {
      await revokeElevation();
      await refreshAfterElevation();
      notify('success', 'Writes disabled', 'Read-only mode is in force again.');
    } catch (error) {
      notify('error', 'Could not disable writes', error instanceof ApiError ? error.message : undefined);
    } finally {
      setElevationBusy(false);
    }
  }, [notify, refreshAfterElevation]);

  const changeTab = useCallback((next: string) => {
    if (!isAdmin && (next === 'audit' || next === 'admin')) return;
    setTab(next);
    collapseRailForNavigation();
  }, [collapseRailForNavigation, isAdmin, setTab]);

  // `/` jumps to the job search box from anywhere in the shell. Wired here so the
  // shortcut exists on every tab, and scoped in `useShellShortcuts` so it never fires
  // while typing or while a dialog has the keyboard.
  const onSearchShortcut = useCallback(() => {
    focusJobSearch();
  }, []);
  useShellShortcuts({ onSearch: onSearchShortcut, onPalette: togglePalette });
  // The palette lives in an external store; reset it when this App instance goes away.
  useEffect(() => () => closePalette(), []);

  /**
   * The palette's static half: views, tabs, refresh, appearance and copy-link.
   *
   * Memoised on the things that can change it. It used to be called inline in JSX, so every
   * keystroke in the search box and every poll re-read localStorage, re-parsed every saved view
   * and rebuilt ~20 closures, invalidating `CommandPalette`'s own memo each time. The view list is
   * now the merged one (built-in + shared), so a view the team saved is searchable here
   * without a second source of truth.
   */
  const paletteCommands = useMemo<PaletteEntry[]>(() => {
    const commands: PaletteEntry[] = [];
    if (!metaQuery.data) return commands;
    views.forEach((view) => {
      commands.push({
        id: `view:${view.id}`,
        label: `View · ${view.name}`,
        hint: view.description,
        keywords: `view ${view.id}`,
        group: 'Views',
        kind: 'command',
        run: () => {
          applyView(applyViewFilters(view, filters), view.id);
          changeTab('jobs');
        },
      });
    });
    TABS.filter((next) => isAdmin || (next !== 'audit' && next !== 'admin')).forEach((next) => {
      commands.push({
        id: `tab:${next}`,
        label: `Go to ${next}`,
        hint: 'section',
        keywords: `tab ${next} navigate`,
        group: 'Navigate',
        kind: 'command',
        run: () => setTab(next),
      });
    });
    commands.push({
      id: 'command:refresh',
      label: 'Refresh now',
      hint: 'jobs, statistics and the open job',
      keywords: 'reload refresh',
      group: 'Commands',
      kind: 'command',
      run: () => setRefreshSignal((value) => value + 1),
    }, {
      id: 'command:theme',
      label: `Switch to the ${theme === 'dark' ? 'light' : 'dark'} theme`,
      group: 'Appearance',
      kind: 'command',
      run: () => toggleTheme(),
    }, {
      id: 'command:copy-link',
      label: 'Copy link to this job',
      hint: 'the filters, the open job and the view',
      keywords: 'copy link share url',
      group: 'Commands',
      kind: 'command',
      run: () => {
        // Never `navigator.clipboard?.writeText(...).then(...)` — on plain HTTP the object is
        // absent, `undefined.then` throws and the command silently does nothing.
        const url = window.location.href;
        void copyText(url).then((ok) => {
          if (ok) {
            setCopyFallback(null);
            notify('success', 'Link copied');
            return;
          }
          setCopyFallback(url);
          notify('info', 'Copy is unavailable on this origin', 'Select the link shown below instead.');
        });
      },
    });
    return commands;
  }, [applyView, changeTab, filters, isAdmin, metaQuery.data, notify, setTab, theme, toggleTheme, views]);

  const registerJobs = useCallback((jobs: Job[]) => {
    loadedJobs.current = jobs;
  }, []);

  /**
   * The palette searches every job in every scope, not only the loaded page. The callback is
   * stable so the palette's debounce effect does not restart on every render.
   */
  const searchJobs = useCallback(async (query: string, signal: AbortSignal) => {
    const page = await fetchJobs({ scope: 'all', q: query, limit: 8 }, signal);
    return page.jobs;
  }, []);

  const changeFilters = useCallback((next: Filters) => {
    // A filter change rewrites the current entry: pushing one would add a Back step whose URL is
    // the one the operator is already looking at, so Back would appear to do nothing. Opening a job
    // and switching tabs are the moves that add history; typing in a filter is not.
    setFilters(next, { replace: true });
  }, [setFilters]);

  // Preferences belong to this instance; the topbar menu and the palette read the same state.
  useEffect(() => {
    setAnnounceChanges(readAnnounceEnabled(instanceId));
    setPins(readPins(instanceId));
  }, [instanceId]);

  const activeView = useMemo(() => {
    const matching = views.filter((view) => viewIsActive(view, filters));
    if (matching.length === 0) return null;
    // The route's stored id is the view the operator actually applied; a preset with identical
    // filters must not relabel that shared view.
    const named = route.view ? matching.find((view) => view.id === route.view) : undefined;
    return named ?? matching[0] ?? null;
  }, [filters, route.view, views]);

  const applySavedView = useCallback((view: ViewDef) => {
    applyView(applyViewFilters(view, filters), view.id);
  }, [applyView, filters]);
  const applySavedViewAndOpenJobs = useCallback((view: ViewDef) => {
    applySavedView(view);
    changeTab('jobs');
  }, [applySavedView, changeTab]);

  /**
   * "Save view" writes the team view, not a private one.
   *
   * The name is deduplicated against everything the bar shows (a save must not make two buttons
   * read the same), the id is a slug of that name, and saving the same name again updates that
   * view in place rather than adding a duplicate. A failure is returned to the form and toasted —
   * the operator is told the view was not saved, never silently dropped.
   */
  const saveCurrentView = useCallback(
    (name: string): string | undefined | Promise<string | undefined> => {
      const clean = normalizeViewName(name);
      if (!clean) return 'Give the view a name.';
      const sameName = sharedViews.find((view) => view.name.toLowerCase() === clean.toLowerCase());
      const unique = sameName ? sameName.name : uniqueViewName(clean, views.map((view) => view.name));
      const id = sameName ? sameName.id : slugViewId(unique, views.map((view) => view.id));
      const filtersJson = JSON.stringify(filters);
      if (filtersJson.length > MAX_SHARED_FILTER_LENGTH) {
        return `That filter set is too large to share (${filtersJson.length} of ${MAX_SHARED_FILTER_LENGTH} characters).`;
      }
      return saveSharedView({ id, name: unique, filters: filtersJson })
        .then(async () => {
          // The bar is the server's answer, not an optimistic guess: refetch before claiming it.
          await sharedViewsQuery.refetch();
          applyView(filters, id);
          notify('success', 'View saved', `"${unique}" is shared with everyone on this instance.`);
          return undefined;
        })
        .catch((error: unknown) => {
          const detail = error instanceof ApiError ? error.message : 'The views endpoint did not answer.';
          notify('error', 'The view was not saved', detail);
          return 'The shared view could not be saved.';
        });
    },
    [applyView, filters, notify, sharedViews, sharedViewsQuery, views],
  );

  /**
   * Edit a saved view: rename it and optionally replace its stored filters with the current
   * filters. The id stays the same so existing links and the applied view chip keep working.
   */
  const updateSavedView = useCallback(
    (
      id: string,
      name: string,
      replaceFilters: boolean,
    ): string | undefined | Promise<string | undefined> => {
      const view = sharedViews.find((candidate) => candidate.id === id);
      if (!view) return 'That saved view no longer exists.';
      const clean = normalizeViewName(name);
      if (!clean) return 'Give the view a name.';
      const clash = views.find(
        (candidate) => candidate.id !== id
          && candidate.name.toLowerCase() === clean.toLowerCase(),
      );
      if (clash) return `Another view is already named "${clash.name}".`;
      const stored = sharedViewsQuery.data?.find((candidate) => candidate.id === id)?.filters;
      const filtersJson = replaceFilters
        ? JSON.stringify(filters)
        : (stored ?? JSON.stringify(view.filters));
      if (filtersJson.length > MAX_SHARED_FILTER_LENGTH) {
        return `That filter set is too large to share (${filtersJson.length} of ${MAX_SHARED_FILTER_LENGTH} characters).`;
      }
      return saveSharedView({ id, name: clean, filters: filtersJson })
        .then(async () => {
          await sharedViewsQuery.refetch();
          notify('success', 'View updated', `"${clean}" is updated for everyone on this instance.`);
          return undefined;
        })
        .catch((error: unknown) => {
          const detail = error instanceof ApiError ? error.message : 'The views endpoint did not answer.';
          notify('error', 'The view was not updated', detail);
          return 'The shared view could not be saved.';
        });
    },
    [filters, notify, sharedViews, sharedViewsQuery, views],
  );

  /**
   * Remove a shared view from the instance store (the creator or an administrator may, per the
   * endpoint). Returns the server round trip so the bar can stay busy until it settles.
   */
  const deleteView = useCallback((id: string): Promise<void> => {
    const view = views.find((candidate) => candidate.id === id);
    if (!view || view.builtin) return Promise.resolve();
    return deleteSharedView(id)
      .then(() => sharedViewsQuery.refetch())
      .then(() => {
        notify('success', 'View deleted', `"${view.name}" is gone for everyone.`);
        if (route.view === id) applyView(filters, null);
      })
      .catch((error: unknown) => {
        const detail = error instanceof ApiError ? error.message : 'The views endpoint did not answer.';
        notify('error', 'The view was not deleted', detail);
        // The bar keeps its confirmation open on a refusal; rethrow so it can show the reason.
        throw error;
      });
  }, [applyView, filters, notify, route.view, sharedViewsQuery, views]);

  const onAnnounceChanges = useCallback((enabled: boolean) => {
    setAnnounceChanges(enabled);
    writeAnnounceEnabled(instanceId, enabled);
  }, [instanceId]);

  const onTogglePin = useCallback((job: Job) => {
    const current = pinsRef.current;
    const wasPinned = isPinned(current, job.id);
    const next = togglePin(current, { id: job.id, topicLabel: job.topicLabel, state: job.state });
    if (!wasPinned && next.length === current.length) {
      notify('warning', 'Pin limit reached', `At most ${MAX_PINS} jobs can be pinned on this browser. Unpin one first.`);
      return;
    }
    pinsRef.current = next;
    setPins(next);
    writePins(instanceId, next);
    notify('success', wasPinned ? 'Job unpinned' : 'Job pinned', job.topicLabel);
  }, [instanceId, notify]);

  const onUnpinPin = useCallback((jobId: string) => {
    const next = removePinEntry(pinsRef.current, jobId);
    pinsRef.current = next;
    setPins(next);
    writePins(instanceId, next);
  }, [instanceId]);

  // a pin whose live state moved on announces once (when the announcer is on) and its
  // snapshot follows, so the same change is never announced twice.
  const pinAnnounceSeen = useRef('');
  useEffect(() => {
    const signature = pinnedJobs.map((pin) => `${pin.id}:${pin.liveState ?? ''}`).join('|');
    if (!signature || signature === pinAnnounceSeen.current) return;
    pinAnnounceSeen.current = signature;
    let snapshotChanged = false;
    const next = pins.map((pin) => {
      const view = pinnedJobs.find((candidate) => candidate.id === pin.id);
      if (view?.liveState && view.liveState !== pin.state) {
        snapshotChanged = true;
        if (announceChanges) {
          live.announce(`${pin.topicLabel} is now ${view.liveState.toLowerCase()}`);
        }
        return { ...pin, state: view.liveState };
      }
      return pin;
    });
    if (snapshotChanged) {
      pinsRef.current = next;
      setPins(next);
      writePins(instanceId, next);
    }
  }, [announceChanges, instanceId, pinnedJobs, pins]);

  const changeSegment = useCallback((next: Segment) => {
    // A rail item always lands on a list. Selecting Parked/Jobs while a job is open used
    // to move the highlight and nothing else — the detail page kept rendering, so the whole rail
    // read as dead. Leaving the jobs tab already closes the job in the router; staying on it has to
    // do the same, or "Jobs" is the one nav item that cannot get you back to the list.
    setSegment(next);
    collapseRailForNavigation();
    if (activeTab !== 'jobs') {
      setTab('jobs');
      return;
    }
    closeJob();
  }, [activeTab, closeJob, collapseRailForNavigation, setTab]);

  const onToggleRail = useCallback(() => setRailCollapsed((value) => !value), []);
  const onOpenPin = useCallback((id: string) => {
    openJob(id);
    collapseRailForNavigation();
  }, [collapseRailForNavigation, openJob]);
  const onOpenJob = useCallback((id: string) => openJob(id), [openJob]);
  const onCloseJob = useCallback(() => closeJob(), [closeJob]);
  const onTriggerSimilar = useCallback((id: string) => {
    setTriggerTemplateId(id);
    changeTab('trigger');
  }, [changeTab]);
  const onClearView = useCallback(() => applyView(defaultFilters, null), [applyView]);
  const onRefreshTopbar = useCallback(() => setRefreshSignal((value) => value + 1), []);
  const openElevation = useCallback(() => {
    setElevationError(undefined);
    setElevationOpen(true);
  }, []);
  const closeElevation = useCallback(() => setElevationOpen(false), []);
  const activeViewChip = useMemo(
    () => (activeView ? { id: activeView.id, name: activeView.name } : null),
    [activeView],
  );
  const onPaletteOpenJob = useCallback((job: Job) => openJob(job.id), [openJob]);

  if (metaQuery.isLoading) {
    return <LoadingScreen motion={motion} theme={theme} />;
  }

  if (sessionExpired) {
    return (
      <AccessScreen
        error={new ApiError(401, 'SESSION_EXPIRED', 'Your AEM session has expired. Sign in again and reload this page.')}
        motion={motion}
        theme={theme}
      />
    );
  }

  if (metaQuery.error) {
    return (
      <AccessScreen
        error={metaQuery.error}
        motion={motion}
        theme={theme}
        onRetry={() => { void metaQuery.refetch(); }}
      />
    );
  }

  const meta = metaQuery.data as Meta;

  // one saved-views wiring for both mounts (Admin card and the Jobs-page bar). Saving is
  // admin-only and needs effective write mode, mirroring ViewsServlet.
  const savedViewsProps = {
    views,
    activeId: activeView?.id ?? null,
    canSave: Boolean(meta.instanceId) && isAdmin && meta.capabilities.writable === true,
    currentUserId: meta.user.id,
    onApply: applySavedViewAndOpenJobs,
    onSave: saveCurrentView,
    onEdit: updateSavedView,
    onDelete: deleteView,
  };

  return (
    <>
    <div
      className={`ajm-shell ${theme === 'dark' ? 'ajm-shell--dark' : ''}`}
      data-theme={theme}
      data-motion={motion}
    >
      {/* The first focusable element on the page, so a keyboard user can jump the header
          navigation in one press. The target is the main region on both layouts — the list and the
          open job — because the table only exists on one tab with grouping off. */}
      <a className="ajm-skip-link" href="#ajm-main">Skip to the main content</a>

      {narrowDrawer && !railCollapsed ? (
        <button
          type="button"
          className="ajm-rail-scrim"
          aria-label="Close sidebar"
          onClick={dismissRailDrawer}
        />
      ) : null}
      <Sidebar
        meta={meta}
        tab={activeTab}
        segment={segment}
        counts={jobCounts}
        collapsed={railCollapsed}
        onToggle={onToggleRail}
        onTab={changeTab}
        onSegment={changeSegment}
        pins={pinnedJobs}
        onOpenPin={onOpenPin}
        onUnpinPin={onUnpinPin}
        toggleRef={railToggleRef}
      />

      <div className="ajm-app">
      <Topbar
        meta={meta}
        tab={activeTab}
        activeView={activeViewChip}
        onClearView={onClearView}
        autoRefresh={autoRefresh}
        onAutoRefresh={setAutoRefresh}
        theme={theme}
        onTheme={toggleTheme}
        timezone={timezone}
        onTimezone={onTimezone}
        views={views}
        activeViewId={activeView?.id ?? null}
        canSaveView={savedViewsProps.canSave}
        currentUserId={meta.user.id}
        isAdmin={isAdmin}
        onApplyView={applySavedViewAndOpenJobs}
        onSaveView={saveCurrentView}
        onEditView={updateSavedView}
        onDeleteView={deleteView}
        announceChanges={announceChanges}
        onAnnounceChanges={onAnnounceChanges}
        onRefresh={onRefreshTopbar}
        onPalette={openPalette}
        onEnableWrites={openElevation}
        onDisableWrites={disableWrites}
        elevationBusy={elevationBusy}
      />

      {/* Neither clipboard path worked (plain HTTP, denied permission). A read-only input is
          selectable with the keyboard, so the link is still copyable by hand. The live region
          carries the status sentence only: the input and its dismiss button are siblings. */}
      {rateLimited ? (
        <div className="ajm-banner ajm-banner--warning ajm-banner--shell" data-rate-limited="true" role="status">
          <AlertTriangle size={16} aria-hidden="true" />
          <div>
            <strong>The console is refreshing too often.</strong>
            <span> The server is temporarily limiting requests; polling will resume automatically.</span>
          </div>
        </div>
      ) : null}

      {copyFallback ? (
        <div className="ajm-banner ajm-banner--info ajm-banner--shell" data-copy-fallback="">
          <div>
            <strong className="ajm-banner__status" role="status" aria-live="polite">
              The link could not be copied automatically.
            </strong>
            <input
              className="ajm-copy-fallback"
              readOnly
              value={copyFallback}
              aria-label="Link to this page"
              onFocus={(event) => event.currentTarget.select()}
            />
          </div>
          <button type="button" className="ajm-button ajm-button--ghost" onClick={() => setCopyFallback(null)}>
            <X size={14} aria-hidden="true" /> Dismiss
          </button>
        </div>
      ) : null}

      {activeTab === 'audit' ? (
        <AuditView meta={meta} notify={notify} onOpenJob={onOpenJob} />
      ) : null}
      {activeTab === 'about' ? <AboutView meta={meta} /> : null}
      {activeTab === 'trigger' ? (
        <TriggerJobPage
          meta={meta}
          notify={notify}
          templateJobId={triggerTemplateId}
          onOpenJob={onOpenJob}
        />
      ) : null}
      {activeTab === 'admin' ? (
        <AdminView meta={meta} savedViews={savedViewsProps} />
      ) : null}
      {activeTab === 'jobs' ? (
        <JobsPage
          meta={meta}
          filters={filters}
          onFilters={changeFilters}
          segment={segment}
          onCounts={setJobCounts}
          announceChanges={announceChanges}
          onJobs={registerJobs}
          onAnnounce={live.announce}
          jobId={jobId}
          onOpenJob={onOpenJob}
          onCloseJob={onCloseJob}
          autoRefresh={autoRefresh}
          refreshSignal={refreshSignal}
          onStatus={onStatus}
          notify={notify}
          pins={pins}
          onTogglePin={onTogglePin}
          onTriggerSimilar={onTriggerSimilar}
        />
      ) : null}
      </div>

      <ElevationDialog
        open={elevationOpen}
        maxMinutes={meta.elevation?.maxMinutes ?? 120}
        minReasonLength={meta.limits.minReasonLength}
        ticketPattern={meta.elevation?.ticketPattern ?? null}
        busy={elevationBusy}
        error={elevationError}
        onCancel={closeElevation}
        onConfirm={enableWrites}
      />

      <CommandPalette
        commands={paletteCommands}
        jobs={loadedJobs.current}
        onSearchJobs={searchJobs}
        onOpenJob={onPaletteOpenJob}
      />
    </div>
    {createPortal(
      <div className="ajm-portal ajm-portal--bare">
        <ToastHost />
        <LiveRegions polite={live.polite} assertive={live.assertive} />
      </div>,
      document.body,
    )}
    </>
  );
}

function LoadingScreen({ motion, theme }: Readonly<{ motion: MotionLevel; theme: 'light' | 'dark' }>) {
  return (
    <div
      className={`ajm-shell ajm-shell--loading ${theme === 'dark' ? 'ajm-shell--dark' : ''}`}
      data-motion={motion}
      data-theme={theme}
    >
      <div className="ajm-loading-card">
        <img className="ajm-brand__mark" src={iconUrl} width={32} height={32} alt="" aria-hidden="true" />
        <div>
          <h1>Jobs</h1>
          <p>Connecting to the AEM job manager…</p>
        </div>
      </div>
      <div className="ajm-skeleton">
        {Array.from({ length: 5 }).map((_, index) => <span key={index} />)}
      </div>
    </div>
  );
}

function getAccessState(unauthorized: boolean, forbidden: boolean): string {
  if (unauthorized) return 'unauthorized';
  if (forbidden) return 'forbidden';
  return 'unavailable';
}

function getAccessTitle(unauthorized: boolean, forbidden: boolean): string {
  if (unauthorized) return 'Sign in to AEM';
  if (forbidden) return 'Jobs console access required';
  return 'The job manager is unavailable';
}

function getAccessDescription(
  unauthorized: boolean,
  forbidden: boolean,
  timedOut: boolean,
  apiError: ApiError | undefined,
): string {
  if (unauthorized) {
    if (apiError?.code === 'SESSION_EXPIRED') {
      return 'Your AEM session has expired. Sign in again and reload this page; the open job stays in the address bar.';
    }
    return 'Your session is not authenticated. Sign in to the author instance and reload this page.';
  }
  if (forbidden) {
    return 'Your user is not a member of a group listed in this console\u2019s configuration. The add-on ships no groups of its own — ask an AEM administrator to add your group to one of these keys (AEM Job Manager OSGi configuration):';
  }
  if (timedOut) {
    return 'The console could not reach AEM in time. Check your connection and try again.';
  }
  return 'The console could not load the job manager.';
}

function getAccessDetail(apiError: ApiError | undefined, timedOut: boolean): string {
  const message = apiError?.message?.trim();
  if (message) return message;
  if (timedOut) return 'The request timed out.';
  return 'The job manager did not answer. Check your connection and try again.';
}

function AccessIcon({ unauthorized, forbidden }: Readonly<{ unauthorized: boolean; forbidden: boolean }>) {
  if (unauthorized) return <LogIn size={26} />;
  if (forbidden) return <ShieldAlert size={26} />;
  return <AlertTriangle size={26} />;
}

function AccessGroups({ forbidden }: Readonly<{ forbidden: boolean }>) {
  if (!forbidden) return null;
  return (
    <ul className="ajm-access-groups">
      <li><code>viewerGroups</code><span>read jobs and details</span></li>
      <li><code>operatorGroups</code><span>stop, retry and requeue</span></li>
      <li><code>adminGroups</code><span>remove history and read audit</span></li>
    </ul>
  );
}

function AccessUnavailableError({
  unauthorized,
  forbidden,
  detail,
}: Readonly<{ unauthorized: boolean; forbidden: boolean; detail: string }>) {
  if (unauthorized || forbidden) return null;
  return <p className="ajm-inline-error" role="alert"><AlertTriangle size={14} /> {detail}</p>;
}

function AccessActions({
  unauthorized,
  forbidden,
  onRetry,
  loginUrl,
}: Readonly<{
  unauthorized: boolean;
  forbidden: boolean;
  onRetry?: () => void;
  loginUrl: string;
}>) {
  let loginLabel = 'Open AEM login';
  if (unauthorized) loginLabel = 'Sign in';

  return (
    <div className="ajm-access-actions">
      {!unauthorized && !forbidden && onRetry ? (
        <button type="button" className="ajm-button ajm-button--primary" onClick={onRetry}>
          Retry
        </button>
      ) : null}
      <a className="ajm-button ajm-button--primary" href={loginUrl}>
        {loginLabel}
      </a>
      <button type="button" className="ajm-button ajm-button--ghost" onClick={() => window.location.reload()}>
        Reload
      </button>
    </div>
  );
}

function AccessScreen({
  error,
  motion,
  theme,
  onRetry,
}: Readonly<{
  error: Error;
  motion: MotionLevel;
  theme: 'light' | 'dark';
  onRetry?: () => void;
}>) {
  const apiError = error instanceof ApiError ? error : undefined;
  const unauthorized = apiError?.status === 401 || apiError?.code === 'SESSION_EXPIRED';
  const forbidden = apiError?.status === 403;
  const timedOut = apiError?.code === 'REQUEST_TIMEOUT' || apiError?.status === 0;
  const accessState = getAccessState(unauthorized, forbidden);
  const accessTitle = getAccessTitle(unauthorized, forbidden);
  const accessDescription = getAccessDescription(unauthorized, forbidden, timedOut, apiError);
  const detail = getAccessDetail(apiError, timedOut);
  const loginResource = `${window.location.pathname}${window.location.search}`;
  const loginUrl = `/libs/granite/core/content/login.html?resource=${encodeURIComponent(loginResource)}`;
  return (
    <div
      className={`ajm-shell ajm-shell--centered ${theme === 'dark' ? 'ajm-shell--dark' : ''}`}
      data-motion={motion}
      data-theme={theme}
      data-access-state={accessState}
    >
      <div className="ajm-access-card">
        <div className="ajm-access-card__icon">
          <AccessIcon unauthorized={unauthorized} forbidden={forbidden} />
        </div>
        <h1>{accessTitle}</h1>
        <p>{accessDescription}</p>
        <AccessGroups forbidden={forbidden} />
        <AccessUnavailableError unauthorized={unauthorized} forbidden={forbidden} detail={detail} />
        <AccessActions
          unauthorized={unauthorized}
          forbidden={forbidden}
          onRetry={onRetry}
          loginUrl={loginUrl}
        />
      </div>
    </div>
  );
}