import { useEffect, useRef } from 'react';
import { createPortal } from 'react-dom';
import { AlertTriangle, Check, X } from 'lucide-react';
import type { ActionPlan, ActionPlanItem, ActionReason, Job, JobActionName } from '../api/types';
import { ACTION_VERB } from '../lib/actions';
import { relativeTime, shortId, stateLabel } from '../lib/format';
import { useInertBackground } from '../lib/useInertBackground';

/** The plan lists at most this many blocked rows; the count above still tells the whole story. */
const MAX_LISTED_BLOCKED = 6;
/** The textarea's own ceiling; the hint shows what is left of it. */
const MAX_REASON = 500;

/** `plan.action` is a plain string from the wire; fall back to a neutral verb rather than invent one. */
function verbOf(action: string): string {
  return Object.prototype.hasOwnProperty.call(ACTION_VERB, action)
    ? ACTION_VERB[action as JobActionName]
    : 'applied';
}

/**
 * Why one job is skipped, written as a clause: "the job has already finished". It names the verb
 * where the refusal is about the verb ("the state doesn't allow Stop"), so the sentence reads as
 * the action's own voice instead of the transport's.
 */
function skipClause(reason: ActionReason, action: string): string {
  switch (reason) {
    case 'STATE_NOT_STOPPABLE':
      return action === 'STOP' ? "the state doesn't allow Stop" : 'the job is not in a state that allows it';
    case 'TERMINAL':
      return 'the job has already finished';
    case 'RETRIES_EXHAUSTED':
      return 'the retry budget is spent';
    case 'OOTB_PROTECTED':
      return 'out-of-the-box jobs are protected';
    case 'READ_ONLY':
      return 'the console is read-only';
    case 'ROLE_TOO_LOW':
      return 'the role is too low for it';
    case 'ACTION_DISABLED':
      return 'the action is switched off';
    case 'RERUN_NOT_ALLOWED':
      return 're-runs are not enabled';
    case 'QUEUE_SUSPENDED':
      return 'the queue is suspended';
    case 'UNKNOWN_STATE':
      return 'its state could not be read';
    case 'NOT_FOUND':
      return 'the job is no longer available';
    case 'TOPIC_NOT_PERMITTED':
      return 'this job is outside your topic scope';
    default:
      return 'the server refused it';
  }
}

function skippedItems(plan: ActionPlan): ActionPlanItem[] {
  return plan.items.filter((item) => !item.allowed);
}

/** One clause for the whole skip count, or a pointer to the rows when the reasons differ. */
function skipSummary(plan: ActionPlan): string {
  const reasons = [...new Set(skippedItems(plan).map((item) => item.reason))];
  if (reasons.length !== 1) return `${plan.blocked} will be skipped — for different reasons, below`;
  return `${plan.blocked} will be skipped — ${skipClause(reasons[0], plan.action)}`;
}

/** "1 job will be retried", "3 jobs will be stopped" — the verb, not "applied". */
function allowedSummary(plan: ActionPlan): string {
  return `${plan.allowed} ${plan.allowed === 1 ? 'job' : 'jobs'} will be ${verbOf(plan.action)}`;
}

function characterHint(count: number, minimum: number): string {
  const missing = Math.max(0, minimum - count);
  if (missing === 0) return `${count} of ${MAX_REASON} characters — minimum ${minimum} met.`;
  return `Required — ${missing} more character${missing === 1 ? '' : 's'} (minimum ${minimum}).`;
}

/** Why the submit button cannot be pressed yet, in the operator's words. */
function deadlineHint(confirmLabel: string, minimum: number, reasonTooShort: boolean, needsAt: boolean): string {
  const blockers: string[] = [];
  if (reasonTooShort) blockers.push(`a reason of at least ${minimum} characters`);
  if (needsAt) blockers.push('a time for it to run');
  return blockers.length ? `${confirmLabel} needs ${blockers.join(' and ')}.` : '';
}

/** F14: one compact line so the operator can see which of the same-label rows is about to move. */
function SubjectIdentity({ subject }: { subject: Job }) {
  return (
    <p className="ajm-modal__identity ajm-mono" data-subject={subject.id}>
      <span>{subject.queue || 'no queue'}</span>
      {' · created '}
      <span>{relativeTime(subject.created)}</span>
      {' · '}
      <span>{stateLabel(subject.state)}</span>
    </p>
  );
}

/**
 * F15/F25: the dry run reads as the verb ("1 job will be retried") and announces itself politely,
 * so someone still typing the reason hears the plan and the reason for every skipped row.
 *
 * Motion: `ajm-plan--arrive` is a mount hook, not a state. The block only exists once the server
 * has answered, so the CSS can play a one-shot arrival the moment the answer lands — and because
 * the dialog unmounts when it closes, every open that reaches a plan arrives again.
 */
