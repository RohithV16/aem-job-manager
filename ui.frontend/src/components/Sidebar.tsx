import {
  FileClock,
  Info,
  LayoutList,
  ListChecks,
  Menu,
  Play,
  ShieldCheck,
  X,
} from 'lucide-react';
import { memo, useEffect, useRef } from 'react';
import type { RefObject } from 'react';
import type { Meta } from '../api/types';
import iconUrl from '../assets/icon.svg';

export type Segment = 'now' | 'parked';

/** One pinned job as the rail renders it (#10): snapshot state, live state when known. */
export interface SidebarPin {
  id: string;
  topicLabel: string;
  state: string;
  missing?: boolean;
}

function pinAriaLabel(pin: Readonly<SidebarPin>): string {
  if (pin.missing) return `${pin.topicLabel}, no longer available`;
  return `${pin.topicLabel}, ${pin.state}`;
}

function pinStatusSuffix(pin: Readonly<SidebarPin>): string {
  if (pin.missing) return ' · unavailable';
  if (pin.state) return ` · ${pin.state.toLowerCase()}`;
  return '';
}

/**
 * The console rail (sidebar).
 *
 * One selection, one pill, no nesting: the jobs views sit under VIEW, and the
 * three pages you open *after* the queue are pinned to the bottom under SYSTEM.
 * Collapsing it keeps the icons and the current pill, so the content keeps its
 * width on a small screen.
 */
