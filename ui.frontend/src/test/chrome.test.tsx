import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Meta } from '../api/types';
import { Sidebar } from '../components/Sidebar';
import { Topbar } from '../components/Topbar';
import { defaultFilters } from '../lib/urlState';
import type { ViewDef } from '../lib/views';

const meta = (over: Partial<Meta> = {}): Meta => ({
  title: 'Jobs', version: '1.0.0', instanceId: 'instance-1', generatedAt: '2026-12-11T09:00:00Z',
  csrfTokenUrl: '/libs/granite/csrf/token.json', user: { id: 'admin', role: 'admin' },
  capabilities: {
    role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true,
    canRequeue: true, canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
  },
  topics: [],
  defaults: { scope: 'custom', limit: 100 },
  limits: { maxLimit: 500, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
  features: { quarantine: true },
  readOnlyMode: false,
  runModes: 'author',
  ...over,
});

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

describe('the sidebar rail (#1/#10/#13)', () => {
  const base = {
    meta: meta(),
    tab: 'jobs',
    segment: 'now' as const,
    counts: { jobs: 2, parked: 1 },
    collapsed: false,
    onToggle: vi.fn(),
    onTab: vi.fn(),
    onSegment: vi.fn(),
  };

  it('pins Trigger job under Jobs in place of the removed Scheduled segment', () => {
    render(<Sidebar {...base} />);
    const nav = screen.getByRole('navigation', { name: 'Views' });
    const labels = within(nav).getAllByRole('button').map((button) => button.getAttribute('aria-label'));
    expect(labels).toEqual(['Jobs, 2 jobs', 'Trigger job', 'Parked, 1 jobs']);
    expect(screen.queryByRole('button', { name: /Scheduled/ })).toBeNull();

    fireEvent.click(within(nav).getByRole('button', { name: 'Trigger job' }));
    expect(base.onTab).toHaveBeenCalledWith('trigger');
    fireEvent.click(within(nav).getByRole('button', { name: 'Parked, 1 jobs' }));
    expect(base.onSegment).toHaveBeenCalledWith('parked');
  });

  it('renders the Pinned section and lets the operator open or unpin a job', () => {
    const onOpenPin = vi.fn();
    const onUnpinPin = vi.fn();
    render(
      <Sidebar
        {...base}
        pins={[
          { id: 'p1', topicLabel: 'Payments Import', state: 'ACTIVE' },
          { id: 'p2', topicLabel: 'Orders', state: 'FAILED', missing: true },
        ]}
        onOpenPin={onOpenPin}
        onUnpinPin={onUnpinPin}
      />,
    );
    const pins = screen.getByRole('navigation', { name: 'Pinned jobs' });
    expect(within(pins).getByText(/Payments Import/)).toBeInTheDocument();
    expect(within(pins).getByText(/· unavailable/)).toBeInTheDocument();

    fireEvent.click(within(pins).getByRole('button', { name: 'Payments Import, ACTIVE' }));
    expect(onOpenPin).toHaveBeenCalledWith('p1');
    fireEvent.click(within(pins).getByRole('button', { name: 'Unpin Payments Import' }));
    expect(onUnpinPin).toHaveBeenCalledWith('p1');
    expect(within(pins).getByRole('button', { name: 'Orders, no longer available' })).toBeInTheDocument();
  });

  it('toggles the icon rail and shows the active trigger destination', () => {
    render(<Sidebar {...base} tab="trigger" />);
    fireEvent.click(screen.getByRole('button', { name: 'Collapse sidebar' }));
    expect(base.onToggle).toHaveBeenCalled();
    const nav = screen.getByRole('navigation', { name: 'Views' });
    expect(within(nav).getByRole('button', { name: 'Trigger job' })).toHaveAttribute('aria-current', 'page');
    expect(within(nav).getByRole('button', { name: /Jobs/ })).not.toHaveAttribute('aria-current');
  });

  it('renders no pins section when no pins are passed', () => {
    render(<Sidebar {...base} />);
    expect(screen.queryByRole('navigation', { name: 'Pinned jobs' })).toBeNull();
  });
});

describe('the topbar views dropdown and time zone (#1/#5)', () => {
  const view: ViewDef = {
    id: 'needs-triage', name: 'Needs triage', description: 'Failures from the last 7 days',
    builtin: true, filters: defaultFilters,
  };
  const topbarProps = {
    meta: meta(),
    autoRefresh: 30,
    onAutoRefresh: vi.fn(),
    theme: 'light' as const,
    onTheme: vi.fn(),
    announceChanges: true,
    onAnnounceChanges: vi.fn(),
    onRefresh: vi.fn(),
    onPalette: vi.fn(),
    onEnableWrites: vi.fn(),
    onDisableWrites: vi.fn(),
    elevationBusy: false,
  };

  it('offers team views beside Preferences, applies one and survives missing save/delete wiring', () => {
    const onApplyView = vi.fn();
    render(
      <Topbar
        {...topbarProps}
        views={[view]}
        activeViewId="needs-triage"
        canSaveView={false}
        currentUserId="admin"
        isAdmin
        onApplyView={onApplyView}
      />,
    );

    const viewsRegion = screen.getByRole('region', { name: 'Views' });
    const apply = within(viewsRegion).getByRole('button', { name: 'Needs triage' });
    expect(apply).toHaveAttribute('aria-current', 'page');
    fireEvent.click(apply);
    expect(onApplyView).toHaveBeenCalledWith(view);

    // No onSaveView/onDeleteView passed: the bar falls back to no-op handlers (save disabled,
    // no delete offered because canSaveView=false for this role).
    expect(within(viewsRegion).getByRole('button', { name: /Save view/ })).toBeDisabled();
    expect(within(viewsRegion).queryByRole('button', { name: /Delete view/ })).toBeNull();
  });

  it('offers the save and delete actions when the admin wiring is present', () => {
    const onSaveView = vi.fn(() => undefined);
    const onDeleteView = vi.fn();
    render(
      <Topbar
        {...topbarProps}
        views={[{ ...view, builtin: false, kind: 'shared', createdBy: 'admin' }]}
        activeViewId={null}
        canSaveView
        currentUserId="admin"
        isAdmin
        onApplyView={vi.fn()}
        onSaveView={onSaveView}
        onDeleteView={onDeleteView}
      />,
    );
    const viewsRegion = screen.getByRole('region', { name: 'Views' });
    fireEvent.click(within(viewsRegion).getByRole('button', { name: 'Delete view Needs triage' }));
    expect(onDeleteView).toHaveBeenCalledWith('needs-triage');

    fireEvent.click(within(viewsRegion).getByRole('button', { name: /Save view/ }));
    fireEvent.change(within(viewsRegion).getByLabelText('View name'), { target: { value: 'Fresh' } });
    fireEvent.click(within(viewsRegion).getByRole('button', { name: 'Save' }));
    expect(onSaveView).toHaveBeenCalledWith('Fresh');
  });

  it('flips the display time zone from the Preferences menu', () => {
    const onTimezone = vi.fn();
    render(<Topbar {...topbarProps} timezone="local" onTimezone={onTimezone} />);
    const select = screen.getByLabelText('Time zone for displayed times');
    expect((select as HTMLSelectElement).value).toBe('local');
    fireEvent.change(select, { target: { value: 'utc' } });
    expect(onTimezone).toHaveBeenCalledWith('utc');

    // Theme and auto-refresh controls stay reachable in the same menu (label without ariaLabel
    // exercises the Menu fallback naming path).
    fireEvent.change(screen.getByLabelText('Auto-refresh'), { target: { value: '0' } });
    expect(topbarProps.onAutoRefresh).toHaveBeenCalledWith(0);
    fireEvent.click(screen.getByRole('button', { name: /Theme: light/ }));
    expect(topbarProps.onTheme).toHaveBeenCalled();
  });
});
