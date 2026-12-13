import { act, fireEvent, render, renderHook, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Summary } from '../api/types';
import { EmptyState } from '../components/EmptyState';
import { KpiStrip } from '../components/KpiStrip';
import { TableSkeleton } from '../components/TableSkeleton';
import { StatusPill } from '../components/StatusPill';
import { TriageLane } from '../components/TriageLane';
import { TrendChart } from '../components/Charts';
import { TOAST_LIMIT, ToastViewport, type ToastMessage } from '../components/Toast';
import { LiveRegions, useLiveRegion } from '../components/LiveRegion';
import { ElevationDialog } from '../components/ElevationDialog';
import { TableSettings } from '../components/TableSettings';
import { ViewBar } from '../components/ViewBar';
import { BUILTIN_VIEWS, allViews, type SavedView, type ViewDef } from '../lib/views';
import { defaultFilters } from '../lib/urlState';
import { DEFAULT_COLUMNS } from '../lib/columns';
import { computeTriageCounts } from '../lib/triage';

afterEach(() => {
  vi.useRealTimers();
});

describe('StatusPill', () => {
  it('prints the readable label for the state, not the raw constant', () => {
    render(<StatusPill state="SUCCEEDED" />);
    expect(screen.getByText('Succeeded')).toBeInTheDocument();
  });

  it('prints a raw Sling state verbatim when there is no bucket label', () => {
    render(<StatusPill state="GIVEN_UP" />);
    expect(screen.getByText('Given up')).toBeInTheDocument();
  });
});

describe('EmptyState', () => {
  it('renders an icon, a title, a message and an action', () => {
    render(
      <EmptyState
        icon={<span data-testid="icon" />}
        title="No phases recorded"
        message="Nothing to break down."
        action={<button type="button">Back to jobs</button>}
      />,
    );
    const region = screen.getByRole('status');
    expect(within(region).getByTestId('icon')).toBeInTheDocument();
    expect(within(region).getByRole('heading', { name: 'No phases recorded' })).toBeInTheDocument();
    expect(within(region).getByText('Nothing to break down.')).toBeInTheDocument();
    expect(within(region).getByRole('button', { name: 'Back to jobs' })).toBeInTheDocument();
  });

  it('omits the message, icon and action when it is given only a title', () => {
    const { container } = render(<EmptyState title="No progress log" />);
    expect(container.querySelector('p')).toBeNull();
    expect(container.querySelector('.ajm-empty__action')).toBeNull();
    expect(container.querySelector('.ajm-empty__icon')).toBeNull();
  });
});

describe('TableSkeleton', () => {
  it('predicts the real table’s geometry so the rows do not jump on load', () => {
    const { container } = render(<TableSkeleton columns={DEFAULT_COLUMNS} density="compact" rows={3} />);
    const table = screen.getByRole('table', { name: 'Jobs' });
    expect(table).toHaveAttribute('aria-busy', 'true');
    // Header row + three body rows.
    expect(table).toHaveAttribute('aria-rowcount', '4');
    expect(table).toHaveAttribute('aria-colcount', String(DEFAULT_COLUMNS.length));
    expect(table).toHaveAttribute('data-density', 'compact');
    expect(container.querySelectorAll('[role="row"][data-row-index]')).toHaveLength(3);
    expect(screen.getByRole('status', { name: '' }).textContent).toContain('Loading jobs');
    // Each column keeps its accessible name while there is no data in it.
    expect(screen.getAllByRole('columnheader').length).toBe(DEFAULT_COLUMNS.length);
  });
});

