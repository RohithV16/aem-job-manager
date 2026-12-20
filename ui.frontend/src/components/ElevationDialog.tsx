import { useEffect, useId, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { ShieldCheck } from 'lucide-react';
import { ticketMatches } from '../lib/elevation';
import { useInertBackground } from '../lib/useInertBackground';

/** The window the dialog offers when the operator has not chosen one. */
const DEFAULT_MINUTES = 30;

function reasonHintText(reasonMissing: number, minimumReason: number): string {
  if (reasonMissing === 0) return `Minimum ${minimumReason} characters met.`;
  const characterWord = reasonMissing === 1 ? 'character' : 'characters';
  return `Required — ${reasonMissing} more ${characterWord} (minimum ${minimumReason}).`;
}

function reasonIsInvalid(reasonMissing: number, reasonLength: number): true | undefined {
  if (reasonMissing > 0 && reasonLength > 0) return true;
  return undefined;
}

/**
 * Grants a time-boxed break-glass elevation. Deliberately not a yes/no dialog: the reason, the
 * ticket and the window are the audit record, so they are entered before writes are enabled.
 */
export function ElevationDialog({
  open,
  maxMinutes,
  minReasonLength = 3,
  ticketPattern,
  busy,
  error,
  onCancel,
  onConfirm,
}: Readonly<{
  open: boolean;
  maxMinutes: number;
  /** The server's `minReasonLength`, so the dialog and the servlet agree. */
  minReasonLength?: number;
  /** The configured ticket rule, or null when the server does not enforce one. */
  ticketPattern?: string | null;
  busy: boolean;
  error?: string;
  onCancel: () => void;
  onConfirm: (minutes: number, reason: string, ticket: string) => void;
}>) {
  const fieldId = useId();
  useInertBackground(open);
  const [minutes, setMinutes] = useState(DEFAULT_MINUTES);
  const [reason, setReason] = useState('');
  const [ticket, setTicket] = useState('');
  const [ticketError, setTicketError] = useState<string | null>(null);
  const dialogRef = useRef<HTMLDialogElement>(null);
  const opener = useRef<Element | null>(null);
  // The shell passes an inline arrow; keeping it in a ref lets the effect below run on `open` only,
  // so it does not re-focus the dialog on every parent render.
  const cancelRef = useRef(onCancel);
  cancelRef.current = onCancel;
  const busyRef = useRef(busy);
  busyRef.current = busy;

  /**
   * A grant describes one incident, so the next one starts blank. The dialog stays mounted while it
   * is closed, and it used to re-open showing the previous submission's reason, ticket and window —
   * an audit record the operator never wrote for this incident.
   */
  useEffect(() => {
    if (!open) return;
    setMinutes(DEFAULT_MINUTES);
    setReason('');
    setTicket('');
    setTicketError(null);
  }, [open]);

  /** A modal: focus moves in, Tab cannot leave, Escape closes, and focus goes back to the trigger. */
  useEffect(() => {
    if (!open) return undefined;
    const root = dialogRef.current;
    if (!root) return undefined;
    opener.current = document.activeElement;
    // No layout-based visibility filter (`offsetParent`): jsdom has no layout, and a dialog that
    // renders a control has it on screen — the selector already skips disabled and hidden ones.
    const focusable = () => Array.from(root.querySelectorAll<HTMLElement>(
      'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])',
    )).filter((element) => !element.hidden);
    (root.querySelector<HTMLElement>('textarea') ?? focusable()[0] ?? root).focus();

    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        // Claim the key: the drawer this was opened from must not also close.
        event.preventDefault();
        event.stopPropagation();
        // While the grant request is in flight the dialog cannot be dismissed.
        if (busyRef.current) return;
        cancelRef.current();
        return;
      }
      if (event.key !== 'Tab') return;
      const nodes = focusable();
      if (!nodes.length) {
        event.preventDefault();
        root.focus();
        return;
      }
      const first = nodes[0];
      const last = nodes.at(-1);
      const active = document.activeElement;
      const outside = !root.contains(active);
      if (event.shiftKey && (active === first || outside)) {
        event.preventDefault();
        last?.focus();
      } else if (!event.shiftKey && (active === last || outside)) {
        event.preventDefault();
        first.focus();
      }
    };

    // Capture, not bubble — see ConfirmDialog: the AEM shell's body-level keydown handler stops
    // the event before it reaches `document`, which left Escape dead in this dialog.
    document.addEventListener('keydown', onKey, true);
    return () => {
      document.removeEventListener('keydown', onKey, true);
      const target = opener.current as HTMLElement | null;
      if (target?.isConnected) target.focus();
    };
  }, [open]);

  if (!open) {
    return null;
  }

  // M6: never render an empty window list. A shipped maxElevationMinutes below 15 used to leave
  // zero options while the dialog silently sent the stale 30.
  const offered = [5, 15, 30, 60, 120].filter((value) => value <= maxMinutes);
  const windows = offered.length ? offered : [Math.max(5, maxMinutes)];
  const selected = windows.includes(minutes) ? minutes : (windows.at(-1) ?? windows[0]);
  const minimumReason = Math.max(1, minReasonLength);
  const trimmedReason = reason.trim();
  const reasonMissing = Math.max(0, minimumReason - trimmedReason.length);
  const reasonHint = reasonHintText(reasonMissing, minimumReason);
  const reasonInvalid = reasonIsInvalid(reasonMissing, reason.length);

  /**
   * Submits only when the optional ticket rule is satisfied. The server still has the last word —
   * this only saves a round trip and says what shape the ticket needs while it is typed.
   */
  const submit = () => {
    if (!ticketMatches(ticketPattern, ticket.trim())) {
      setTicketError(`The ticket must match ${ticketPattern}.`);
      return;
    }
    setTicketError(null);
    onConfirm(selected ?? windows[0], reason.trim(), ticket.trim());
  };

  // Portalled like the other overlays: inside `.ajm-shell` under AEM's transformed layout panel a
  // `position: fixed` backdrop is contained by the panel and cannot clear coral-shell-header.
  return createPortal(
    <div className="ajm-modal-backdrop ajm-portal">
      <button
        type="button"
        className="ajm-dialog-dismiss"
        aria-label="Close elevation dialog"
        onMouseDown={() => {
          if (!busy) onCancel();
        }}
        onKeyDown={(event) => {
          if (!busy && (event.key === 'Enter' || event.key === ' ')) onCancel();
        }}
      />
      <dialog
        open
        ref={dialogRef}
        className="ajm-modal ajm-modal--elevation"
        aria-modal="true"
        aria-labelledby={`${fieldId}-title`}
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
            required
            aria-required="true"
            aria-describedby={`${fieldId}-reason-hint`}
            aria-invalid={reasonInvalid}
            onChange={(event) => setReason(event.target.value)}
            placeholder="Change window, incident id, why writes are needed"
          />
          <p id={`${fieldId}-reason-hint`} className="ajm-muted">
            {reasonHint}
          </p>
          <label htmlFor={`${fieldId}-ticket`}>
            Ticket {ticketPattern ? '' : '(optional)'}
          </label>
          <input
            id={`${fieldId}-ticket`}
            value={ticket}
            aria-invalid={ticketError ? true : undefined}
            aria-describedby={ticketPattern ? `${fieldId}-ticket-hint` : undefined}
            onChange={(event) => {
              setTicket(event.target.value);
              if (ticketError) setTicketError(null);
            }}
            placeholder={ticketPattern ? 'INC-1234' : 'CHG-1234'}
          />
          {ticketPattern ? (
            <p id={`${fieldId}-ticket-hint`} className="ajm-muted">
              This instance requires a ticket that matches <code>{ticketPattern}</code>.
            </p>
          ) : null}
          {ticketError ? <p className="ajm-form__error" role="alert">{ticketError}</p> : null}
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
          <button type="button" className="ajm-button ajm-button--ghost" onClick={onCancel} disabled={busy}>
            Cancel
          </button>
          <button
            type="button"
            className="ajm-button ajm-button--primary"
            disabled={busy || reasonMissing > 0}
            onClick={submit}
          >
            {busy ? 'Enabling…' : 'Enable writes'}
          </button>
        </footer>
      </dialog>
    </div>,
    document.body,
  );
}
