import { fireEvent, render, screen } from '@testing-library/react';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import type { ActionPlan } from '../api/types';
import { ConfirmDialog } from '../components/ConfirmDialog';

function plan(over: Partial<ActionPlan> = {}): ActionPlan {
  return {
    action: 'STOP',
    dryRun: true,
    allowed: 2,
    blocked: 1,
    items: [
      { jobId: 'job-1', action: 'STOP', allowed: true, reason: 'OK' },
      { jobId: 'job-2', action: 'STOP', allowed: true, reason: 'OK' },
      { jobId: 'job-3', action: 'STOP', allowed: false, reason: 'TERMINAL' },
    ],
    ...over,
  };
}

/**
 * jsdom reports `offsetParent === null` for every element, which the dialog reads as "not
 * visible" and therefore treats as "nothing to focus". Lending it a parent makes the real focus
 * trap (first <-> last) observable.
 */
const originalOffsetParent = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'offsetParent');

beforeAll(() => {
  Object.defineProperty(HTMLElement.prototype, 'offsetParent', {
    configurable: true,
    get() {
      return this.parentElement;
    },
  });
});

afterAll(() => {
  if (originalOffsetParent) Object.defineProperty(HTMLElement.prototype, 'offsetParent', originalOffsetParent);
  else delete (HTMLElement.prototype as unknown as Record<string, unknown>).offsetParent;
});

const base = {
  title: 'Stop 3 jobs',
  description: 'Stopping a job cancels its current work.',
  confirmLabel: 'Stop',
  reason: '',
  onReason: () => undefined,
  requireReason: false,
  onCancel: () => undefined,
  onConfirm: () => undefined,
};

describe('the dry-run plan', () => {
  it('says what will be applied and what will be skipped, with the reason', () => {
    render(<ConfirmDialog {...base} open plan={plan()} />);
    expect(screen.getByText(/2 will be applied/)).toBeInTheDocument();
    expect(screen.getByText(/1 will be skipped/)).toBeInTheDocument();
    // The blocked row names the job and why, so the operator can act on it.
    expect(screen.getByText('job-3')).toBeInTheDocument();
    expect(screen.getByText(/TERMINAL/)).toBeInTheDocument();
  });

  it('does not mention skips when the whole batch is allowed', () => {
    render(<ConfirmDialog {...base} open plan={plan({ blocked: 0, items: [] })} />);
    expect(screen.getByText(/2 will be applied/)).toBeInTheDocument();
    expect(screen.queryByText(/will be skipped/)).toBeNull();
  });

  it('says it is still checking instead of showing a half-plan', () => {
    render(<ConfirmDialog {...base} open plan={plan()} planLoading />);
    expect(screen.getByText('Checking what this would change…')).toBeInTheDocument();
    expect(screen.queryByText(/will be applied/)).toBeNull();
  });

  it('caps the blocked list rather than growing the dialog without bound', () => {
    const items = Array.from({ length: 9 }, (_, index) => ({
      jobId: `job-${index}`, action: 'STOP', allowed: false, reason: 'TERMINAL' as const,
    }));
    render(<ConfirmDialog {...base} open plan={plan({ allowed: 0, blocked: 9, items })} />);
    // Six rows are the most a modal shows; the count above still says nine.
    expect(screen.getByText(/9 will be skipped/)).toBeInTheDocument();
    expect(screen.getAllByText(/TERMINAL/)).toHaveLength(6);
  });
});

describe('the reason', () => {
  it('asks for one only when the server requires it', () => {
    const { rerender } = render(<ConfirmDialog {...base} open reason="" />);
    expect(screen.queryByLabelText('Reason')).toBeNull();
    expect(screen.getByRole('button', { name: 'Stop' })).toBeEnabled();

    rerender(<ConfirmDialog {...base} open requireReason reason="" />);
    expect(screen.getByLabelText('Reason')).toBeInTheDocument();
  });

  it('keeps submit disabled until the reason reaches the server’s minimum length', () => {
    const { rerender } = render(<ConfirmDialog {...base} open requireReason minReasonLength={5} reason="hi" />);
    expect(screen.getByRole('button', { name: 'Stop' })).toBeDisabled();

    // Whitespace does not count: the audit record would say nothing.
    rerender(<ConfirmDialog {...base} open requireReason minReasonLength={5} reason="   ab   " />);
    expect(screen.getByRole('button', { name: 'Stop' })).toBeDisabled();

    rerender(<ConfirmDialog {...base} open requireReason minReasonLength={5} reason="vendor down" />);
    expect(screen.getByRole('button', { name: 'Stop' })).toBeEnabled();
    fireEvent.click(screen.getByRole('button', { name: 'Stop' }));
  });

  it('reports every keystroke to the caller', () => {
    const onReason = vi.fn();
    render(<ConfirmDialog {...base} open requireReason onReason={onReason} />);
    fireEvent.change(screen.getByLabelText('Reason'), { target: { value: 'incident' } });
    expect(onReason).toHaveBeenCalledWith('incident');
  });
});

