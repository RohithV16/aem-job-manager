import { useEffect, useRef } from 'react';
import { AlertTriangle, Check, X } from 'lucide-react';
import type { ActionPlan } from '../api/types';

export function ConfirmDialog({
  open,
  title,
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

  useEffect(() => {
    if (!open) return;
    const root = dialogRef.current;
    if (!root) return;
    const previous = document.activeElement as HTMLElement | null;
    const focusable = () => Array.from(root.querySelectorAll<HTMLElement>(
      'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])',
    )).filter((element) => element.offsetParent !== null);
    const initial = requireReason ? root.querySelector<HTMLElement>('textarea') : root.querySelector<HTMLElement>('[data-cancel]');
    (initial ?? focusable()[0])?.focus();
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        // Claim the key so the drawer underneath does not also close, and keep the
        // event from reaching other document-level handlers.
        event.preventDefault();
        event.stopPropagation();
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
      const lastNode = nodes[nodes.length - 1];
      if (event.shiftKey && document.activeElement === firstNode) {
        event.preventDefault();
        lastNode.focus();
      } else if (!event.shiftKey && document.activeElement === lastNode) {
        event.preventDefault();
        firstNode.focus();
      }
    };
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('keydown', onKey);
      if (previous?.isConnected) {
        previous.focus();
      }
    };
  }, [open, requireReason]);

  if (!open) return null;

  return (
    <div className="ajm-modal-backdrop" role="presentation" onMouseDown={onCancel}>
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
          <h2 id="ajm-confirm-title">{title}</h2>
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
          {requireReason ? (
            <label className="ajm-field">
              <span>Reason</span>
              <textarea
                value={reason}
                onChange={(event) => onReason(event.target.value)}
                rows={3}
                placeholder="Why is this change being made?"
                maxLength={500}
              />
            </label>
          ) : null}
          {planLoading ? <p className="ajm-muted">Checking what this would change…</p> : null}
          {plan && !planLoading ? (
            <div className="ajm-plan" data-plan={`${plan.allowed}-${plan.blocked}`}>
              <p className="ajm-plan__summary">
                <Check size={14} aria-hidden /> {plan.allowed} will be applied
                {plan.blocked > 0 ? (
                  <>
                    {' · '}
                    <X size={14} aria-hidden /> {plan.blocked} will be skipped
                  </>
                ) : null}
              </p>
              {plan.items.filter((item) => !item.allowed).slice(0, 6).map((item) => (
                <p key={item.jobId} className="ajm-plan__blocked">
                  <code>{item.jobId}</code> {item.reason}
                </p>
              ))}
            </div>
          ) : null}
          {error ? <div className="ajm-inline-error">{error}</div> : null}
        </div>
        <div className="ajm-modal__actions">
          <button type="button" data-cancel className="ajm-button ajm-button--ghost" onClick={onCancel} disabled={busy}>
            Cancel
          </button>
          <button
            type="button"
            className={`ajm-button ${tone === 'danger' ? 'ajm-button--danger' : 'ajm-button--primary'}`}
            onClick={onConfirm}
            disabled={busy || (requireReason && reason.trim().length < Math.max(1, minReasonLength))
              || (onAt !== undefined && !at)}
          >
            {busy ? 'Working…' : confirmLabel}
          </button>
        </div>
      </div>
    </div>
  );
}
