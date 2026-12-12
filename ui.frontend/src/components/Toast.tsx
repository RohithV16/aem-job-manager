import { useCallback, useEffect, useRef, useState } from 'react';
import { AlertTriangle, CheckCircle2, Info, X, XCircle } from 'lucide-react';

export type ToastTone = 'success' | 'error' | 'info' | 'warning';

export interface ToastMessage {
  id: number;
  tone: ToastTone;
  title: string;
  detail?: string;
}

/** F4.7: the stack is capped so a burst of writes cannot fill the viewport. */
export const TOAST_LIMIT = 3;

const TTL_MS: Record<ToastTone, number> = { success: 5000, info: 5000, warning: 7000, error: 9000 };

const icons = {
  success: CheckCircle2,
  error: XCircle,
  warning: AlertTriangle,
  info: Info,
};

/**
 * The toast stack (F4.7).
 *
 * - At most `TOAST_LIMIT` (3) are visible. The newest sits on top; the viewport
 *   slices defensively even if a caller forgets, so the cap is a property of the
 *   component rather than a convention in `App`.
 * - The stack is `position: fixed`, so adding or removing a toast never moves the
 *   page underneath it.
 * - Auto-dismiss stops while the pointer is over the stack or focus is inside it,
 *   and resumes with the time that was left — reading a toast must not race a
 *   timer, and dismissing one you are reading must not happen under the cursor.
 * - No live-region wrapper: each toast owns its politeness (errors assertive), so
 *   a failure is never queued behind routine "Saved" chatter.
 */
export function ToastViewport({ toasts, onDismiss }: { toasts: ToastMessage[]; onDismiss: (id: number) => void }) {
  const visible = toasts.slice(-TOAST_LIMIT).reverse();
  const [paused, setPaused] = useState(false);

  return (
    <div
      className="ajm-toasts"
      role="region"
      aria-label="Notifications"
      data-toast-count={visible.length}
      data-toast-paused={paused ? 'true' : 'false'}
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      onFocusCapture={() => setPaused(true)}
      onBlurCapture={(event) => {
        // Keep the pause while focus stays inside the stack (e.g. tab between two toasts).
        if (!event.currentTarget.contains(event.relatedTarget as Node | null)) setPaused(false);
      }}
    >
      {visible.map((toast) => (
        <Toast key={toast.id} toast={toast} paused={paused} onDismiss={onDismiss} />
      ))}
    </div>
  );
}

function Toast({
  toast,
  paused,
  onDismiss,
}: {
  toast: ToastMessage;
  paused: boolean;
  onDismiss: (id: number) => void;
}) {
  const Icon = icons[toast.tone];
  const ttl = TTL_MS[toast.tone];
  const remaining = useRef(ttl);
  const startedAt = useRef(0);
  const dismiss = useCallback(() => onDismiss(toast.id), [onDismiss, toast.id]);

  useEffect(() => {
    if (paused) return undefined;
    startedAt.current = Date.now();
    const timer = window.setTimeout(dismiss, remaining.current);
    return () => {
      window.clearTimeout(timer);
      remaining.current = Math.max(0, remaining.current - (Date.now() - startedAt.current));
    };
  }, [paused, dismiss]);

  // A tone upgrade (same toast, longer TTL) restarts the clock with the longer budget.
  useEffect(() => {
    remaining.current = ttl;
  }, [ttl]);

  return (
    <div
      className={`ajm-toast ajm-toast--${toast.tone}${paused ? ' ajm-toast--paused' : ''}`}
      role={toast.tone === 'error' ? 'alert' : 'status'}
      aria-live={toast.tone === 'error' ? 'assertive' : 'polite'}
      aria-atomic="true"
      data-toast-tone={toast.tone}
    >
      <Icon size={18} aria-hidden="true" />
      <div className="ajm-toast__body">
        <strong>{toast.title}</strong>
        {toast.detail ? <span>{toast.detail}</span> : null}
      </div>
      <button type="button" className="ajm-icon-button" aria-label={`Dismiss: ${toast.title}`} onClick={dismiss}>
        <X size={15} />
      </button>
    </div>
  );
}
