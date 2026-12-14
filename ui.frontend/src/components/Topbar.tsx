import { useEffect, useRef, type ReactNode } from 'react';
import { Moon, RefreshCw, Search, ShieldCheck, SlidersHorizontal, Sun, X } from 'lucide-react';
import type { Meta } from '../api/types';
import { formatTime, relativeTime } from '../lib/format';
import { readStoredView } from '../lib/route';
import { readTab } from '../lib/urlState';
import { findView, readSavedViews } from '../lib/views';

/**
 * A topbar popover on `<details>`: keyboard-reachable without a focus trap, and Escape closes it.
 * One open at a time is not enforced — two small panels do not fight for the same space.
 */
function Menu({ label, icon, children, className }: {
  label: string;
  icon?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  const ref = useRef<HTMLDetailsElement>(null);
  useEffect(() => {
    const node = ref.current;
    if (!node) return undefined;
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && node.open) {
        event.stopPropagation();
        node.open = false;
        node.querySelector('summary')?.focus();
      }
    };
    node.addEventListener('keydown', onKey);
    return () => node.removeEventListener('keydown', onKey);
  }, []);
  return (
    <details className={`ajm-menu${className ? ` ${className}` : ''}`} ref={ref}>
      <summary className="ajm-menu__summary" aria-label={label} title={label}>
        {icon}
        <span className="ajm-menu__text">{label}</span>
      </summary>
      <div className="ajm-menu__body">{children}</div>
    </details>
  );
}

/** The view filtering the list, as the chrome names it (F26). */
export interface ActiveView {
  id: string;
  name: string;
}

/** What each tab is called in the rail, so the breadcrumb and the rail use one vocabulary. */
const TAB_LABEL: Record<string, string> = {
  jobs: 'Jobs',
  audit: 'Audit',
  about: 'About',
  admin: 'Admin',
};

const CRUMB_SEPARATOR = '·';

/**
 * The tab on screen.
 *
 * The tab is console state (`aem.jobmanager.tab`, written by exactly one place — `useRoute.commit`
 * in `lib/route.ts`), so the chrome can name the current page from storage. A shell that passes
 * `tab` makes it a plain prop and this read disappears.
 */
function tabOnScreen(tab: string | undefined): string {
  return tab ?? readTab();
}

/**
 * The applied view, resolved from storage for the same reason.
 *
 * `aem.jobmanager.view` holds the id of the preset last applied; the name is resolved against the
 * built-in presets and this browser's saved views. A *team* view's name is not in storage (its
 * record lives in the repository), so the shell passes `activeView` from the list it already has
 * for those.
 */
function storedActiveView(instanceId: string): ActiveView | null {
  const id = readStoredView();
  if (!id) return null;
  const view = findView(id, readSavedViews(instanceId));
  return view ? { id: view.id, name: view.name } : null;
}

/**
 * The breadcrumb: `Tools · <console> · <page>` (F20).
 *
 * It used to read `Tools · <console title>` on every tab, so Audit, About and Admin all claimed to
 * be Jobs — the one piece of chrome that answered "where am I?" answered wrong. The last crumb is
 * the page on screen and carries `aria-current="page"`; the console title is only repeated when it
 * is not the page itself (`Tools · Jobs`, not `Tools · Jobs · Jobs`). The whole trail is also the
 * `title`, so a narrow topbar that ellipsises it still answers on hover, and the trail survives the
 * rail being collapsed (which hides the rail's own brand).
 */
