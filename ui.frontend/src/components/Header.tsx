import { Moon, RefreshCw, Sun } from 'lucide-react';
import type { Meta } from '../api/types';
import { relativeTime } from '../lib/format';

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
  lastUpdated,
  busy,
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
  lastUpdated?: string;
  busy: number;
}) {
  const tabs = [
    { id: 'jobs', label: 'Jobs' },
    ...(meta.capabilities.canViewAudit ? [{ id: 'audit', label: 'Audit' }] : []),
    { id: 'vendors', label: 'Vendors' },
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
          <button type="button" className="ajm-button ajm-button--secondary" onClick={onRefresh} disabled={refreshing}>
            <RefreshCw size={15} className={refreshing ? 'ajm-spin' : undefined} />
            Refresh
          </button>
          <button type="button" className="ajm-icon-button" onClick={onTheme} aria-label="Toggle theme">
            {theme === 'dark' ? <Sun size={17} /> : <Moon size={17} />}
          </button>
          <span className={`ajm-role ajm-role--${meta.capabilities.role}`}>{meta.capabilities.role}</span>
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
