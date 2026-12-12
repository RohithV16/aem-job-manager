import { Moon, RefreshCw, Search, ShieldCheck, Sun } from 'lucide-react';
import type { Meta } from '../api/types';
import { formatTime, relativeTime } from '../lib/format';
import { MOTION_LEVELS, type MotionLevel } from '../lib/motion';

const MOTION_LABELS: Record<MotionLevel, string> = {
  full: 'Full',
  subtle: 'Subtle',
  off: 'Off',
};

export function Header({
  meta,
  tab,
  onTab,
  onRefresh,
  refreshing,
  autoRefresh,
  onAutoRefresh,
  theme,
  onTheme,
  motion,
  motionOsOverride,
  onMotion,
  lastUpdated,
  busy,
  onEnableWrites,
  onDisableWrites,
  elevationBusy,
  onPalette,
}: {
  meta: Meta;
  tab: string;
  onTab: (tab: string) => void;
  onRefresh: () => void;
  refreshing: boolean;
  autoRefresh: number;
  onAutoRefresh: (seconds: number) => void;
  theme: 'light' | 'dark';
  onTheme: () => void;
  motion: MotionLevel;
  motionOsOverride: boolean;
  onMotion: (level: MotionLevel) => void;
  lastUpdated?: string;
  onEnableWrites: () => void;
  onDisableWrites: () => void;
  elevationBusy: boolean;
  busy: number;
  /** F3.6: opens the command palette; the shortcut is ⌘K/Ctrl-K. */
  onPalette?: () => void;
}) {
  // M6: the banner must not outlive the grant. `useMeta` polls while a grant is live, and the
  // remaining minutes are derived from `expiresAt` rather than from the time the page loaded.
  const elevationExpiresAt = meta.elevation?.expiresAt ? new Date(meta.elevation.expiresAt).getTime() : null;
  const remainingMinutes = elevationExpiresAt === null
    ? null
    : Math.max(0, Math.ceil((elevationExpiresAt - Date.now()) / 60_000));
  const tickets = meta.elevation?.ticket ? ` · ${meta.elevation.ticket}` : '';
  const tabs = [
    { id: 'jobs', label: 'Jobs' },
    ...(meta.capabilities.canViewAudit ? [{ id: 'audit', label: 'Audit' }] : []),
    { id: 'about', label: 'About' },
  ];
  return (
    <header className="ajm-header">
      <div className="ajm-header__top">
        <div className="ajm-brand">
          <div className="ajm-brand__mark" aria-hidden="true">AJM</div>
          <div>
            <div className="ajm-breadcrumb">Tools <span>/</span> {meta.title}</div>
            <div className="ajm-brand__title">
              {meta.title}
              <span className={`ajm-live ${busy > 0 ? 'ajm-live--busy' : ''}`}>
                <span className="ajm-live__dot" />
                {busy > 0 ? `${busy} in progress` : 'Idle'}
              </span>
            </div>
            <div className="ajm-brand__meta">
              <span>AEM Job Manager</span>
              <span className="ajm-dot-sep" />
              <span className="ajm-mono">{meta.instanceId}</span>
              {meta.runModes ? (
                <>
                  <span className="ajm-dot-sep" />
                  <span>{meta.runModes.split(',').filter((mode) => mode !== 'author').join(', ') || 'author'}</span>
                </>
              ) : null}
              {/* F5.3: the environment is part of the identity, and an unresolved placeholder is
                  called out here so it is never mistaken for a real environment name. */}
              {meta.environment?.unresolved ? (
                <>
                  <span className="ajm-dot-sep" />
                  <span className="ajm-env ajm-env--unresolved" role="status" data-environment-unresolved="true">
                    environment unresolved
                  </span>
                </>
              ) : meta.environment?.label ? (
                <>
                  <span className="ajm-dot-sep" />
                  <span className="ajm-env" data-environment={meta.environment.label}>
                    {meta.environment.label}
                  </span>
                </>
              ) : null}
              {meta.topology?.tier ? (
                <>
                  <span className="ajm-dot-sep" />
                  <span className="ajm-env" data-tier={meta.topology.tier}>
                    {meta.topology.tier}
                    {meta.topology.tier === 'publish' ? ' · read-only' : ''}
                  </span>
                </>
              ) : null}
            </div>
          </div>
        </div>

        <div className="ajm-header__actions">
          <span className="ajm-updated" title={lastUpdated ? new Date(lastUpdated).toLocaleString() : undefined}>
            {lastUpdated ? `Updated ${relativeTime(lastUpdated)}` : 'Waiting for data'}
          </span>
          <label className="ajm-select-inline">
            <span className="ajm-sr-only">Auto-refresh</span>
            <select value={autoRefresh} onChange={(event) => onAutoRefresh(Number(event.target.value))}>
              <option value={0}>Auto-refresh off</option>
              <option value={5}>Every 5s</option>
              <option value={10}>Every 10s</option>
              <option value={30}>Every 30s</option>
              <option value={60}>Every 60s</option>
            </select>
          </label>
          <button type="button" className="ajm-button ajm-button--secondary ajm-palette-trigger" onClick={onPalette} aria-keyshortcuts="Meta+K Control+K">
            <Search size={15} aria-hidden="true" />
            Search
            <kbd aria-hidden="true">⌘K</kbd>
          </button>
          <button type="button" className="ajm-button ajm-button--secondary" onClick={onRefresh} disabled={refreshing}>
            <RefreshCw size={15} className={refreshing ? 'ajm-spin' : undefined} />
            Refresh
          </button>
          <button type="button" className="ajm-icon-button" onClick={onTheme} aria-label="Toggle theme">
            {theme === 'dark' ? <Sun size={17} /> : <Moon size={17} />}
          </button>
          {meta.elevation?.active ? (
            <span className="ajm-elevation ajm-elevation--active" data-elevation-minutes={remainingMinutes ?? ''}>
              <ShieldCheck size={13} aria-hidden />
              Writes on{remainingMinutes !== null ? ` · ${remainingMinutes} min left` : ''}
              {' '}until {meta.elevation.expiresAt ? formatTime(meta.elevation.expiresAt) : '?'}
              {tickets}
              {meta.elevation.actor ? ` · ${meta.elevation.actor}` : ''}
              <button type="button" className="ajm-link" onClick={onDisableWrites} disabled={elevationBusy}>
                Disable
              </button>
            </span>
          ) : !meta.capabilities.writable && meta.capabilities.role === 'admin' && meta.elevation?.allowElevation ? (
            <button type="button" className="ajm-button ajm-button--secondary" onClick={onEnableWrites}>
              <ShieldCheck size={14} aria-hidden /> Enable writes
            </button>
          ) : null}
          <span className={`ajm-role ajm-role--${meta.capabilities.role}`}>{meta.capabilities.role}</span>

          {/* A preference, not a workflow action: it sits last, after every control the job depends on. */}
          <div
            className="ajm-motion"
            role="group"
            aria-label="Motion"
            title={
              motionOsOverride
                ? 'Your operating system requests reduced motion — animation is capped at subtle'
                : 'Animation: full, subtle or off'
            }
          >
            {MOTION_LEVELS.map((level) => (
              <button
                key={level}
                type="button"
                aria-pressed={motion === level}
                onClick={() => onMotion(level)}
              >
                {MOTION_LABELS[level]}
              </button>
            ))}
          </div>
          {motionOsOverride ? (
            <span className="ajm-sr-only">
              Your operating system requests reduced motion, so animation is capped at subtle.
            </span>
          ) : null}
        </div>
      </div>

      <nav className="ajm-tabs" aria-label="Sections">
        {tabs.map((item) => (
          <button
            key={item.id}
            type="button"
            className={`ajm-tab ${tab === item.id ? 'ajm-tab--active' : ''}`}
            aria-current={tab === item.id ? 'page' : undefined}
            onClick={() => onTab(item.id)}
          >
            {item.label}
          </button>
        ))}
      </nav>
    </header>
  );
}