function DryRunPlan({ plan }: { plan: ActionPlan }) {
  const more = plan.blocked - MAX_LISTED_BLOCKED;
  return (
    <div
      className="ajm-plan ajm-plan--arrive"
      data-plan={`${plan.allowed}-${plan.blocked}`}
      role="status" aria-live="polite"
      aria-atomic="true"
    >
      <p className="ajm-plan__summary">
        <Check size={14} aria-hidden /> {allowedSummary(plan)}
        {plan.blocked > 0 ? (
          <>
            {' · '}
            <X size={14} aria-hidden /> {skipSummary(plan)}
          </>
        ) : null}
      </p>
      {skippedItems(plan).slice(0, MAX_LISTED_BLOCKED).map((item) => (
        <p key={item.jobId} className="ajm-plan__blocked">
          <code>{shortId(item.jobId)}</code> {skipClause(item.reason, plan.action)}
        </p>
      ))}
      {more > 0 ? <p className="ajm-plan__blocked">and {more} more not listed</p> : null}
    </div>
  );
}

/** F13: the field states the rule it enforces, counts down to it, and stays invalid until it does. */
function ReasonField({
  reason,
  minimum,
  onReason,
}: {
  reason: string;
  minimum: number;
  onReason: (value: string) => void;
}) {
  const trimmed = reason.trim();
  const tooShort = trimmed.length < minimum;
  return (
    <div className="ajm-field">
      <label htmlFor="ajm-confirm-reason">
        <span id="ajm-confirm-reason-label">Reason</span>{' '}
        <span className="ajm-field__requirement">(required, {minimum}+ characters)</span>
      </label>
      <textarea
        id="ajm-confirm-reason"
        value={reason}
        onChange={(event) => onReason(event.target.value)}
        rows={3}
        placeholder="Why is this change being made?"
        maxLength={MAX_REASON}
        required
        aria-labelledby="ajm-confirm-reason-label"
        aria-describedby="ajm-reason-help"
        aria-invalid={tooShort && reason.length > 0}
      />
      <small id="ajm-reason-help" className="ajm-field__help">
        {characterHint(trimmed.length, minimum)}
      </small>
    </div>
  );
}

