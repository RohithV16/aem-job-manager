import { useEffect, useRef, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { useInertBackground } from '../lib/useInertBackground';
import { Maximize2, X } from 'lucide-react';
import { closeOpenDisclosure, dialogIsOpen } from '../lib/keyboard';

/**
 * The job popup: the same detail component the route renders, over the list it was opened from.
 *
 * It is a real modal: Escape closes, a click on the backdrop closes, Tab cannot walk out of the
 * panel, the page behind does not scroll, and focus returns to the row that opened it. The list
 * stays mounted underneath, so closing lands back on the same scroll offset.
 *
 * It is portalled to `document.body` on purpose. AEM wraps the console in a Granite layout panel
 * that carries a transform, and a transformed ancestor makes `position: fixed` resolve against the
 * panel instead of the viewport — the backdrop then stopped at the content area and the AEM header
 * stayed bright. At the body there is no such ancestor, so the backdrop covers the whole viewport.
 */
export function JobDetailDialog({
  children,
  label,
  onClose,
  onOpenFullPage,
}: Readonly<{
  children: ReactNode;
  /** Identifies which job this dialog shows, e.g. its topic label and id. */
  label?: string;
  onClose: () => void;
  /** Hand the same job to the route's full-page view; the address bar does not change. */
  onOpenFullPage?: () => void;
}>) {
  const panel = useRef<HTMLDialogElement>(null);
  const opener = useRef<Element | null>(null);
  // The shell passes an inline arrow; keeping it in a ref lets the modal effect run once on mount,
  // so a parent re-render cannot steal focus or overwrite the opener we must return to.
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;
  // Mounted only while open, so it is always the modal in front.
  useInertBackground(true);

  useEffect(() => {
    opener.current = document.activeElement;
    const body = document.body;
    const previousOverflow = body.style.overflow;
    body.style.overflow = 'hidden';
    // The panel, not the first control: a screen reader announces the dialog's label before the
    // reader starts walking its buttons.
    panel.current?.focus();

    const onKeyDown = (event: KeyboardEvent) => {
      // The detail page's own handler runs first (child effects mount before the parent's) and
      // claims Escape when it closed a menu; do not close the popup on the same press.
      if (event.defaultPrevented) return;
      // A confirm dialog or the command palette opened from the popup owns the keyboard: it
      // renders above this one, so Escape must close it rather than the popup underneath.
      if (dialogIsOpen(document, panel.current)) return;
      if (event.key === 'Escape') {
        if (closeOpenDisclosure(panel.current)) {
          event.stopPropagation();
          return;
        }
        event.stopPropagation();
        onCloseRef.current();
        return;
      }
      if (event.key !== 'Tab' || !panel.current) return;
      const focusable = Array.from(
        panel.current.querySelectorAll<HTMLElement>(
          'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
        ),
      ).filter((node) => {
        if (node.hidden || node.closest('[hidden]') !== null) return false;
        const details = node.closest('details');
        if (details && !details.open && node.closest('summary') === null) return false;
        const style = window.getComputedStyle?.(node);
        return !style || (style.display !== 'none' && style.visibility !== 'hidden');
      });
      if (focusable.length === 0) return;
      const first = focusable[0];
      const last = focusable.at(-1);
      const active = document.activeElement;
      const outside = active === panel.current || !panel.current.contains(active);
      if (event.shiftKey && (outside || active === first)) {
        event.preventDefault();
        last?.focus();
      } else if (!event.shiftKey && (outside || active === last)) {
        event.preventDefault();
        first.focus();
      }
    };

    document.addEventListener('keydown', onKeyDown, true);
    return () => {
      document.removeEventListener('keydown', onKeyDown, true);
      body.style.overflow = previousOverflow;
      const target = opener.current as HTMLElement | null;
      // `preventScroll` keeps the list at the offset it was left at.
      target?.focus?.({ preventScroll: true });
    };
  }, []);

  return createPortal(
    <div className="ajm-dialog ajm-portal">
      <button
        type="button"
        className="ajm-dialog-dismiss"
        aria-label="Close job detail"
        onMouseDown={() => onCloseRef.current()}
        onKeyDown={(event) => {
          if (event.key === 'Enter' || event.key === ' ') onCloseRef.current();
        }}
      />
      <dialog
        open
        className="ajm-dialog__panel ajm-dialog__panel--popup"
        aria-modal="true"
        aria-label={label ?? 'Job detail'}
        ref={panel}
        tabIndex={-1}
      >
        <div className="ajm-dialog__bar">
          {onOpenFullPage ? (
            <button type="button" className="ajm-button ajm-button--ghost ajm-dialog__fullpage" onClick={onOpenFullPage}>
              <Maximize2 size={14} aria-hidden="true" /> Open full page
            </button>
          ) : null}
          <button type="button" className="ajm-dialog__close" onClick={() => onCloseRef.current()} aria-label="Close">
            <X size={16} aria-hidden="true" />
          </button>
        </div>
        {children}
      </dialog>
    </div>,
    document.body,
  );
}
