import { useEffect, useRef } from 'react';
import { AlertTriangle } from 'lucide-react';

export function ConfirmDialog({
  open,
  title,
  description,
  confirmLabel,
  tone = 'primary',
  reason,
  onReason,
  requireReason,
  busy,
  error,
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
  busy?: boolean;
  error?: string;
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
      previous?.focus();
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
            disabled={busy || (requireReason && reason.trim().length < 3)}
          >
            {busy ? 'Working…' : confirmLabel}
          </button>
        </div>
      </div>
    </div>
  );
}