describe('KpiStrip', () => {
  const summary: Summary = { total: 10, active: 2, queued: 1, succeeded: 5, failed: 2, stopped: 0 };

  it('reports each state with its share of the tracked total', () => {
    render(<KpiStrip summary={summary} states={[]} onToggleState={() => undefined} onClearStates={() => undefined} />);
    expect(screen.getByRole('button', { name: 'Failed: 2. Filter by Failed' })).toBeInTheDocument();
    // Active and Failed are two of the ten tracked jobs.
    expect(screen.getAllByText('20% of tracked')).toHaveLength(2);
    // With nothing tracked there is no share to quote, so the card says what it is measuring.
    expect(screen.getByRole('button', { name: 'Total: 10. Clear status filters' })).toBeInTheDocument();
  });

  it('marks the cards whose state is filtered and toggles that state', () => {
    const onToggleState = vi.fn();
    render(
      <KpiStrip
        summary={summary}
        states={['FAILED']}
        onToggleState={onToggleState}
        onClearStates={() => undefined}
      />,
    );
    expect(screen.getByRole('button', { name: /Failed:/ })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: /Active:/ })).toHaveAttribute('aria-pressed', 'false');

    fireEvent.click(screen.getByRole('button', { name: /Queued:/ }));
    expect(onToggleState).toHaveBeenCalledWith('QUEUED');
  });

  it('clears every status filter from the total card', () => {
    const onClearStates = vi.fn();
    render(
      <KpiStrip summary={summary} states={['FAILED']} onToggleState={() => undefined} onClearStates={onClearStates} />,
    );
    fireEvent.click(screen.getByRole('button', { name: /Total:/ }));
    expect(onClearStates).toHaveBeenCalledTimes(1);
  });

  it('knocks out the percentage when the window is empty', () => {
    render(
      <KpiStrip
        summary={{ total: 0, active: 0, queued: 0, succeeded: 0, failed: 0, stopped: 0 }}
        states={[]}
        onToggleState={() => undefined}
        onClearStates={() => undefined}
      />,
    );
    expect(screen.queryByText(/% of tracked/)).toBeNull();
    expect(screen.getAllByText('matching the current filters').length).toBe(6);
  });
});

describe('TriageLane', () => {
  const counts = computeTriageCounts([], {}, Date.now());

  it('says the counts are a window, without repeating the footer’s numbers', () => {
    render(
      <TriageLane counts={counts} total={0} loaded={4} available={40} active={null}
        onFocus={() => undefined} onClear={() => undefined} />,
    );
    expect(screen.getByRole('heading', { name: /Needs triage/ })).toBeInTheDocument();
    expect(screen.getByText(/Counts cover the loaded window/)).toBeInTheDocument();
    expect(screen.getByText(/load more to widen them/)).toBeInTheDocument();
    expect(screen.queryByText(/4 of 40/)).toBeNull();
  });

  it('does not suggest loading more when everything is loaded', () => {
    render(
      <TriageLane counts={counts} total={0} loaded={1} available={1} active={null}
        onFocus={() => undefined} onClear={() => undefined} />,
    );
    expect(screen.getByText(/Counts cover the loaded window/)).toBeInTheDocument();
    expect(screen.queryByText(/load more to widen them/)).toBeNull();
  });

  it('marks the active refinement, offers a way out, and focuses a bucket', () => {
    const onFocus = vi.fn();
    const onClear = vi.fn();
    render(
      <TriageLane counts={counts} total={3} loaded={4} available={4} active="failed"
        onFocus={onFocus} onClear={onClear} />,
    );
    expect(screen.getByRole('button', { name: /Finished with a failure/ })).toHaveAttribute('aria-pressed', 'true');
    fireEvent.click(screen.getByRole('button', { name: /No progress observed/ }));
    expect(onFocus).toHaveBeenCalledWith('no-progress');

    fireEvent.click(screen.getByRole('button', { name: 'Clear refinement' }));
    expect(onClear).toHaveBeenCalledTimes(1);
  });

  it('offers no way out when no refinement is applied', () => {
    render(
      <TriageLane counts={counts} total={0} loaded={0} available={0} active={null}
        onFocus={() => undefined} onClear={() => undefined} />,
    );
    expect(screen.queryByRole('button', { name: 'Clear refinement' })).toBeNull();
  });
});

describe('TrendChart', () => {
  it('asks for more samples instead of drawing a line through one point', () => {
    render(<TrendChart history={[{ t: 0, active: 1, queued: 0, failed: 0, finished: 0 }]} metric="active" label="Active" />);
    expect(screen.getByText('Collecting samples…')).toBeInTheDocument();
    expect(screen.queryByRole('img')).toBeNull();
  });

  it('names the series for assistive technology and shows the latest value', () => {
    const history = [
      { t: 1, active: 1, queued: 0, failed: 0, finished: 0 },
      { t: 2, active: 4, queued: 1, failed: 2, finished: 3 },
    ];
    const { container } = render(<TrendChart history={history} metric="failed" label="Failed" />);
    expect(screen.getByRole('img', { name: 'Failed trend' })).toBeInTheDocument();
    expect(screen.getByText('2', { selector: 'strong' })).toBeInTheDocument();
    expect(container.querySelector('path.ajm-chart__line--failed')?.getAttribute('d')).toMatch(/^M[\d.]+ [\d.]+/);
  });
});

