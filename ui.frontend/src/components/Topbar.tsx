import { useEffect, useRef, type ReactNode } from 'react';
import { Moon, RefreshCw, Search, ShieldCheck, SlidersHorizontal, Sun } from 'lucide-react';
import type { Meta } from '../api/types';
import { formatTime, relativeTime } from '../lib/format';
import { MOTION_LEVELS, type MotionLevel } from '../lib/motion';

const MOTION_LABELS: Record<MotionLevel, string> = { full: 'Full', subtle: 'Subtle', off: 'Off' };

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

/**
 * The console topbar: where you are, what is writable, who you are, and the controls that are a
 * preference rather than a workflow step (views, motion, theme, refresh cadence).
 */
export function Topbar({
  meta,
  autoRefresh,
  onAutoRefresh,
  theme,
  onTheme,
  motion,
  motionOsOverride,
  onMotion,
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
}: {
  meta: Meta;
  autoRefresh: number;
  onAutoRefresh: (seconds: number) => void;
  theme: 'light' | 'dark';
  onTheme: () => void;
  motion: MotionLevel;
  motionOsOverride: boolean;
  onMotion: (level: MotionLevel) => void;
  refreshing: boolean;
  lastUpdated?: string;
  announceChanges: boolean;
  onAnnounceChanges: (enabled: boolean) => void;
  onRefresh: () => void;
  onPalette: () => void;
  onEnableWrites: () => void;
  onDisableWrites: () => void;
  elevationBusy: boolean;
  /** The saved/built-in views body; rendered in the Views menu on the jobs tab only. */
  views?: ReactNode;
}) {
  const expiresAt = meta.elevation?.expiresAt ? new Date(meta.elevation.expiresAt).getTime() : null;
  const remainingMinutes = expiresAt === null ? null : Math.max(0, Math.ceil((expiresAt - Date.now()) / 60_000));
  const initials = meta.user.id.slice(0, 2).toUpperCase();
  const canEnableWrites = !meta.capabilities.writable
    && meta.capabilities.role === 'admin'
    && meta.elevation?.allowElevation;

  return (
    <header className="ajm-topbar">
      <div className="ajm-crumbs">
        Tools <span aria-hidden="true">·</span> <b>{meta.title}</b>
      </div>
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

      {views ? (
        <Menu label="Views" icon={<span className="ajm-menu__chev" aria-hidden="true" />}>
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
            <span className="ajm-prefs__label">Motion</span>
            <span className="ajm-motion" role="group" aria-label="Motion"
              title={motionOsOverride ? 'Your OS requests reduced motion — capped at subtle' : undefined}>
              {MOTION_LEVELS.map((level) => (
                <button key={level} type="button" aria-pressed={motion === level} onClick={() => onMotion(level)}>
                  {MOTION_LABELS[level]}
                </button>
              ))}
            </span>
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
        {motionOsOverride ? (
          <p className="ajm-prefs__note" role="note">
            Your operating system requests reduced motion, so animation is capped at subtle.
          </p>
        ) : null}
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