function Crumbs({ consoleTitle, tab }: { consoleTitle: string; tab: string }) {
  const page = TAB_LABEL[tab] ?? consoleTitle;
  const isConsoleRoot = page === consoleTitle;
  const trail = isConsoleRoot ? page : `${consoleTitle} ${CRUMB_SEPARATOR} ${page}`;
  return (
    <nav className="ajm-crumbs" aria-label="Breadcrumb" title={`Tools ${CRUMB_SEPARATOR} ${trail}`}>
      <span className="ajm-crumbs__root">Tools</span>{' '}
      <span className="ajm-crumbs__sep" aria-hidden="true">{CRUMB_SEPARATOR}</span>{' '}
      {isConsoleRoot ? null : (
        <>
          <span className="ajm-crumbs__trail">{consoleTitle}</span>{' '}
          <span className="ajm-crumbs__sep" aria-hidden="true">{CRUMB_SEPARATOR}</span>{' '}
        </>
      )}
      <b className="ajm-crumbs__page" aria-current="page">{page}</b>
    </nav>
  );
}

/**
 * The applied view, named in the chrome (F26).
 *
 * The triage presets live in a menu, and a menu shows nothing about what is applied — an operator
 * had to open it and look for a highlight to know whether the list was filtered by "Needs triage"
 * or by their own last click. The chip names it where the list is, and the × clears back to the
 * default view (every row, last 24 hours).
 */
function ViewChip({ view, onClear }: { view: ActiveView; onClear?: () => void }) {
  return (
    <span className="ajm-view-chip" data-active-view={view.id}>
      <span className="ajm-view-chip__label">View:</span>{' '}
      <b className="ajm-view-chip__name">{view.name}</b>
      {onClear ? (
        <button
          type="button"
          className="ajm-icon-button ajm-view-chip__clear"
          onClick={onClear}
          aria-label={`Clear view ${view.name}`}
          title={`Clear ${view.name} and show the default view`}
        >
          <X size={12} aria-hidden="true" />
        </button>
      ) : null}
    </span>
  );
}

/**
 * The console topbar: where you are, what is writable, who you are, and the controls that are a
 * preference rather than a workflow step (saved views, theme, refresh cadence). Motion is not one of
 * them: it follows the operating system (`lib/motion.ts`).
 */
