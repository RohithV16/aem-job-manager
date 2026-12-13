import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AlertTriangle, LogIn, ShieldAlert, X } from 'lucide-react';
import { ApiError, fetchJobs, grantElevation, revokeElevation } from './api/client';
import type { Job, Meta } from './api/types';
import { useHealth, useMeta } from './hooks';
import type { Filters } from './lib/urlState';
import { TABS, useRoute } from './lib/route';
import { MOTION_LEVELS, useMotionPreference, type MotionLevel } from './lib/motion';
import { focusJobSearch, useShellShortcuts } from './lib/keyboard';
import { allViews, applyViewFilters, readSavedViews, removeSavedView, saveView, viewIsActive, writeSavedViews, type ViewDef } from './lib/views';
import { copyText } from './lib/clipboard';
import { readAnnounceEnabled, writeAnnounceEnabled } from './lib/announce';
import type { PaletteEntry } from './lib/palette';
import { Sidebar, type Segment } from './components/Sidebar';
import { Topbar } from './components/Topbar';
import { ViewBar } from './components/ViewBar';
import { ElevationDialog } from './components/ElevationDialog';
import { JobsPage } from './components/JobsPage';
import { AuditView } from './components/AuditView';
import { AboutView } from './components/AboutView';
import { AdminView } from './components/AdminView';
import { CommandPalette } from './components/CommandPalette';
import { LiveRegions, useLiveRegion } from './components/LiveRegion';
import { TOAST_LIMIT, ToastViewport, type ToastMessage, type ToastTone } from './components/Toast';

const THEME_KEY = 'aem.jobmanager.theme';
const REFRESH_KEY = 'aem.jobmanager.refresh';