export function ConfirmDialog({
  open,
  title,
  subject,
  description,
  confirmLabel,
  tone = 'primary',
  reason,
  onReason,
  requireReason,
  minReasonLength = 3,
  plan,
  planLoading,
  busy,
  error,
  at,
  onAt,
  minAt,
  onCancel,
  onConfirm,
}: {
  open: boolean;
  title: string;
  /**
   * F14: the one job this dialog is about. When present the heading carries its id — three fixture
   * rows can share a topic label, and the label alone cannot tell the operator which one commits.
   * Batches keep the caller's count-based `title`.
   */
  subject?: Job;
  description: string;
  confirmLabel: string;
  tone?: 'primary' | 'danger';
  reason: string;
  onReason: (value: string) => void;
  requireReason: boolean;
  /** The server's `minReasonLength`; the submit button mirrors it instead of hardcoding 3 (M9). */
  minReasonLength?: number;
  /** F1.5 dry-run: what the batch would do, evaluated by the server's one matrix. */
  plan?: ActionPlan | null;
  planLoading?: boolean;
  busy?: boolean;
  error?: string;
  /** F2.6: when provided, the dialog asks for the scheduled instant. */
  at?: string;
  onAt?: (value: string) => void;
  minAt?: string;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  const dialogRef = useRef<HTMLDivElement>(null);
  const onCancelRef = useRef(onCancel);
  onCancelRef.current = onCancel;
  useInertBackground(open);
  const busyRef = useRef(busy);
  busyRef.current = busy;

  useEffect(() => {
    if (!open) return;
    const root = dialogRef.current;
    if (!root) return;
    const previous = document.activeElement as HTMLElement | null;
    const focusable = () => Array.from(root.querySelectorAll<HTMLElement>(
      'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])',
    )).filter((element) => {
      if (element.hidden || element.closest('[hidden]') !== null) return false;
      const details = element.closest('details');
      if (details && !details.open && element.closest('summary') === null) return false;
      return true;
    });
    const initial = requireReason ? root.querySelector<HTMLElement>('textarea') : root.querySelector<HTMLElement>('[data-cancel]');
    (initial ?? focusable()[0])?.focus();
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        // Claim the key so the drawer underneath does not also close, and keep the
        // event from reaching other document-level handlers.
        event.preventDefault();
        event.stopPropagation();
        // While the request is in flight the dialog cannot be dismissed: Escape must not hide a
        // submit the server may already have accepted.
        if (busyRef.current) return;
        onCancelRef.current();
        return;
      }
      if (event.key !== 'Tab') return;
      const nodes = focusable();
      if (!nodes.length) {
        event.preventDefault();
        root.focus();
        return;
      }
      const firstNode = nodes[0];
      const lastNode = nodes.at(-1);
      const active = document.activeElement;
      const outside = active === root || !root.contains(active);
      if (event.shiftKey && (outside || active === firstNode)) {
        event.preventDefault();
        lastNode?.focus();
      } else if (!event.shiftKey && (outside || active === lastNode)) {
        event.preventDefault();
        firstNode.focus();
      }
    };
    // Capture, not bubble: AEM's shell binds a body-level keydown handler that stops the event
    // before it reaches `document`, so a bubble-bound listener never saw Escape and the dialog
    // could not be dismissed with the keyboard. Capture runs ahead of the shell; the
    // `stopPropagation` in `onKey` keeps the key from reaching the drawer underneath.
    document.addEventListener('keydown', onKey, true);
    return () => {
      document.removeEventListener('keydown', onKey, true);
      if (previous?.isConnected) {
        previous.focus();
      }
    };
  }, [open, requireReason]);

  if (!open) return null;

  const minimum = Math.max(1, minReasonLength);
  const trimmed = reason.trim();
  const reasonTooShort = requireReason && trimmed.length < minimum;
  const minAtMs = minAt ? new Date(minAt).getTime() : Number.NaN;
  const atMs = at ? new Date(at).getTime() : Number.NaN;
  const atBeforeMin = onAt !== undefined && Boolean(at)
    && Number.isFinite(minAtMs)
    && (!Number.isFinite(atMs) || atMs < minAtMs);
  const needsAt = onAt !== undefined && (!at || atBeforeMin);
  const heading = subject
    ? `${confirmLabel} “${subject.topicLabel || subject.topic}” · ${shortId(subject.id)}`
    : title;
  // F13: the submit button is dead until these are met, so it has to say why — in the body, as the
  // description of the button, and as its tooltip.
  const deadline = deadlineHint(confirmLabel, minimum, reasonTooShort, needsAt);
  /**
   * Motion: the one predicate the commit is gated on, reused for `data-ready` so the acknowledgement
   * cannot drift from the disabled semantics. The CSS plays a one-shot scale + colour settle the
   * instant this flips, which is the moment the dry run becomes a live change.
   */
  const blocked = Boolean(busy) || reasonTooShort || needsAt;

  return createPortal(
    <div
      className="ajm-modal-backdrop ajm-portal ajm-portal--bare"
      role="presentation"
      onMouseDown={() => {
        if (!busy) onCancel();
      }}
    >
      <div
        ref={dialogRef}
        className="ajm-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="ajm-confirm-title"
        tabIndex={-1}
        onMouseDown={(event) => event.stopPropagation()}
      >
        <div className={`ajm-modal__icon ajm-modal__icon--${tone}`}>
          <AlertTriangle size={22} />
        </div>
        <div className="ajm-modal__body">
          <h2 id="ajm-confirm-title">{heading}</h2>
          {subject ? <SubjectIdentity subject={subject} /> : null}
          <p>{description}</p>
          {onAt ? (
            <label className="ajm-field">
              <span>Run at</span>
              <input
                type="datetime-local"
                value={at ?? ''}
                min={minAt}
                onChange={(event) => onAt(event.target.value)}
              />
              <small className="ajm-muted">
                A scheduled job is an announcement, not a guarantee: it is not queued until it
                fires.
              </small>
            </label>
          ) : null}
          {requireReason ? <ReasonField reason={reason} minimum={minimum} onReason={onReason} /> : null}
          {planLoading ? <p className="ajm-muted">Checking what this would change…</p> : null}
          {plan && !planLoading ? <DryRunPlan plan={plan} /> : null}
          {error ? <div className="ajm-inline-error">{error}</div> : null}
          {deadline ? (
            <p id="ajm-confirm-hint" className="ajm-modal__hint" data-disabled-reason={reasonTooShort ? 'reason' : 'time'}>
              {deadline}
            </p>
          ) : null}
        </div>
        <div className="ajm-modal__actions">
          <button type="button" data-cancel className="ajm-button ajm-button--ghost" onClick={onCancel} disabled={busy}>
            Cancel
          </button>
          <button
            type="button"
            className={`ajm-button ${tone === 'danger' ? 'ajm-button--danger' : 'ajm-button--primary'}`}
            onClick={onConfirm}
            disabled={blocked}
            data-ready={blocked ? undefined : 'true'}
            aria-describedby={deadline ? 'ajm-confirm-hint' : undefined}
            title={deadline || undefined}
          >
            {busy ? 'Working…' : confirmLabel}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}