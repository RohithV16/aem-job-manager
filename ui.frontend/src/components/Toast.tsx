import { useCallback, useEffect, useRef, useState } from 'react';
import { AlertTriangle, CheckCircle2, Info, X, XCircle } from 'lucide-react';
import { canAnimate, MOTION_MS } from '../lib/motion';

export type ToastTone = 'success' | 'error' | 'info' | 'warning';

export interface ToastMessage {
  id: number;
  tone: ToastTone;
  title: string;
  detail?: string;
}

/** F4.7: the stack is capped so a burst of writes cannot fill the viewport. */
export const TOAST_LIMIT = 3;

/**
 * Errors stay until dismissed: an error is often a refusal the operator has to read and act on,
 * and a 9 s timer can remove it before it is finished (WCAG 2.2.1). Success/info/warning remain
 * brief; hover or keyboard focus pauses their clock.
 */
const TTL_MS: Record<ToastTone, number> = { success: 5000, info: 5000, warning: 7000, error: 0 };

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
 * - A dismissed toast leaves rather than vanishing: `data-leaving` (and the
 *   `ajm-toast--out` class) holds it on screen for `MOTION_MS.toastExit`, and only
 *   then is it removed. At motion off there is no exit to watch, so it goes at once.
 * - Each toast's status text owns its politeness (errors assertive); the Dismiss button is a
 *   sibling of that live region rather than a child, so the control is not re-announced with
 *   the message.
 */
export function ToastViewport({
  toasts,
  onDismiss,
}: Readonly<{ toasts: ToastMessage[]; onDismiss: (id: number) => void }>) {
  const visible = toasts.slice(-TOAST_LIMIT).reverse();
  const [paused, setPaused] = useState(false);

  return (
    <section
      className="ajm-toasts"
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
    </section>
  );
}

function Toast({
  toast,
  paused,
  onDismiss,
}: Readonly<{
  toast: ToastMessage;
  paused: boolean;
  onDismiss: (id: number) => void;
}>) {
  const Icon = icons[toast.tone];
  const ttl = TTL_MS[toast.tone];
  const remaining = useRef(ttl);
  const startedAt = useRef(0);
  /** True between "dismiss was asked for" and the toast actually being removed. */
  const [leaving, setLeaving] = useState(false);
  /** One dismissal per toast, whichever path asked for it (button, TTL, a second click mid-exit). */
  const exited = useRef(false);

  const commit = useCallback(() => {
    if (exited.current) return;
    exited.current = true;
    onDismiss(toast.id);
  }, [onDismiss, toast.id]);
  // Read through a ref: the exit timer must not be restarted (and the toast kept on screen) because
  // the caller happened to re-render with a new callback identity.
  const commitRef = useRef(commit);
  commitRef.current = commit;

  const requestDismiss = useCallback(() => {
    if (exited.current) return;
    // No motion to wait for: not a decorative animation, just the removal.
    if (!canAnimate()) {
      commit();
      return;
    }
    setLeaving(true);
  }, [commit]);

  // The exit itself: hold the toast for one `toastExit`, then remove it. Unmount clears the timer,
  // so an unmounted toast can never call back into a dead viewport.
  useEffect(() => {
    if (!leaving) return undefined;
    const timer = window.setTimeout(() => commitRef.current(), MOTION_MS.toastExit);
    return () => window.clearTimeout(timer);
  }, [leaving]);

  // A tone upgrade (same toast, longer TTL) restarts the clock with the longer budget.
  useEffect(() => {
    remaining.current = ttl;
  }, [ttl]);

  useEffect(() => {
    // Errors (ttl 0) have no timer: they stay until the operator dismisses them.
    if (ttl <= 0 || paused || leaving) return undefined;
    startedAt.current = Date.now();
    const timer = window.setTimeout(requestDismiss, remaining.current);
    return () => {
      window.clearTimeout(timer);
      remaining.current = Math.max(0, remaining.current - (Date.now() - startedAt.current));
    };
  }, [paused, leaving, requestDismiss, ttl]);

  const content = (
    <>
      <Icon size={18} aria-hidden="true" />
      <div className="ajm-toast__body">
        <strong>{toast.title}</strong>
        {toast.detail ? <span>{toast.detail}</span> : null}
      </div>
    </>
  );
  const className = `ajm-toast ajm-toast--${toast.tone}${paused ? ' ajm-toast--paused' : ''}${leaving ? ' ajm-toast--out' : ''}`;
  const dataLeaving = leaving ? 'true' : undefined;

  return (
    <div
      className={className}
      data-toast-tone={toast.tone}
      data-leaving={dataLeaving}
    >
      {toast.tone === 'error' ? (
        <div className="ajm-toast__live" role="alert" aria-live="assertive" aria-atomic="true">
          {content}
        </div>
      ) : (
        <output className="ajm-toast__live" aria-live="polite" aria-atomic="true">
          {content}
        </output>
      )}
      <button type="button" className="ajm-icon-button" aria-label={`Dismiss: ${toast.title}`} onClick={requestDismiss}>
        <X size={15} aria-hidden="true" />
      </button>
    </div>
  );
}