export default function App() {
  const metaQuery = useMeta();
  // F1.8: the probe's FAIL is the one thing an operator must see without opening About.
  const healthQuery = useHealth();
  const [edgeDismissed, setEdgeDismissed] = useState(false);
  // Navigation state lives in the URL: one route object, pushState for deliberate
  // moves, replaceState while typing. See `lib/route.ts` for the contract.
  const router = useRoute();
  const { route } = router;
  const { tab, filters, jobId } = route;
  const { applyView, setTab } = router;
  const instanceId = (metaQuery.data as Meta | undefined)?.instanceId;
  const motion = useMotionPreference(instanceId);
  /**
   * Light is the console's own default, and the OS appearance is deliberately not consulted: a
   * dark desktop must not hand an operator a dark table unasked. Only an explicit choice made with
   * the toggle — remembered per browser — overrides it.
   */
  const [theme, setTheme] = useState<'light' | 'dark'>(
    () => (window.localStorage.getItem(THEME_KEY) === 'dark' ? 'dark' : 'light'),
  );
  const [autoRefresh, setAutoRefresh] = useState(() => {
    const stored = Number(window.localStorage.getItem(REFRESH_KEY));
    return [0, 5, 10, 30, 60].includes(stored) ? stored : 30;
  });
  const [refreshSignal, setRefreshSignal] = useState(0);
  const [elevationOpen, setElevationOpen] = useState(false);
  const [elevationBusy, setElevationBusy] = useState(false);
  const [elevationError, setElevationError] = useState<string | undefined>(undefined);
  const [status, setStatus] = useState<{ lastUpdated?: string; busy: number; refreshing: boolean }>({
    busy: 0,
    refreshing: false,
  });
  const [toasts, setToasts] = useState<ToastMessage[]>([]);
  const toastId = useRef(0);
  /** F3.6: the palette is shell state; the rows it searches come from the list. */
  const [paletteOpen, setPaletteOpen] = useState(false);
  const loadedJobs = useRef<Job[]>([]);
  /** L5: bumped when a view is saved/deleted, so the palette re-reads this browser's views. */
  const [viewsVersion, setViewsVersion] = useState(0);
  /** The rail's second axis: which jobs view the sidebar selected. */
  const [segment, setSegment] = useState<Segment>('now');
  const [railCollapsed, setRailCollapsed] = useState(false);
  /** The sidebar's counts come from the list's own facets, so they cannot disagree with it. */
  const [jobCounts, setJobCounts] = useState({ jobs: 0, scheduled: 0, parked: 0 });
  /** This browser's saved views, shared by the topbar menu and the palette. */
  const [savedViews, setSavedViews] = useState(() => readSavedViews(instanceId));
  const [announceChanges, setAnnounceChanges] = useState(() => readAnnounceEnabled(instanceId));
  /** M8: the URL as selectable text when neither clipboard path works on this origin. */
  const [copyFallback, setCopyFallback] = useState<string | null>(null);
  /** F3.7: the shell's one polite region and one assertive region. */
  const live = useLiveRegion();

  useEffect(() => {
    window.localStorage.setItem(THEME_KEY, theme);
  }, [theme]);

  useEffect(() => {
    window.localStorage.setItem(REFRESH_KEY, String(autoRefresh));
  }, [autoRefresh]);

  const notify = useCallback((tone: ToastTone, title: string, detail?: string) => {
    toastId.current += 1;
    // F4.7: newest on top, capped at TOAST_LIMIT — the viewport enforces the cap again.
    setToasts((current) => [...current.slice(-(TOAST_LIMIT - 1)), { id: toastId.current, tone, title, detail }]);
  }, []);

  const dismiss = useCallback((id: number) => {
    setToasts((current) => current.filter((toast) => toast.id !== id));
  }, []);

  const onStatus = useCallback((next: { lastUpdated?: string; busy: number; refreshing: boolean }) => {
    setStatus((current) =>
      current.lastUpdated === next.lastUpdated && current.busy === next.busy && current.refreshing === next.refreshing
        ? current
        : next,
    );
  }, []);

  const enableWrites = useCallback(async (minutes: number, reason: string, ticket: string) => {
    setElevationBusy(true);
    setElevationError(undefined);
    try {
      const result = await grantElevation(minutes, reason, ticket);
      setElevationOpen(false);
      await metaQuery.refetch();
      notify('success', 'Writes enabled', result.changed
        ? 'Recorded in the audit trail. The window lapses on its own.'
        : 'No change.');
    } catch (error) {
      setElevationError(error instanceof ApiError ? error.message : 'The elevation failed.');
    } finally {
      setElevationBusy(false);
    }
  }, [metaQuery, notify]);

  const disableWrites = useCallback(async () => {
    setElevationBusy(true);
    try {
      await revokeElevation();
      await metaQuery.refetch();
      notify('success', 'Writes disabled', 'Read-only mode is in force again.');
    } catch (error) {
      notify('error', 'Could not disable writes', error instanceof ApiError ? error.message : undefined);
    } finally {
      setElevationBusy(false);
    }
  }, [metaQuery, notify]);

  const changeTab = (next: string) => router.setTab(next);

  // `/` jumps to the job search box from anywhere in the shell. Wired here so the
  // shortcut exists on every tab, and scoped in `useShellShortcuts` so it never fires
  // while typing or while a dialog has the keyboard.
  const onSearchShortcut = useCallback(() => {
    focusJobSearch();
  }, []);
  const togglePalette = useCallback(() => {
    setPaletteOpen((open) => !open);
  }, []);
  useShellShortcuts({ onSearch: onSearchShortcut, onPalette: togglePalette });

  /**
   * The palette's static half: views, tabs, refresh, appearance and copy-link.
   *
   * L5: memoised on the things that can change it. It used to be called inline in JSX, so every
   * keystroke in the search box and every poll re-read localStorage, re-parsed every saved view
   * and rebuilt ~20 closures, invalidating `CommandPalette`'s own memo each time.
   */
  const paletteCommands = useMemo<PaletteEntry[]>(() => {
    const commands: PaletteEntry[] = [];
    if (!metaQuery.data) return commands;
    allViews(readSavedViews(instanceId)).forEach((view) => {
      commands.push({
        id: `view:${view.id}`,
        label: `View · ${view.name}`,
        hint: view.description,
        keywords: `view ${view.id}`,
        group: 'Views',
        kind: 'command',
        run: () => applyView(applyViewFilters(view, filters), view.id),
      });
    });
    TABS.forEach((next) => {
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
    });
    commands.push({
      id: 'command:theme',
      label: `Switch to the ${theme === 'dark' ? 'light' : 'dark'} theme`,
      group: 'Appearance',
      kind: 'command',
      run: () => setTheme((value) => (value === 'dark' ? 'light' : 'dark')),
    });
    MOTION_LEVELS.forEach((level) => {
      commands.push({
        id: `motion:${level}`,
        label: `Motion · ${level}`,
        hint: motion.requested === level ? 'current' : undefined,
        keywords: 'motion animation reduce',
        group: 'Appearance',
        kind: 'command',
        run: () => motion.set(level),
      });
    });
    commands.push({
      id: 'command:copy-link',
      label: 'Copy link to this job',
      hint: 'the address bar names the open job only',
      keywords: 'copy link share url',
      group: 'Commands',
      kind: 'command',
      run: () => {
        // M8: never `navigator.clipboard?.writeText(...).then(...)` — on plain HTTP the object is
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
  }, [applyView, filters, instanceId, metaQuery.data, motion.requested, motion.set, notify, setTab, theme, viewsVersion]);

  const registerJobs = useCallback((jobs: Job[]) => {
    loadedJobs.current = jobs;
  }, []);

  /**
   * F3.6: the palette searches every job in every scope, not only the loaded page. The callback is
   * stable so the palette's debounce effect does not restart on every render.
   */
  const searchJobs = useCallback(async (query: string, signal: AbortSignal) => {
    const page = await fetchJobs({ scope: 'all', q: query, limit: 8 }, signal);
    return page.jobs;
  }, []);

  const changeFilters = (next: Filters) => {
    // Filters live in storage, so a filter change does not change the address bar. Pushing a
    // history entry for it would add a Back step whose URL is identical to the current one: Back
    // would appear to do nothing, because the re-read filters come from storage and are the ones
    // still on screen. Rewriting the current entry keeps Back meaning "leave this view" — opening
    // a job and switching tabs are the moves that add history.
    router.setFilters(next, { replace: true });
  };

  // The saved views belong to this instance and this browser; both the topbar menu and the palette
  // read the one copy, so a save in one is visible in the other on the next render.
  useEffect(() => {
    setSavedViews(readSavedViews(instanceId));
    setAnnounceChanges(readAnnounceEnabled(instanceId));
  }, [instanceId]);

  const views = useMemo(() => allViews(savedViews), [savedViews]);
  const activeView = useMemo(
    () => views.find((view) => viewIsActive(view, filters)) ?? null,
    [filters, views],
  );

  const applySavedView = useCallback((view: ViewDef) => {
    applyView(applyViewFilters(view, filters), view.id);
  }, [applyView, filters]);

  const saveCurrentView = useCallback((name: string) => {
    const result = saveView(savedViews, name, filters);
    if (result.error) return result.error;
    writeSavedViews(instanceId, result.views);
    setSavedViews(result.views);
    setViewsVersion((value) => value + 1);
    if (result.view) applyView(filters, result.view.id);
    return undefined;
  }, [applyView, filters, instanceId, savedViews]);

  const deleteView = useCallback((id: string) => {
    const next = removeSavedView(savedViews, id);
    writeSavedViews(instanceId, next);
    setSavedViews(next);
    setViewsVersion((value) => value + 1);
    if (route.view === id) applyView(filters, null);
  }, [applyView, filters, instanceId, route.view, savedViews]);

  const onAnnounceChanges = useCallback((enabled: boolean) => {
    setAnnounceChanges(enabled);
    writeAnnounceEnabled(instanceId, enabled);
  }, [instanceId]);

  const changeSegment = useCallback((next: Segment) => {
    setSegment(next);
    if (tab !== 'jobs') setTab('jobs');
  }, [setTab, tab]);

  if (metaQuery.isLoading) {
    return <LoadingScreen motion={motion.effective} />;
  }

  if (metaQuery.error) {
    return <AccessScreen error={metaQuery.error} motion={motion.effective} />;
  }

  const meta = metaQuery.data as Meta;
  const edge = healthQuery.data?.edge;
  const edgeFailed = edge?.status === 'FAIL' && !edgeDismissed;

  return (
    <div
      className={`ajm-shell ${theme === 'dark' ? 'ajm-shell--dark' : ''}`}
      data-theme={theme}
      data-motion={motion.effective}
    >
      {/* M6: the first focusable element on the page, so a keyboard user can jump the header
          navigation in one press. The target is the main region on both layouts — the list and the
          open job — because the table only exists on one tab with grouping off. */}
      <a className="ajm-skip-link" href="#ajm-main">Skip to the main content</a>

      <Sidebar
        meta={meta}
        tab={tab}
        segment={segment}
        counts={jobCounts}
        collapsed={railCollapsed}
        onToggle={() => setRailCollapsed((value) => !value)}
        onTab={changeTab}
        onSegment={changeSegment}
      />

      <div className="ajm-app">
      <Topbar
        meta={meta}
        autoRefresh={autoRefresh}
        onAutoRefresh={setAutoRefresh}
        theme={theme}
        onTheme={() => setTheme((value) => (value === 'dark' ? 'light' : 'dark'))}
        motion={motion.requested}
        motionOsOverride={motion.osOverride}
        onMotion={motion.set}
        refreshing={status.refreshing}
        lastUpdated={status.lastUpdated}
        announceChanges={announceChanges}
        onAnnounceChanges={onAnnounceChanges}
        onRefresh={() => setRefreshSignal((value) => value + 1)}
        onPalette={() => setPaletteOpen(true)}
        onEnableWrites={() => {
          setElevationError(undefined);
          setElevationOpen(true);
        }}
        onDisableWrites={disableWrites}
        elevationBusy={elevationBusy}
        views={tab === 'jobs' ? (
          <ViewBar
            views={views}
            activeId={activeView?.id ?? null}
            canSave={Boolean(meta.instanceId)}
            onApply={applySavedView}
            onSave={saveCurrentView}
            onDelete={deleteView}
          />
        ) : undefined}
      />

      {edgeFailed ? (
        <div className="ajm-banner ajm-banner--error ajm-banner--shell" role="alert" data-edge-banner="FAIL">
          <AlertTriangle size={16} />
          <div>
            <strong>The API is reachable anonymously at the edge.</strong>
            <span>{edge?.detail} ({edge?.url})</span>
          </div>
          <button type="button" className="ajm-button ajm-button--ghost" onClick={() => setEdgeDismissed(true)}>
            <X size={14} /> Dismiss
          </button>
        </div>
      ) : null}

      {/* M8: neither clipboard path worked (plain HTTP, denied permission). A read-only input is
          selectable with the keyboard, so the link is still copyable by hand. */}
      {copyFallback ? (
        <div className="ajm-banner ajm-banner--info ajm-banner--shell" role="status" data-copy-fallback="">
          <div>
            <strong>The link could not be copied automatically.</strong>
            <input
              className="ajm-copy-fallback"
              readOnly
              value={copyFallback}
              aria-label="Link to this view"
              onFocus={(event) => event.currentTarget.select()}
            />
          </div>
          <button type="button" className="ajm-button ajm-button--ghost" onClick={() => setCopyFallback(null)}>
            <X size={14} /> Dismiss
          </button>
        </div>
      ) : null}

      {tab === 'audit' ? <AuditView meta={meta} notify={notify} /> : null}
      {tab === 'about' ? <AboutView meta={meta} /> : null}
      {tab === 'admin' ? <AdminView meta={meta} /> : null}
      {tab === 'jobs' || !['audit', 'about', 'admin'].includes(tab) ? (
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
          onOpenJob={(id) => router.openJob(id)}
          onCloseJob={() => router.closeJob()}
          autoRefresh={autoRefresh}
          refreshSignal={refreshSignal}
          onStatus={onStatus}
          notify={notify}
        />
      ) : null}
      </div>

      <ElevationDialog
        open={elevationOpen}
        maxMinutes={meta.elevation?.maxMinutes ?? 120}
        minReasonLength={meta.limits.minReasonLength}
        busy={elevationBusy}
        error={elevationError}
        onCancel={() => setElevationOpen(false)}
        onConfirm={enableWrites}
      />

      <ToastViewport toasts={toasts} onDismiss={dismiss} />

      <LiveRegions polite={live.polite} assertive={live.assertive} />

      <CommandPalette
        open={paletteOpen}
        commands={paletteCommands}
        jobs={loadedJobs.current}
        onSearchJobs={searchJobs}
        onOpenJob={(job) => router.openJob(job.id)}
        onClose={() => setPaletteOpen(false)}
      />
    </div>
  );
}

function LoadingScreen({ motion }: { motion: MotionLevel }) {
  return (
    <div className="ajm-shell ajm-shell--loading" data-motion={motion}>
      <div className="ajm-loading-card">
        <div className="ajm-brand__mark">JM</div>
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

function AccessScreen({ error, motion }: { error: Error; motion: MotionLevel }) {
  const apiError = error instanceof ApiError ? error : undefined;
  const unauthorized = apiError?.status === 401;
  return (
    <div className="ajm-shell ajm-shell--centered" data-motion={motion}>
      <div className="ajm-access-card">
        <div className="ajm-access-card__icon">
          {unauthorized ? <LogIn size={26} /> : <ShieldAlert size={26} />}
        </div>
        <h1>{unauthorized ? 'Sign in to AEM' : 'Jobs console access required'}</h1>
        <p>
          {unauthorized
            ? 'Your session is not authenticated. Sign in to the author instance and reload this page.'
            : 'Your user is not a member of a group listed in this console\u2019s configuration. The add-on ships no groups of its own — ask an AEM administrator to add your group to one of these keys (AEM Job Manager OSGi configuration):'}
        </p>
        {!unauthorized ? (
          <ul className="ajm-access-groups">
            <li><code>viewerGroups</code><span>read jobs and details</span></li>
            <li><code>operatorGroups</code><span>stop, retry and requeue</span></li>
            <li><code>adminGroups</code><span>remove history and read audit</span></li>
          </ul>
        ) : null}
        {apiError && apiError.status >= 500 ? (
          <p className="ajm-inline-error"><AlertTriangle size={14} /> {apiError.message}</p>
        ) : null}
        <div className="ajm-access-actions">
          <a className="ajm-button ajm-button--primary" href={`/libs/granite/core/content/login.html?resource=${encodeURIComponent(window.location.pathname)}`}>
            {unauthorized ? 'Sign in' : 'Open AEM login'}
          </a>
          <button type="button" className="ajm-button ajm-button--ghost" onClick={() => window.location.reload()}>
            Reload
          </button>
        </div>
      </div>
    </div>
  );
}
