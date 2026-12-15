import { fireEvent, render, screen } from '@testing-library/react';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import type { ActionPlan, ActionReason, Job } from '../api/types';
import { ConfirmDialog } from '../components/ConfirmDialog';

function job(over: Partial<Job> = {}): Job {
  return {
    id: 'job-0004',
    topic: 'com/example/payments/import',
    topicLabel: 'Payments Import',
    state: 'FAILED',
    slingState: 'ERROR',
    created: new Date(Date.now() - 3 * 60_000).toISOString(),
    progressStep: 1,
    progressSteps: 4,
    queue: 'payments',
    retryCount: 1,
    numberOfRetries: 3,
    terminal: true,
    stoppable: false,
    retryable: true,
    removable: true,
    requeueable: true,
    phases: [],
    ...over,
  };
}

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
  it('speaks the verb of the action, and says which jobs would be skipped and why', () => {
    render(<ConfirmDialog {...base} open plan={plan()} />);
    expect(screen.getByText(/2 jobs will be stopped/)).toBeInTheDocument();
    expect(screen.getByText(/1 will be skipped — the job has already finished/)).toBeInTheDocument();
    // The blocked row names the job and why, so the operator can act on it.
    expect(screen.getByText('job-3')).toBeInTheDocument();
  });

  it('uses the action’s own verb rather than the transport’s', () => {
    render(<ConfirmDialog {...base} open plan={plan({ action: 'RETRY', allowed: 1, blocked: 0, items: [] })} />);
    expect(screen.getByText(/1 job will be retried/)).toBeInTheDocument();
    expect(screen.queryByText(/will be applied/)).toBeNull();
  });

  it('names the verb the state refused when the whole batch is skipped', () => {
    const items = [
      { jobId: 'job-4', action: 'STOP', allowed: false, reason: 'STATE_NOT_STOPPABLE' as const },
      { jobId: 'job-5', action: 'STOP', allowed: false, reason: 'STATE_NOT_STOPPABLE' as const },
    ];
    render(<ConfirmDialog {...base} open plan={plan({ allowed: 0, blocked: 2, items })} />);
    expect(screen.getByText(/0 jobs will be stopped/)).toBeInTheDocument();
    expect(screen.getByText(/2 will be skipped — the state doesn.t allow Stop/)).toBeInTheDocument();
  });

  it('words every other refusal reason in the operator’s terms', () => {
    const cases: Array<[ActionReason, string, string]> = [
      ['RETRIES_EXHAUSTED', 'RETRY', 'the retry budget is spent'],
      ['OOTB_PROTECTED', 'REMOVE', 'out-of-the-box jobs are protected'],
      ['READ_ONLY', 'STOP', 'the console is read-only'],
      ['ROLE_TOO_LOW', 'STOP', 'the role is too low for it'],
      ['ACTION_DISABLED', 'STOP', 'the action is switched off'],
      ['RERUN_NOT_ALLOWED', 'RETRY', 're-runs are not enabled'],
      ['QUEUE_SUSPENDED', 'REQUEUE', 'the queue is suspended'],
      ['UNKNOWN_STATE', 'STOP', 'its state could not be read'],
      ['NOT_FOUND', 'STOP', 'the job is no longer available'],
      ['TOPIC_NOT_PERMITTED', 'STOP', 'this job is outside your topic scope'],
      ['OK', 'STOP', 'the server refused it'],
    ];
    for (const [reason, action, clause] of cases) {
      const { unmount } = render(
        <ConfirmDialog {...base} open plan={plan({
          action: action as ActionPlan['action'], allowed: 0, blocked: 1,
          items: [{ jobId: 'job-x', action: action as ActionPlan['action'], allowed: false, reason }],
        })} />,
      );
      expect(screen.getByText(new RegExp(`1 will be skipped — ${clause}`)), reason).toBeInTheDocument();
      unmount();
    }
  });

  it('does not mention skips when the whole batch is allowed', () => {
    render(<ConfirmDialog {...base} open plan={plan({ blocked: 0, items: [] })} />);
    expect(screen.getByText(/2 jobs will be stopped/)).toBeInTheDocument();
    expect(screen.queryByText(/will be skipped/)).toBeNull();
  });

  it('says it is still checking instead of showing a half-plan', () => {
    render(<ConfirmDialog {...base} open plan={plan()} planLoading />);
    expect(screen.getByText('Checking what this would change…')).toBeInTheDocument();
    expect(screen.queryByText(/will be stopped/)).toBeNull();
  });

  it('caps the blocked list rather than growing the dialog without bound', () => {
    const items = Array.from({ length: 9 }, (_, index) => ({
      jobId: `job-${index}`, action: 'STOP', allowed: false, reason: 'TERMINAL' as const,
    }));
    render(<ConfirmDialog {...base} open plan={plan({ allowed: 0, blocked: 9, items })} />);
    // Six rows are the most a modal shows; the count above still says nine.
    expect(screen.getByText(/9 will be skipped/)).toBeInTheDocument();
    // The summary carries the clause too; the six rows follow it.
    expect(screen.getAllByText(/already finished/)).toHaveLength(7);
    expect(screen.getByText(/and 3 more not listed/)).toBeInTheDocument();
  });

  it('announces the plan politely, skipped reasons included', () => {
    render(<ConfirmDialog {...base} open plan={plan()} />);
    const region = screen.getByRole('status');
    expect(region).toHaveAttribute('aria-live', 'polite');
    expect(region).toHaveAttribute('aria-atomic', 'true');
    // The announcement carries the skip reason, not just the visible row.
    expect(region).toHaveTextContent(/1 will be skipped — the job has already finished/);
  });

  it('carries a mount hook, and only once the answer has landed', () => {
    const { rerender } = render(<ConfirmDialog {...base} open plan={null} planLoading />);
    expect(document.querySelector('.ajm-plan')).toBeNull();

    // Still checking: no block, so nothing to arrive.
    rerender(<ConfirmDialog {...base} open plan={plan()} planLoading />);
    expect(document.querySelector('.ajm-plan')).toBeNull();

    rerender(<ConfirmDialog {...base} open plan={plan()} />);
    const block = document.querySelector('.ajm-plan');
    expect(block).toHaveClass('ajm-plan--arrive');
    // The arrival is decoration only: the plan's own wiring is untouched.
    expect(block).toHaveAttribute('role', 'status');
    expect(block).toHaveAttribute('data-plan', '2-1');
  });
});

