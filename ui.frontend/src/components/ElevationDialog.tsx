import { useId, useState } from 'react';
import { ShieldCheck } from 'lucide-react';

/**
 * Grants a time-boxed break-glass elevation. Deliberately not a yes/no dialog: the reason, the
 * ticket and the window are the audit record, so they are entered before writes are enabled.
 */
export function ElevationDialog({
  open,
  maxMinutes,
  minReasonLength = 3,
  busy,
  error,
  onCancel,
  onConfirm,
}: {
  open: boolean;
  maxMinutes: number;
  /** The server's `minReasonLength`, so the dialog and the servlet agree. */
  minReasonLength?: number;
  busy: boolean;
  error?: string;
  onCancel: () => void;
  onConfirm: (minutes: number, reason: string, ticket: string) => void;
}) {
  const fieldId = useId();
  const [minutes, setMinutes] = useState(30);
  const [reason, setReason] = useState('');
  const [ticket, setTicket] = useState('');

  if (!open) {
    return null;
  }

  // M6: never render an empty window list. A shipped maxElevationMinutes below 15 used to leave
  // zero options while the dialog silently sent the stale 30.
  const offered = [5, 15, 30, 60, 120].filter((value) => value <= maxMinutes);
  const windows = offered.length ? offered : [Math.max(5, maxMinutes)];
  const selected = windows.includes(minutes) ? minutes : windows[windows.length - 1];

  return (
    <div className="ajm-modal-backdrop" role="presentation" onMouseDown={onCancel}>
      <div
        className="ajm-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby={`${fieldId}-title`}
        onMouseDown={(event) => event.stopPropagation()}
      >
        <header className="ajm-modal__header">
          <h2 id={`${fieldId}-title`}>
            <ShieldCheck size={16} aria-hidden /> Enable writes
          </h2>
        </header>
        <div className="ajm-modal__body">
          <p className="ajm-muted">
            Read-only mode is on. This enables writes for <strong>you</strong> — and only you — until the
            window ends; a colleague&apos;s grant never lifts yours. The grant and its end are recorded in
            the audit trail.
          </p>
          <label htmlFor={`${fieldId}-reason`}>Reason</label>
          <textarea
            id={`${fieldId}-reason`}
            value={reason}
            rows={2}
            autoFocus
            onChange={(event) => setReason(event.target.value)}
            placeholder="Change window, incident id, why writes are needed"
          />
          <label htmlFor={`${fieldId}-ticket`}>Ticket (optional)</label>
          <input
            id={`${fieldId}-ticket`}
            value={ticket}
            onChange={(event) => setTicket(event.target.value)}
            placeholder="CHG-1234"
          />
          <label htmlFor={`${fieldId}-minutes`}>Window</label>
          <select
            id={`${fieldId}-minutes`}
            value={selected}
            onChange={(event) => setMinutes(Number(event.target.value))}
          >
            {windows.map((value) => (
              <option key={value} value={value}>
                {value} minutes
              </option>
            ))}
          </select>
          {error ? <p className="ajm-form__error" role="alert">{error}</p> : null}
        </div>
        <footer className="ajm-modal__actions">
          <button type="button" className="ajm-button ajm-button--ghost" onClick={onCancel}>
            Cancel
          </button>
          <button
            type="button"
            className="ajm-button"
            disabled={busy || reason.trim().length < Math.max(1, minReasonLength)}
            onClick={() => onConfirm(selected, reason.trim(), ticket.trim())}
          >
            {busy ? 'Enabling…' : 'Enable writes'}
          </button>
        </footer>
      </div>
    </div>
  );
}