describe('ToastViewport', () => {
  const toast = (id: number, tone: ToastMessage['tone'] = 'success'): ToastMessage =>
    ({ id, tone, title: `Toast ${id}`, detail: `detail ${id}` });

  it('shows the newest on top and never more than the cap', () => {
    const many = [toast(1), toast(2), toast(3), toast(4), toast(5)];
    render(<ToastViewport toasts={many} onDismiss={() => undefined} />);
    const region = screen.getByRole('region', { name: 'Notifications' });
    expect(region).toHaveAttribute('data-toast-count', String(TOAST_LIMIT));
    const titles = within(region).getAllByRole('strong').map((node) => node.textContent);
    expect(titles).toEqual(['Toast 5', 'Toast 4', 'Toast 3']);
  });

  it('announces a failure assertively and a success politely', () => {
    render(<ToastViewport toasts={[toast(1, 'error'), toast(2, 'info')]} onDismiss={() => undefined} />);
    const alert = screen.getByRole('alert');
    expect(alert).toHaveAttribute('aria-live', 'assertive');
    expect(alert).toHaveTextContent('Toast 1');
    expect(screen.getByRole('status')).toHaveAttribute('aria-live', 'polite');
  });

  it('dismisses by its own button', () => {
    const onDismiss = vi.fn();
    render(<ToastViewport toasts={[toast(7)]} onDismiss={onDismiss} />);
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss: Toast 7' }));
    expect(onDismiss).toHaveBeenCalledWith(7);
  });

  it('pauses auto-dismiss while the pointer is over the stack, and resumes after', () => {
    vi.useFakeTimers();
    const onDismiss = vi.fn();
    render(<ToastViewport toasts={[toast(1)]} onDismiss={onDismiss} />);
    const region = screen.getByRole('region', { name: 'Notifications' });

    fireEvent.mouseEnter(region);
    expect(region).toHaveAttribute('data-toast-paused', 'true');
    act(() => { vi.advanceTimersByTime(20_000); });
    expect(onDismiss).not.toHaveBeenCalled();

    fireEvent.mouseLeave(region);
    act(() => { vi.advanceTimersByTime(5_000); });
    expect(onDismiss).toHaveBeenCalledWith(1);
  });

  it('pauses while focus is inside the stack and keeps it there while tabbing between toasts', () => {
    const onDismiss = vi.fn();
    render(<ToastViewport toasts={[toast(1), toast(2)]} onDismiss={onDismiss} />);
    const region = screen.getByRole('region', { name: 'Notifications' });
    const dismiss = screen.getByRole('button', { name: 'Dismiss: Toast 1' });

    fireEvent.focus(dismiss);
    expect(region).toHaveAttribute('data-toast-paused', 'true');
    // Moving between two buttons inside the stack is not leaving it.
    fireEvent.blur(dismiss, { relatedTarget: screen.getByRole('button', { name: 'Dismiss: Toast 2' }) });
    expect(region).toHaveAttribute('data-toast-paused', 'true');
    fireEvent.blur(screen.getByRole('button', { name: 'Dismiss: Toast 2' }), { relatedTarget: document.body });
    expect(region).toHaveAttribute('data-toast-paused', 'false');
  });
});

describe('live regions', () => {
  it('re-announces an identical message by making it distinct', () => {
    const { result } = renderHook(() => useLiveRegion());
    act(() => result.current.announce('2 jobs failed'));
    const first = result.current.polite;
    expect(first.replace(/\u200b/g, '')).toBe('2 jobs failed');

    act(() => result.current.announce('2 jobs failed'));
    // The second copy differs by a zero-width space, so a live region does not swallow it.
    expect(result.current.polite).not.toBe(first);
    expect(result.current.polite.replace(/\u200b/g, '')).toBe('2 jobs failed');

    act(() => result.current.announce(''));
    expect(result.current.polite).toBe('');
  });

  it('keeps the assertive channel separate and clears it', () => {
    const { result } = renderHook(() => useLiveRegion());
    act(() => result.current.assert('Write refused'));
    expect(result.current.assertive.replace(/\u200b/g, '')).toBe('Write refused');
    expect(result.current.polite).toBe('');
    act(() => result.current.assert(''));
    expect(result.current.assertive).toBe('');
  });

  it('mounts one polite and one assertive region for the shell', () => {
    render(<LiveRegions polite="3 new jobs" assertive="Write refused" />);
    expect(screen.getByRole('status')).toHaveAttribute('aria-live', 'polite');
    expect(screen.getByRole('status')).toHaveTextContent('3 new jobs');
    expect(screen.getByRole('alert')).toHaveAttribute('aria-live', 'assertive');
    expect(screen.getByRole('alert')).toHaveTextContent('Write refused');
  });
});