describe('the commit going live', () => {
  it('marks the submit button ready only when it can actually submit', () => {
    const { rerender } = render(<ConfirmDialog {...base} open requireReason reason="" />);
    expect(screen.getByRole('button', { name: 'Stop' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Stop' })).not.toHaveAttribute('data-ready');

    // Two characters is still short of the server's minimum of three.
    rerender(<ConfirmDialog {...base} open requireReason reason="ve" />);
    expect(screen.getByRole('button', { name: 'Stop' })).not.toHaveAttribute('data-ready');

    rerender(<ConfirmDialog {...base} open requireReason reason="vendor down" />);
    expect(screen.getByRole('button', { name: 'Stop' })).toBeEnabled();
    expect(screen.getByRole('button', { name: 'Stop' })).toHaveAttribute('data-ready', 'true');
  });

  it('is never "ready" while it is busy or still missing a time', () => {
    const onAt = vi.fn();
    const { rerender } = render(<ConfirmDialog {...base} open requireReason reason="vendor down" busy />);
    // The label changes while it works, so the ready marker must be gone with it.
    expect(screen.getByRole('button', { name: 'Working…' })).not.toHaveAttribute('data-ready');

    rerender(
      <ConfirmDialog {...base} open confirmLabel="Schedule" at="" onAt={onAt} minAt="2026-12-12T00:00" />,
    );
    expect(screen.getByRole('button', { name: 'Schedule' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Schedule' })).not.toHaveAttribute('data-ready');

    rerender(
      <ConfirmDialog {...base} open confirmLabel="Schedule" at="2026-12-13T10:00" onAt={onAt} />,
    );
    expect(screen.getByRole('button', { name: 'Schedule' })).toHaveAttribute('data-ready', 'true');
  });

  it('is ready from the start when nothing gates the submit', () => {
    render(<ConfirmDialog {...base} open />);
    // An action with no reason and no schedule is actionable immediately; the acknowledgement is
    // part of the dialog opening, not a second event.
    expect(screen.getByRole('button', { name: 'Stop' })).toHaveAttribute('data-ready', 'true');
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

  it('labels the field required with the rule inline, not just in the server’s head', () => {
    render(<ConfirmDialog {...base} open requireReason minReasonLength={5} reason="" />);
    // The rule the submit button enforces is on screen, next to the field it belongs to.
    expect(screen.getByText(/required, 5\+ characters/i)).toBeInTheDocument();
    expect(screen.getByLabelText('Reason')).toBeRequired();
  });

  it('counts down to the minimum as the operator types', () => {
    const { rerender } = render(<ConfirmDialog {...base} open requireReason reason="" />);
    expect(screen.getByText(/Required — 3 more characters \(minimum 3\)/)).toBeInTheDocument();

    rerender(<ConfirmDialog {...base} open requireReason reason="ve" />);
    expect(screen.getByText(/Required — 1 more character \(minimum 3\)/)).toBeInTheDocument();

    rerender(<ConfirmDialog {...base} open requireReason reason="vendor" />);
    expect(screen.getByText(/6 of 500 characters — minimum 3 met/)).toBeInTheDocument();
    expect(screen.queryByText(/Required —/)).toBeNull();
  });

  it('explains the disabled submit button instead of leaving it dead and silent', () => {
    const { rerender } = render(<ConfirmDialog {...base} open requireReason reason="" />);
    const submit = screen.getByRole('button', { name: 'Stop' });
    expect(submit).toBeDisabled();
    // The explanation is both the button's accessible description and visible text.
    expect(submit).toHaveAttribute('aria-describedby', 'ajm-confirm-hint');
    expect(screen.getByText('Stop needs a reason of at least 3 characters.')).toBeInTheDocument();

    rerender(<ConfirmDialog {...base} open requireReason reason="vendor incident" />);
    expect(screen.getByRole('button', { name: 'Stop' })).toBeEnabled();
    expect(screen.queryByText(/needs a reason of at least/)).toBeNull();
  });

  it('marks a too-short reason invalid for assistive technology', () => {
    render(<ConfirmDialog {...base} open requireReason reason="no" />);
    expect(screen.getByLabelText('Reason')).toHaveAttribute('aria-invalid', 'true');
  });
});

describe('which job the dialog is about', () => {
  it('puts the job id in the title and one identity line in the body', () => {
    render(<ConfirmDialog {...base} open subject={job()} />);
    // Three fixture rows can share "Payments Import"; the id is what tells them apart.
    expect(screen.getByRole('dialog', { name: 'Stop “Payments Import” · job-0004' })).toBeInTheDocument();
    const identity = document.querySelector('[data-subject="job-0004"]');
    expect(identity).toHaveTextContent('payments');
    expect(identity).toHaveTextContent(/created/);
    expect(identity).toHaveTextContent('Failed');
  });

  it('keeps the caller’s count-based title for a batch', () => {
    render(<ConfirmDialog {...base} open />);
    expect(screen.getByRole('dialog', { name: 'Stop 3 jobs' })).toBeInTheDocument();
    expect(document.querySelector('[data-subject]')).toBeNull();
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

  it('stays open on Escape, the backdrop and Cancel while the request is in flight', () => {
    const onCancel = vi.fn();
    render(<ConfirmDialog {...base} open busy onCancel={onCancel} />);
    const dialog = screen.getByRole('dialog');
    fireEvent.keyDown(document, { key: 'Escape' });
    fireEvent.mouseDown(dialog.parentElement as HTMLElement);
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(onCancel).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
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