export const Sidebar = memo(function Sidebar({
  meta,
  tab,
  segment,
  counts,
  collapsed,
  onToggle,
  onTab,
  onSegment,
  pins = [],
  onOpenPin,
  onUnpinPin,
  toggleRef,
}: Readonly<{
  meta: Meta;
  tab: string;
  segment: Segment;
  counts: { jobs: number; parked: number };
  collapsed: boolean;
  onToggle: () => void;
  onTab: (tab: string) => void;
  onSegment: (segment: Segment) => void;
  /** This browser's pinned jobs (#10), rendered between the views and the system pages. */
  pins?: readonly SidebarPin[];
  onOpenPin?: (jobId: string) => void;
  onUnpinPin?: (jobId: string) => void;
  /** The shell holds the toggle so drawer dismissal can return focus to it. */
  toggleRef?: RefObject<HTMLButtonElement | null>;
}>) {
  const railRef = useRef<HTMLElement>(null);

  /**
   * The console is embedded under AEM's own header, so anything sized to the viewport (the rail,
   * the job popup) overhangs by that header's height. Measure it once (and on resize) and publish
   * it as `--ajm-console-top` for the stylesheet. Measured at mount, before any scroll, so a
   * sticky rail reports its resting position rather than 0.
   */
  useEffect(() => {
    const el = railRef.current;
    if (!el) return undefined;
    const apply = () => {
      const top = Math.max(0, Math.round(el.getBoundingClientRect().top));
      document.documentElement.style.setProperty('--ajm-console-top', `${top}px`);
    };
    apply();
    window.addEventListener('resize', apply);
    return () => window.removeEventListener('resize', apply);
  }, []);
  const parked = meta.features?.quarantine === true;
  const views: Array<{ id: Segment; label: string; icon: typeof LayoutList; count: number }> = [
    { id: 'now', label: 'Jobs', icon: LayoutList, count: counts.jobs },
    ...(parked ? [{ id: 'parked' as Segment, label: 'Parked', icon: FileClock, count: counts.parked }] : []),
  ];
  const pages = [
    ...(meta.capabilities.role === 'admin' || meta.capabilities.canViewAudit
      ? [{ id: 'audit', label: 'Audit', icon: ListChecks }]
      : []),
    { id: 'about', label: 'About', icon: Info },
    ...(meta.capabilities.role === 'admin' || meta.capabilities.canViewAudit
      ? [{ id: 'admin', label: 'Admin', icon: ShieldCheck }]
      : []),
  ];

  return (
    <aside
      ref={railRef}
      className={`ajm-rail${collapsed ? ' ajm-rail--collapsed' : ''}`}
      aria-label="Console sections"
    >
      <div className="ajm-rail__head">
        <button
          ref={toggleRef}
          type="button"
          className="ajm-rail__toggle"
          onClick={onToggle}
          aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
          aria-expanded={!collapsed}
          aria-controls="ajm-rail-tree"
          title={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
        >
          <Menu size={15} aria-hidden="true" />
        </button>
        <img className="ajm-rail__avatar" src={iconUrl} width={26} height={26} alt="" aria-hidden="true" />
        <span className="ajm-rail__brand">
          <small>Tools</small>
          <b>{meta.title}</b>
        </span>
      </div>

      <nav className="ajm-rail__tree" id="ajm-rail-tree" aria-label="Views">
        <p className="ajm-rail__label">Views</p>
        {views.map((item, index) => {
          const active = tab === 'jobs' && segment === item.id;
          const button = (
            <button
              key={item.id}
              type="button"
              className={`ajm-rail__item${active ? ' is-active' : ''}`}
              aria-current={active ? 'page' : undefined}
              // Named always, not only when collapsed: the label is `display: none` in the icon
              // rail, so without this the button's name would hang off `title`.
              aria-label={item.count > 0 ? `${item.label}, ${item.count} jobs` : item.label}
              title={collapsed ? item.label : undefined}
              onClick={() => onSegment(item.id)}
            >
              <item.icon size={15} aria-hidden="true" />
              <span className="ajm-rail__text">{item.label}</span>
            </button>
          );
          // The Trigger dashboard (#13) is pinned directly under Jobs — a peer destination of
          // its own page, never a view inside the jobs list or a panel inside a job detail.
          if (index !== 0) return button;
          const triggerActive = tab === 'trigger';
          return [
            button,
            <button
              key="trigger"
              type="button"
              className={`ajm-rail__item${triggerActive ? ' is-active' : ''}`}
              aria-current={triggerActive ? 'page' : undefined}
              aria-label="Trigger job"
              title={collapsed ? 'Trigger job' : undefined}
              onClick={() => onTab('trigger')}
            >
              <Play size={15} aria-hidden="true" />
              <span className="ajm-rail__text">Trigger job</span>
            </button>,
          ];
        })}
      </nav>

      {pins.length > 0 ? (
        <nav className="ajm-rail__tree" aria-label="Pinned jobs">
          <p className="ajm-rail__label">Pinned</p>
          {pins.map((pin) => (
            <div key={pin.id} className="ajm-rail__pin">
              <button
                type="button"
                className="ajm-rail__item ajm-rail__pin-open"
                aria-label={pinAriaLabel(pin)}
                title={collapsed ? pin.topicLabel : undefined}
                onClick={() => onOpenPin?.(pin.id)}
              >
                <span className="ajm-rail__text">
                  {pin.topicLabel}
                  <span className="ajm-muted">
                    {pinStatusSuffix(pin)}
                  </span>
                </span>
              </button>
              <button
                type="button"
                className="ajm-rail__pin-remove"
                aria-label={`Unpin ${pin.topicLabel}`}
                title={`Unpin ${pin.topicLabel}`}
                onClick={() => onUnpinPin?.(pin.id)}
              >
                <X size={12} aria-hidden="true" />
              </button>
            </div>
          ))}
        </nav>
      ) : null}

      <nav className="ajm-rail__tree ajm-rail__tree--foot" aria-label="System">
        <p className="ajm-rail__label">System</p>
        {pages.map((item) => {
          const active = tab === item.id;
          return (
            <button
              key={item.id}
              type="button"
              className={`ajm-rail__item${active ? ' is-active' : ''}`}
              aria-current={active ? 'page' : undefined}
              aria-label={item.label}
              title={collapsed ? item.label : undefined}
              onClick={() => onTab(item.id)}
            >
              <item.icon size={15} aria-hidden="true" />
              <span className="ajm-rail__text">{item.label}</span>
            </button>
          );
        })}
      </nav>
    </aside>
  );
});