describe('the scheduled instant', () => {
  it('will not submit a schedule without a time, and refuses one before the minimum', () => {
    const onAt = vi.fn();
    const { rerender } = render(
      <ConfirmDialog {...base} open confirmLabel="Schedule" at="" onAt={onAt} minAt="2026-12-12T00:00" />,
    );
    const when = screen.getByLabelText(/Run at/);
    expect(when).toHaveAttribute('min', '2026-12-12T00:00');
    expect(screen.getByRole('button', { name: 'Schedule' })).toBeDisabled();

    fireEvent.change(when, { target: { value: '2026-12-13T10:00' } });
    expect(onAt).toHaveBeenCalledWith('2026-12-13T10:00');

    rerender(<ConfirmDialog {...base} open confirmLabel="Schedule" at="2026-12-13T10:00" onAt={onAt} />);
    expect(screen.getByRole('button', { name: 'Schedule' })).toBeEnabled();
    // The dialog is explicit that a schedule is an announcement, not a reservation.
    expect(screen.getByText(/announcement, not a guarantee/)).toBeInTheDocument();
  });

  it('offers no datetime field when the action is immediate', () => {
    render(<ConfirmDialog {...base} open />);
    expect(screen.queryByLabelText('Run at')).toBeNull();
  });
});

describe('the dialog contract', () => {
  it('renders nothing while it is closed', () => {
    render(<ConfirmDialog {...base} open={false} />);
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('is a modal dialog named by its title', () => {
    render(<ConfirmDialog {...base} open />);
    const dialog = screen.getByRole('dialog', { name: 'Stop 3 jobs' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(screen.getByText('Stopping a job cancels its current work.')).toBeInTheDocument();
  });

  it('reports that it is working and blocks a second submit', () => {
    render(<ConfirmDialog {...base} open busy />);
    expect(screen.getByRole('button', { name: 'Working…' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeDisabled();
  });

  it('shows the server’s refusal inline', () => {
    render(<ConfirmDialog {...base} open error="The batch was refused: the queue is suspended." />);
    expect(screen.getByText('The batch was refused: the queue is suspended.')).toBeInTheDocument();
  });

  it('cancels on Escape, on the backdrop, and on Cancel — but not from inside', () => {
    const onCancel = vi.fn();
    render(<ConfirmDialog {...base} open onCancel={onCancel} />);
    const dialog = screen.getByRole('dialog');

    fireEvent.mouseDown(dialog);
    expect(onCancel).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    fireEvent.mouseDown(dialog.parentElement as HTMLElement);
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onCancel).toHaveBeenCalledTimes(3);
  });

  it('confirms the action the operator asked for', () => {
    const onConfirm = vi.fn();
    render(<ConfirmDialog {...base} open onConfirm={onConfirm} />);
    fireEvent.click(screen.getByRole('button', { name: 'Stop' }));
    expect(onConfirm).toHaveBeenCalledTimes(1);
  });

  it('starts focus on the textarea when a reason is required, and on Cancel otherwise', () => {
    const { unmount } = render(<ConfirmDialog {...base} open requireReason />);
    expect(screen.getByLabelText('Reason')).toHaveFocus();
    unmount();

    render(<ConfirmDialog {...base} open />);
    expect(screen.getByRole('button', { name: 'Cancel' })).toHaveFocus();
  });

  it('keeps Tab inside the dialog', () => {
    render(<ConfirmDialog {...base} open />);
    const first = screen.getByRole('button', { name: 'Cancel' });
    const last = screen.getByRole('button', { name: 'Stop' });

    last.focus();
    fireEvent.keyDown(document, { key: 'Tab' });
    expect(first).toHaveFocus();

    fireEvent.keyDown(document, { key: 'Tab', shiftKey: true });
    expect(last).toHaveFocus();
  });

  it('gives focus back to whatever opened it', () => {
    const opener = document.createElement('button');
    opener.textContent = 'Stop selected';
    document.body.appendChild(opener);
    opener.focus();

    const { rerender } = render(<ConfirmDialog {...base} open />);
    rerender(<ConfirmDialog {...base} open={false} />);
    expect(opener).toHaveFocus();
    opener.remove();
  });
});
