import { useEffect, type RefObject } from 'react';

const DISCLOSURE_SELECTOR = [
  'details.ajm-tablesettings[open]',
  'details.ajm-menu[open]',
  'details.ajm-jobdetail__more[open]',
].join(', ');

/** Close every open console disclosure except `except`; a new menu replaces the old one. */
export function closeOpenDisclosures(except?: Element | null): void {
  if (typeof document === 'undefined') return;
  document.querySelectorAll<HTMLDetailsElement>(DISCLOSURE_SELECTOR).forEach((details) => {
    if (details !== except) details.open = false;
  });
}

/**
 * Dismiss a `<details>` menu the way a popover is expected to behave: a click anywhere outside it
 * closes it, and Escape closes it and returns focus to its summary.
 *
 * A native `<details>` only closes from its own summary, so a menu left open while the operator
 * clicks the table behind it reads as a stuck popover. Escape stays on the element rather than on
 * the document: a dialog opened from inside the menu owns Escape while it is up.
 */
export function useDismissDetails(ref: RefObject<HTMLDetailsElement | null>): void {
  useEffect(() => {
    const node = ref.current;
    if (!node) return undefined;

    const onPointer = (event: MouseEvent) => {
      if (node.open && !node.contains(event.target as Node)) node.open = false;
    };
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && node.open) {
        event.stopPropagation();
        node.open = false;
        node.querySelector('summary')?.focus();
      }
    };

    const onToggle = () => {
      if (node.open) closeOpenDisclosures(node);
    };

    document.addEventListener('mousedown', onPointer);
    node.addEventListener('keydown', onKey);
    node.addEventListener('toggle', onToggle);
    return () => {
      document.removeEventListener('mousedown', onPointer);
      node.removeEventListener('keydown', onKey);
      node.removeEventListener('toggle', onToggle);
    };
  }, [ref]);
}
