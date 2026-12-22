import { memo, useRef, type ReactNode } from 'react';
import { Bookmark, ChevronDown, Moon, RefreshCw, Search, ShieldCheck, SlidersHorizontal, Sun, X } from 'lucide-react';
import { ViewBar } from './ViewBar';
import type { ViewDef } from '../lib/views';
import type { Meta } from '../api/types';
import { formatTime, relativeTime } from '../lib/format';
import { readStoredView } from '../lib/route';
import { readTab } from '../lib/urlState';
import { useDismissDetails } from '../lib/useDismissDetails';
import { useMenuPlacement } from '../lib/useMenuPlacement';
import { useStatus } from '../lib/statusStore';
import { findView } from '../lib/views';
import type { TimeZonePref } from '../lib/timezone';

/**
 * A topbar popover on `<details>`: keyboard-reachable without a focus trap, and Escape or a click
 * outside closes it. One open at a time is not enforced — two small panels do not fight for the
 * same space.
 */
function Menu({ label, ariaLabel, icon, children, className }: Readonly<{
  label: string;
  ariaLabel?: string;
  icon?: ReactNode;
  children: ReactNode;
  className?: string;
}>) {
  const ref = useRef<HTMLDetailsElement>(null);
  useDismissDetails(ref);
  // Phone widths: pin the panel inside the viewport instead of anchoring it past the left edge.
  useMenuPlacement(ref);
  const name = ariaLabel ?? label;
  const menuClassName = className ? `ajm-menu ${className}` : 'ajm-menu';
  return (
    <details
      className={menuClassName}
      ref={ref}
      style={{ minWidth: 0, maxWidth: '100%' }}
    >
      <summary
        className="ajm-menu__summary"
        aria-label={name}
        title={name}
        style={{ minWidth: 0, maxWidth: className === 'ajm-account' ? 'min(240px, 40vw)' : '100%' }}
      >
        {icon}
        <span
          className="ajm-menu__text"
          style={{ minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}
        >
          {label}
        </span>
        {/* Every disclosure in the console ends in this chevron, and it turns over when open. */}
        <ChevronDown size={14} className="ajm-chevron" aria-hidden="true" />
      </summary>
      <div className="ajm-menu__body" style={{ minWidth: 0 }}>{children}</div>
    </details>
  );
}

/** Elevation is offered to an administrator on a writable tier who is not impersonating. */
export function canOfferEnableWrites(meta: Meta): boolean {
  return !meta.capabilities.writable
    && meta.capabilities.role === 'admin'
    && !meta.impersonation?.impersonating
    && meta.topology?.tier !== 'publish'
    && !meta.topology?.publish;
}

/** The view filtering the list, as the chrome names it (F26). */
export interface ActiveView {
  id: string;
  name: string;
}

/** What each tab is called in the rail, so the breadcrumb and the rail use one vocabulary. */
const TAB_LABEL: Record<string, string> = {
  jobs: 'Jobs',
  trigger: 'Trigger job',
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
 * built-in presets. A *team* view's name is not in storage (its record lives in the repository),
 * so the shell passes `activeView` from the list it already has for those.
 */
function storedActiveView(): ActiveView | null {
  const id = readStoredView();
  if (!id) return null;
  const view = findView(id);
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
function Crumbs({ consoleTitle, tab }: Readonly<{ consoleTitle: string; tab: string }>) {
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
function ViewChip({ view, onClear }: Readonly<{ view: ActiveView; onClear?: () => void }>) {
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

function WritesStatus({ meta, remainingMinutes, elevationBusy, onEnableWrites, onDisableWrites }: Readonly<{
  meta: Meta;
  remainingMinutes: number | null;
  elevationBusy: boolean;
  onEnableWrites: () => void;
  onDisableWrites: () => void;
}>) {
  if (meta.elevation?.active) {
    return (
      <span className="ajm-writes ajm-writes--on" data-elevation-minutes={remainingMinutes ?? ''}>
        <ShieldCheck size={13} aria-hidden="true" />
        Writes on{remainingMinutes !== null ? ` · ${remainingMinutes} min` : ''} until{' '}
        {meta.elevation.expiresAt ? formatTime(meta.elevation.expiresAt) : '?'}
        {meta.elevation.ticket ? ` · ${meta.elevation.ticket}` : ''}
        <button type="button" className="ajm-link" onClick={onDisableWrites} disabled={elevationBusy}>
          Disable
        </button>
      </span>
    );
  }
  if (canOfferEnableWrites(meta)) {
    return (
      <button type="button" className="ajm-button ajm-button--secondary" onClick={onEnableWrites}>
        <ShieldCheck size={14} aria-hidden="true" /> Enable writes
      </button>
    );
  }
  const title = meta.capabilities.writable
    ? 'Writes are on: stop, retry, requeue and remove are allowed by mode and role'
    : 'This instance cannot write: every action is refused';
  return (
    <span className="ajm-writes" title={title}>
      {meta.capabilities.writable ? 'Writes are on' : 'Writes are off (read-only mode)'}
    </span>
  );
}

function ImpersonationNotice({ meta, effectiveUser }: Readonly<{ meta: Meta; effectiveUser: string }>) {
  const impersonation = meta.impersonation;
  if (!impersonation?.impersonating) return null;
  const impersonator = impersonation.impersonator ?? null;
  return (
    <output className="ajm-banner ajm-banner--warning ajm-impersonation" aria-live="polite" data-impersonating="true">
      {impersonator ? `${impersonator} impersonating ${effectiveUser}` : `Impersonation session active for ${effectiveUser}`}
    </output>
  );
}

function ViewsMenu({ onApplyView, views, activeViewId, canSaveView, currentUserId, isAdmin,
  onSaveView, onEditView, onDeleteView }: Readonly<{
  onApplyView?: (view: ViewDef) => void;
  views?: ViewDef[];
  activeViewId?: string | null;
  canSaveView?: boolean;
  currentUserId?: string;
  isAdmin?: boolean;
  onSaveView?: (name: string) => string | undefined | Promise<string | undefined>;
  onEditView?: (
    id: string,
    name: string,
    replaceFilters: boolean,
  ) => string | undefined | Promise<string | undefined>;
  onDeleteView?: (id: string) => void | Promise<void>;
}>) {
  if (!onApplyView) return null;
  // When the shell wires management callbacks, administrators also get the controls here while
  // writes are off, disabled with the reason, so the management path is discoverable everywhere.
  const canManageViews = Boolean(isAdmin && onSaveView);
  return (
    <Menu label="Views" ariaLabel="Views" icon={<Bookmark size={15} aria-hidden="true" />}>
      {/* Read-only viewers get the apply-only summary; an administrator with effective writes can
          create, edit and remove saved views right here as well as in Admin. */}
      <ViewBar
        views={views ?? []}
        activeId={activeViewId ?? null}
        canSave={canSaveView ?? false}
        currentUserId={currentUserId}
        isAdmin={isAdmin ?? false}
        manage={canManageViews}
        variant="menu"
        onApply={onApplyView}
        onSave={onSaveView}
        onEdit={onEditView}
        onDelete={onDeleteView}
      />
    </Menu>
  );
}

/**
 * The console topbar: where you are, what is writable, who you are, and the controls that are a
 * preference rather than a workflow step (saved views, theme, refresh cadence). Motion is not one of
 * them: it follows the operating system (`lib/motion.ts`).
 */
export const Topbar = memo(function Topbar({
  meta,
  autoRefresh,
  onAutoRefresh,
  theme,
  onTheme,
  timezone,
  onTimezone,
  views,
  activeViewId,
  canSaveView,
  currentUserId,
  isAdmin,
  onApplyView,
  onSaveView,
  onEditView,
  onDeleteView,
  announceChanges,
  onAnnounceChanges,
  onRefresh,
  onPalette,
  onEnableWrites,
  onDisableWrites,
  elevationBusy,
  tab,
  activeView,
  onClearView,
}: Readonly<{
  meta: Meta;
  autoRefresh: number;
  onAutoRefresh: (seconds: number) => void;
  theme: 'light' | 'dark';
  onTheme: () => void;
  /** Display zone for absolute times (#5). Defaults to local when omitted. */
  timezone?: TimeZonePref;
  onTimezone?: (pref: TimeZonePref) => void;
  /** Triage views beside Preferences (#1 refinement): offered on every tab; absent = no menu. */
  views?: ViewDef[];
  activeViewId?: string | null;
  canSaveView?: boolean;
  currentUserId?: string;
  isAdmin?: boolean;
  onApplyView?: (view: ViewDef) => void;
  onSaveView?: (name: string) => string | undefined | Promise<string | undefined>;
  onEditView?: (
    id: string,
    name: string,
    replaceFilters: boolean,
  ) => string | undefined | Promise<string | undefined>;
  onDeleteView?: (id: string) => void | Promise<void>;
  announceChanges: boolean;
  onAnnounceChanges: (enabled: boolean) => void;
  onRefresh: () => void;
  onPalette: () => void;
  onEnableWrites: () => void;
  onDisableWrites: () => void;
  elevationBusy: boolean;
  /** The tab on screen. Falls back to the stored tab (`aem.jobmanager.tab`). */
  tab?: string;
  /**
   * The view the list is filtered by, or null. Falls back to the stored view id
   * (`aem.jobmanager.view`) resolved against the built-in views.
   */
  activeView?: ActiveView | null;
  /** Clear the applied view. Without it the chip is read-only: it has no × to offer. */
  onClearView?: () => void;
}>) {  // Subscribed here, not passed from App: the refresh state changes on every poll.
  const { refreshing, lastUpdated } = useStatus();

  const rawExpiresAt = meta.elevation?.expiresAt ? new Date(meta.elevation.expiresAt).getTime() : null;
  const expiresAt = rawExpiresAt !== null && Number.isFinite(rawExpiresAt) ? rawExpiresAt : null;
  const remainingMinutes = expiresAt === null ? null : Math.max(0, Math.ceil((expiresAt - Date.now()) / 60_000));
  const initials = meta.user.id.slice(0, 2).toUpperCase();
  const effectiveUser = meta.impersonation?.effectiveUser ?? meta.user.id;
  const currentTab = tabOnScreen(tab);
  const applied = activeView === undefined ? storedActiveView() : activeView;

  return (
    <header className="ajm-topbar">
      <Crumbs consoleTitle={meta.title} tab={currentTab} />
      <span className="ajm-topbar__spacer" />

      <WritesStatus
        meta={meta}
        remainingMinutes={remainingMinutes}
        elevationBusy={elevationBusy}
        onEnableWrites={onEnableWrites}
        onDisableWrites={onDisableWrites}
      />

      <ImpersonationNotice meta={meta} effectiveUser={effectiveUser} />

      <div className="ajm-role-wrapper">
        <span className={`ajm-role ajm-role--${meta.capabilities.role}`}>{meta.capabilities.role}</span>
      </div>

      {/* A view filters the job list, so the chip is jobs-only: on Audit or About it would name a
          preset applied to a list that is not on screen. */}
      {currentTab === 'jobs' && applied ? <ViewChip view={applied} onClear={onClearView} /> : null}

      <ViewsMenu
        onApplyView={onApplyView}
        views={views}
        activeViewId={activeViewId}
        canSaveView={canSaveView}
        currentUserId={currentUserId}
        isAdmin={isAdmin}
        onSaveView={onSaveView}
        onEditView={onEditView}
        onDeleteView={onDeleteView}
      />

      <Menu label="Preferences" icon={<SlidersHorizontal size={15} aria-hidden="true" />}>
        <div className="ajm-prefs">
          <div className="ajm-prefs__row">
            <span className="ajm-prefs__label" id="ajm-pref-theme">Theme</span>
            <button
              type="button"
              className="ajm-button ajm-button--ghost"
              aria-label={`Theme: ${theme === 'dark' ? 'dark, switch to light' : 'light, switch to dark'}`}
              onClick={onTheme}
            >
              {theme === 'dark' ? <Sun size={14} /> : <Moon size={14} />} {theme === 'dark' ? 'Light' : 'Dark'}
            </button>
          </div>
          <div className="ajm-prefs__row">
            <span className="ajm-prefs__label">Time zone</span>
            <select
              aria-label="Time zone for displayed times"
              value={timezone ?? 'local'}
              onChange={(event) => onTimezone?.(event.target.value as TimeZonePref)}
            >
              <option value="local">Local</option>
              <option value="utc">UTC</option>
            </select>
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
                // The visible label is "Screen reader"; the name says what the setting does.
                aria-label="Announce job changes to the screen reader"
                checked={announceChanges}
                onChange={(event) => onAnnounceChanges(event.target.checked)}
              />
              {'Screen reader'}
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

      {/* No aria-label: a role-less span cannot carry one (axe aria-prohibited-attr), and the
          visible user id below already names the account. */}
      <span className="ajm-account ajm-account--static" title={meta.user.id}>
        <span className="ajm-who__avatar" aria-hidden="true">{initials}</span>
        <span className="ajm-account__name">{meta.user.id}</span>
      </span>
    </header>
  );
});
