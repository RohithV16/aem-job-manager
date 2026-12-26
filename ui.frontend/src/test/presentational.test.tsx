import { act, fireEvent, render, renderHook, screen, within } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { EmptyState } from '../components/EmptyState';
import { TableSkeleton } from '../components/TableSkeleton';
import { StatusPill } from '../components/StatusPill';
import { TOAST_LIMIT, ToastViewport, type ToastMessage } from '../components/Toast';
import { LiveRegions, useLiveRegion } from '../components/LiveRegion';
import { ElevationDialog } from '../components/ElevationDialog';
import { ViewBar } from '../components/ViewBar';
import { BUILTIN_VIEWS, allViews, sharedViewDefs, type ViewDef } from '../lib/views';
import { MOTION_MS } from '../lib/motion';
import { defaultFilters } from '../lib/urlState';
import { DEFAULT_COLUMNS } from '../lib/columns';

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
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
    // The action is a sibling of the live region, not inside it.
    expect(within(region).queryByRole('button')).toBeNull();
    expect(screen.getByRole('button', { name: 'Back to jobs' })).toBeInTheDocument();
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
    const table = screen.getByRole('grid', { name: 'Jobs' });
    expect(table).toHaveAttribute('aria-busy', 'true');
    // Header row + three body rows.
    expect(table).toHaveAttribute('aria-rowcount', '4');
    expect(table).toHaveAttribute('aria-colcount', String(DEFAULT_COLUMNS.length));
    expect(table).toHaveAttribute('data-density', 'compact');
    expect(container.querySelectorAll('[role="row"][data-row-index]')).toHaveLength(3);
    expect(screen.getByRole('status', { name: '' }).textContent).toContain('Loading jobs');
    // Each column keeps its accessible name while there is no data in it.
    expect(screen.getAllByRole('columnheader')).toHaveLength(DEFAULT_COLUMNS.length);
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

  it('leaves before it is removed: the marker holds it for the exit, then onDismiss fires', () => {
    vi.useFakeTimers();
    const onDismiss = vi.fn();
    render(<ToastViewport toasts={[toast(7)]} onDismiss={onDismiss} />);
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss: Toast 7' }));

    // Still on screen, and marked as leaving, so the CSS can show it go.
    const surface = document.querySelector<HTMLElement>('.ajm-toast');
    expect(surface).toHaveAttribute('data-leaving', 'true');
    expect(surface).toHaveClass('ajm-toast--out');
    expect(onDismiss).not.toHaveBeenCalled();

    act(() => { vi.advanceTimersByTime(MOTION_MS.toastExit); });
    expect(onDismiss).toHaveBeenCalledWith(7);
  });

  it('removes the toast with no delay when motion is off', () => {
    // The OS asked for less motion: there is no exit to watch, so waiting would be a stall.
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: query.includes('prefers-reduced-motion: reduce'),
      media: query,
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
    }));
    const onDismiss = vi.fn();
    render(<ToastViewport toasts={[toast(7)]} onDismiss={onDismiss} />);
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss: Toast 7' }));
    expect(onDismiss).toHaveBeenCalledWith(7);
    expect(document.querySelector('.ajm-toast')).not.toHaveClass('ajm-toast--out');
  });

  it('never calls back after it has unmounted, and never twice', () => {
    vi.useFakeTimers();
    const onDismiss = vi.fn();
    const { unmount } = render(<ToastViewport toasts={[toast(7)]} onDismiss={onDismiss} />);
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss: Toast 7' }));
    // A second press during the exit is not a second removal.
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss: Toast 7' }));
    unmount();
    act(() => { vi.advanceTimersByTime(MOTION_MS.toastExit * 2); });
    expect(onDismiss).not.toHaveBeenCalled();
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
    // The TTL has run out and the toast is leaving; removal follows the exit.
    expect(document.querySelector('.ajm-toast')).toHaveAttribute('data-leaving', 'true');
    act(() => { vi.advanceTimersByTime(MOTION_MS.toastExit); });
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

  it('refuses a ticket that does not match the configured pattern, and says which rule it breaks', () => {
    const onConfirm = vi.fn();
    render(<ElevationDialog open maxMinutes={120} ticketPattern="^(INC|CHG)-[0-9]+$" busy={false}
      onCancel={() => undefined} onConfirm={onConfirm} />);

    fireEvent.change(screen.getByLabelText('Reason'), { target: { value: 'incident' } });
    fireEvent.change(screen.getByLabelText(/Ticket/), { target: { value: 'oops' } });
    fireEvent.click(screen.getByRole('button', { name: 'Enable writes' }));

    expect(onConfirm).not.toHaveBeenCalled();
    expect(screen.getByRole('alert').textContent).toContain('^(INC|CHG)-[0-9]+$');
  });

  it('submits a ticket that matches, and shows the rule while it is typed', () => {
    const onConfirm = vi.fn();
    render(<ElevationDialog open maxMinutes={120} ticketPattern="^(INC|CHG)-[0-9]+$" busy={false}
      onCancel={() => undefined} onConfirm={onConfirm} />);

    expect(screen.getByText(/requires a ticket that matches/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Reason'), { target: { value: 'incident' } });
    fireEvent.change(screen.getByLabelText(/Ticket/), { target: { value: 'CHG-42' } });
    fireEvent.click(screen.getByRole('button', { name: 'Enable writes' }));

    expect(onConfirm).toHaveBeenCalledWith(30, 'incident', 'CHG-42');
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
    fireEvent.mouseDown(screen.getByRole('button', { name: 'Close elevation dialog' }));
    expect(onCancel).toHaveBeenCalledTimes(2);
  });

  it('cannot be dismissed from Escape, the backdrop or Cancel while the request is in flight', () => {
    const onCancel = vi.fn();
    render(<ElevationDialog open maxMinutes={120} busy onCancel={onCancel} onConfirm={() => undefined} />);
    const dialog = screen.getByRole('dialog');
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeDisabled();
    fireEvent.mouseDown(dialog.parentElement as HTMLElement);
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onCancel).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('starts from a clean form every time it is opened', () => {
    const { rerender } = render(
      <ElevationDialog open maxMinutes={120} busy={false} onCancel={() => undefined} onConfirm={() => undefined} />,
    );
    fireEvent.change(screen.getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    fireEvent.change(screen.getByLabelText(/Ticket/), { target: { value: 'CHG-7' } });
    fireEvent.change(screen.getByLabelText('Window'), { target: { value: '60' } });

    rerender(<ElevationDialog open={false} maxMinutes={120} busy={false} onCancel={() => undefined} onConfirm={() => undefined} />);
    rerender(<ElevationDialog open maxMinutes={120} busy={false} onCancel={() => undefined} onConfirm={() => undefined} />);

    // A grant is per incident: the previous submission's reason and ticket are not the next one's.
    expect(screen.getByLabelText('Reason')).toHaveValue('');
    expect(screen.getByLabelText(/Ticket/)).toHaveValue('');
    expect(screen.getByLabelText('Window')).toHaveValue('30');
  });

  it('traps focus, closes on Escape, and gives focus back to the trigger', () => {
    function Host() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <button type="button" onClick={() => setOpen(true)}>Open elevation</button>
          <ElevationDialog
            open={open}
            maxMinutes={120}
            busy={false}
            onCancel={() => setOpen(false)}
            onConfirm={() => undefined}
          />
        </>
      );
    }
    render(<Host />);
    const trigger = screen.getByRole('button', { name: 'Open elevation' });
    trigger.focus();
    fireEvent.click(trigger);

    // Focus moves into the modal on open, so the keyboard is where the dialog is.
    const dialog = screen.getByRole('dialog', { name: 'Enable writes' });
    expect(dialog.contains(document.activeElement)).toBe(true);
    expect(screen.getByLabelText('Reason')).toHaveFocus();

    // Tab cannot walk out of the panel: the last control wraps to the first, and back again.
    // A reason makes the submit button the last control in the tab order.
    fireEvent.change(screen.getByLabelText('Reason'), { target: { value: 'vendor incident' } });
    const enable = screen.getByRole('button', { name: 'Enable writes' });
    enable.focus();
    expect(enable).toHaveFocus();
    fireEvent.keyDown(document, { key: 'Tab' });
    expect(screen.getByLabelText('Reason')).toHaveFocus();
    fireEvent.keyDown(document, { key: 'Tab', shiftKey: true });
    expect(enable).toHaveFocus();

    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(trigger).toHaveFocus();
  });
});

describe('ViewBar', () => {
  const team = sharedViewDefs([{
    id: 'mine', name: 'My failures',
    filters: JSON.stringify({ ...defaultFilters, states: ['FAILED'] }), createdBy: 'alice',
  }]);
  const views: ViewDef[] = allViews(team);

  it('names the active view as the current one and applies another on click', () => {
    const onApply = vi.fn();
    render(<ViewBar views={views} activeId="running-now" canSave currentUserId="alice"
      onApply={onApply} onSave={() => undefined} onDelete={() => undefined} />);

    expect(screen.getByRole('button', { name: 'Running now' })).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('button', { name: 'My failures' })).not.toHaveAttribute('aria-current');
    fireEvent.click(screen.getByRole('button', { name: 'My failures' }));
    expect(onApply).toHaveBeenCalledWith(expect.objectContaining({ id: 'mine' }));
  });

  it('only offers a delete button for a saved view the caller may remove', () => {
    const onDelete = vi.fn();
    render(<ViewBar views={views} activeId={null} canSave currentUserId="alice"
      onApply={() => undefined} onSave={() => undefined} onDelete={onDelete} />);
    expect(screen.getAllByRole('button', { name: /^Delete view/ })).toHaveLength(1);
    fireEvent.click(screen.getByRole('button', { name: 'Delete view My failures' }));
    expect(onDelete).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Delete view' }));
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