export function Topbar({
  meta,
  autoRefresh,
  onAutoRefresh,
  theme,
  onTheme,
  refreshing,
  lastUpdated,
  announceChanges,
  onAnnounceChanges,
  onRefresh,
  onPalette,
  onEnableWrites,
  onDisableWrites,
  elevationBusy,
  views,
  tab,
  activeView,
  onClearView,
}: {
  meta: Meta;
  autoRefresh: number;
  onAutoRefresh: (seconds: number) => void;
  theme: 'light' | 'dark';
  onTheme: () => void;
  refreshing: boolean;
  lastUpdated?: string;
  announceChanges: boolean;
  onAnnounceChanges: (enabled: boolean) => void;
  onRefresh: () => void;
  onPalette: () => void;
  onEnableWrites: () => void;
  onDisableWrites: () => void;
  elevationBusy: boolean;
  /** The saved/built-in views body; rendered in the Saved views menu on the jobs tab only. */
  views?: ReactNode;
  /** The tab on screen. Falls back to the stored tab (`aem.jobmanager.tab`). */
  tab?: string;
  /**
   * The view the list is filtered by, or null. Falls back to the stored view id
   * (`aem.jobmanager.view`) resolved against the built-in and personal views.
   */
  activeView?: ActiveView | null;
  /** Clear the applied view. Without it the chip is read-only: it has no × to offer. */
  onClearView?: () => void;
}) {
  const expiresAt = meta.elevation?.expiresAt ? new Date(meta.elevation.expiresAt).getTime() : null;
  const remainingMinutes = expiresAt === null ? null : Math.max(0, Math.ceil((expiresAt - Date.now()) / 60_000));
  const initials = meta.user.id.slice(0, 2).toUpperCase();
  const canEnableWrites = !meta.capabilities.writable
    && meta.capabilities.role === 'admin'
    && meta.elevation?.allowElevation;
  const currentTab = tabOnScreen(tab);
  const applied = activeView === undefined ? storedActiveView(meta.instanceId) : activeView;

  return (
    <header className="ajm-topbar">
      <Crumbs consoleTitle={meta.title} tab={currentTab} />
      <span className="ajm-topbar__spacer" />

      {meta.elevation?.active ? (
        <span className="ajm-writes ajm-writes--on" data-elevation-minutes={remainingMinutes ?? ''}>
          <ShieldCheck size={13} aria-hidden="true" />
          Writes on{remainingMinutes !== null ? ` · ${remainingMinutes} min` : ''} until{' '}
          {meta.elevation.expiresAt ? formatTime(meta.elevation.expiresAt) : '?'}
          {meta.elevation.ticket ? ` · ${meta.elevation.ticket}` : ''}
          <button type="button" className="ajm-link" onClick={onDisableWrites} disabled={elevationBusy}>
            Disable
          </button>
        </span>
      ) : canEnableWrites ? (
        <button type="button" className="ajm-button ajm-button--secondary" onClick={onEnableWrites}>
          <ShieldCheck size={14} aria-hidden="true" /> Enable writes
        </button>
      ) : (
        <span className="ajm-writes" title="This instance cannot write: every action is refused">
          {meta.capabilities.writable ? 'Writes are on' : 'Writes are off (read-only mode)'}
        </span>
      )}

      <span className={`ajm-role ajm-role--${meta.capabilities.role}`}>{meta.capabilities.role}</span>

      {/* A view filters the job list, so the chip is jobs-only: on Audit or About it would name a
          preset applied to a list that is not on screen. */}
      {currentTab === 'jobs' && applied ? <ViewChip view={applied} onClear={onClearView} /> : null}

      {views ? (
        <Menu label="Saved views" icon={<span className="ajm-menu__chev" aria-hidden="true" />}>
          {views}
        </Menu>
      ) : null}

      <Menu label="Preferences" icon={<SlidersHorizontal size={15} aria-hidden="true" />}>
        <div className="ajm-prefs">
          <div className="ajm-prefs__row">
            <span className="ajm-prefs__label">Theme</span>
            <button type="button" className="ajm-button ajm-button--ghost" onClick={onTheme}>
              {theme === 'dark' ? <Sun size={14} /> : <Moon size={14} />} {theme === 'dark' ? 'Light' : 'Dark'}
            </button>
          </div>
          <div className="ajm-prefs__row">
            <span className="ajm-prefs__label">Auto-refresh</span>
            <select
              aria-label="Auto-refresh"
              value={autoRefresh}
              onChange={(event) => onAutoRefresh(Number(event.target.value))}
            >
              <option value={0}>Off</option>
              <option value={5}>Every 5s</option>
              <option value={10}>Every 10s</option>
              <option value={30}>Every 30s</option>
              <option value={60}>Every 60s</option>
            </select>
          </div>
          <div className="ajm-prefs__row">
            <span className="ajm-prefs__label">Announce changes</span>
            <label className="ajm-toggle ajm-toggle--inline">
              <input
                type="checkbox"
                checked={announceChanges}
                onChange={(event) => onAnnounceChanges(event.target.checked)}
              />
              Screen reader
            </label>
          </div>
        </div>
      </Menu>

      <button
        type="button"
        className="ajm-icon-button"
        onClick={onRefresh}
        disabled={refreshing}
        aria-label="Refresh"
        title={lastUpdated ? `Updated ${relativeTime(lastUpdated)}` : 'Refresh'}
      >
        <RefreshCw size={16} className={refreshing ? 'ajm-spin' : undefined} />
      </button>

      <button
        type="button"
        className="ajm-icon-button"
        onClick={onPalette}
        aria-label="Search and commands"
        aria-keyshortcuts="Meta+K Control+K"
        title="Search and commands (⌘K)"
      >
        <Search size={16} />
      </button>

      <div className="ajm-who" title={meta.user.id}>
        <span className="ajm-who__avatar" aria-hidden="true">{initials}</span>
        <span className="ajm-who__name">{meta.user.id}</span>
      </div>
    </header>
  );
}