describe('ElevationDialog', () => {
  it('renders nothing while it is closed', () => {
    render(<ElevationDialog open={false} maxMinutes={120} busy={false} onCancel={() => undefined} onConfirm={() => undefined} />);
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('will not enable writes until a reason of the server’s minimum length is given', () => {
    const onConfirm = vi.fn();
    render(<ElevationDialog open maxMinutes={120} minReasonLength={8} busy={false}
      onCancel={() => undefined} onConfirm={onConfirm} />);

    const enable = screen.getByRole('button', { name: 'Enable writes' });
    expect(enable).toBeDisabled();

    fireEvent.change(screen.getByLabelText('Reason'), { target: { value: 'short' } });
    expect(enable).toBeDisabled();

    fireEvent.change(screen.getByLabelText('Reason'), { target: { value: '  INC-9 rollback  ' } });
    expect(enable).toBeEnabled();
    fireEvent.click(enable);
    // The reason and the ticket are trimmed: the audit record is not padded with whitespace.
    expect(onConfirm).toHaveBeenCalledWith(30, 'INC-9 rollback', '');
  });

  it('offers only windows the server’s maximum allows', () => {
    render(<ElevationDialog open maxMinutes={30} busy={false} onCancel={() => undefined} onConfirm={() => undefined} />);
    const options = within(screen.getByLabelText('Window')).getAllByRole('option').map((node) => node.textContent);
    expect(options).toEqual(['5 minutes', '15 minutes', '30 minutes']);
  });

  it('never renders an empty window list when the maximum is tiny', () => {
    render(<ElevationDialog open maxMinutes={2} busy={false} onCancel={() => undefined} onConfirm={() => undefined} />);
    const options = within(screen.getByLabelText('Window')).getAllByRole('option').map((node) => node.textContent);
    expect(options).toEqual(['5 minutes']);
  });

  it('reports a failed grant and a busy grant', () => {
    const { rerender } = render(<ElevationDialog open maxMinutes={120} busy={false} error="The elevation failed."
      onCancel={() => undefined} onConfirm={() => undefined} />);
    expect(screen.getByRole('alert')).toHaveTextContent('The elevation failed.');

    rerender(<ElevationDialog open maxMinutes={120} busy minReasonLength={1} onCancel={() => undefined} onConfirm={() => undefined} />);
    expect(screen.getByRole('button', { name: 'Enabling…' })).toBeDisabled();
  });

  it('cancels from the backdrop and from the Cancel button, but not from inside the dialog', () => {
    const onCancel = vi.fn();
    render(<ElevationDialog open maxMinutes={120} busy={false} onCancel={onCancel} onConfirm={() => undefined} />);
    const dialog = screen.getByRole('dialog');
    fireEvent.mouseDown(dialog);
    expect(onCancel).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(onCancel).toHaveBeenCalledTimes(1);
    fireEvent.mouseDown(dialog.parentElement as HTMLElement);
    expect(onCancel).toHaveBeenCalledTimes(2);
  });
});

describe('TableSettings', () => {
  it('offers the available columns, locking the required ones', () => {
    const { container } = render(
      <TableSettings
        available={DEFAULT_COLUMNS}
        visible={DEFAULT_COLUMNS}
        density="comfortable"
        onColumn={() => undefined}
        onDensity={() => undefined}
      />,
    );
    const boxes = within(container).getAllByRole('checkbox');
    expect(boxes).toHaveLength(DEFAULT_COLUMNS.length);
    // The job column is the row's label: hiding it would leave unlabelled rows.
    const locked = boxes.filter((box) => (box as HTMLInputElement).disabled);
    expect(locked.length).toBeGreaterThan(0);
    expect(container.textContent).toContain('always');
  });

  it('reports a column toggle and a density change', () => {
    const onColumn = vi.fn();
    const onDensity = vi.fn();
    render(
      <TableSettings
        available={DEFAULT_COLUMNS}
        visible={DEFAULT_COLUMNS.filter((id) => id !== 'queue')}
        density="comfortable"
        onColumn={onColumn}
        onDensity={onDensity}
      />,
    );
    const queue = screen.getByRole('checkbox', { name: /Queue/ }) as HTMLInputElement;
    expect(queue.checked).toBe(false);
    fireEvent.click(queue);
    expect(onColumn).toHaveBeenCalledWith('queue', true);

    fireEvent.click(screen.getByRole('radio', { name: 'Compact' }));
    expect(onDensity).toHaveBeenCalledWith('compact');
  });
});

describe('ViewBar', () => {
  const saved: SavedView = {
    id: 'mine', name: 'My failures', filters: { ...defaultFilters, states: ['FAILED'] }, savedAt: 1,
  };
  const views: ViewDef[] = allViews([saved]);

  it('names the active view as the current one and applies another on click', () => {
    const onApply = vi.fn();
    render(<ViewBar views={views} activeId="running-now" canSave onApply={onApply}
      onSave={() => undefined} onDelete={() => undefined} />);

    expect(screen.getByRole('button', { name: 'Running now' })).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('button', { name: 'My failures' })).not.toHaveAttribute('aria-current');
    fireEvent.click(screen.getByRole('button', { name: 'My failures' }));
    expect(onApply).toHaveBeenCalledWith(expect.objectContaining({ id: 'mine' }));
  });

  it('only offers a delete button for a view this browser saved', () => {
    const onDelete = vi.fn();
    render(<ViewBar views={views} activeId={null} canSave onApply={() => undefined}
      onSave={() => undefined} onDelete={onDelete} />);
    expect(screen.getAllByRole('button', { name: /^Delete view/ })).toHaveLength(1);
    fireEvent.click(screen.getByRole('button', { name: 'Delete view My failures' }));
    expect(onDelete).toHaveBeenCalledWith('mine');
    // The built-in presets cannot be removed.
    expect(BUILTIN_VIEWS.every((view) => !screen.queryByRole('button', { name: `Delete view ${view.name}` }))).toBe(true);
  });

  it('will not offer to save a view before the instance is known', () => {
    render(<ViewBar views={views} activeId={null} canSave={false} onApply={() => undefined}
      onSave={() => undefined} onDelete={() => undefined} />);
    expect(screen.getByRole('button', { name: /Save view/ })).toBeDisabled();
  });

  it('saves a named view and closes the form', () => {
    const onSave = vi.fn(() => undefined);
    render(<ViewBar views={views} activeId={null} canSave onApply={() => undefined}
      onSave={onSave} onDelete={() => undefined} />);

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    const name = screen.getByLabelText('View name');
    expect(name).toHaveFocus();
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();

    fireEvent.change(name, { target: { value: 'Vendor incident' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(onSave).toHaveBeenCalledWith('Vendor incident');
    expect(screen.queryByLabelText('View name')).toBeNull();
  });

  it('keeps the form open and explains why a view could not be saved', () => {
    render(<ViewBar views={views} activeId={null} canSave onApply={() => undefined}
      onSave={() => 'That name is already used.'} onDelete={() => undefined} />);
    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'My failures' } });
    fireEvent.submit(screen.getByLabelText('View name').closest('form') as HTMLFormElement);

    expect(screen.getByRole('alert')).toHaveTextContent('That name is already used.');
    expect(screen.getByLabelText('View name')).toHaveValue('My failures');
    // Editing the name clears the complaint instead of leaving a stale error beside valid input.
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'My failures 2' } });
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('abandons the form on Escape or Cancel', () => {
    render(<ViewBar views={views} activeId={null} canSave onApply={() => undefined}
      onSave={() => undefined} onDelete={() => undefined} />);
    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.keyDown(screen.getByLabelText('View name'), { key: 'Escape' });
    expect(screen.queryByLabelText('View name')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByLabelText('View name')).toBeNull();
  });
});
