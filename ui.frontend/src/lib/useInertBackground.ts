import { useEffect } from 'react';

/**
 * Take the console shell out of the accessibility tree while a modal is open.
 *
 * `aria-modal` says "content outside is inert", but browsers do not act on it: without this the
 * rail, the topbar and the whole table stayed in the AX tree behind an open dialog, so a screen
 * reader could tab into controls the scrim was covering. The dialogs are portalled to `<body>`, so
 * the inert shell never contains the dialog itself.
 *
 * Reference-counted, because a confirm dialog can open on top of the elevation dialog; the shell
 * only becomes interactive again when the last of them closes.
 */
let openModals = 0;

export function useInertBackground(open: boolean): void {
  useEffect(() => {
    if (!open) return undefined;
    openModals += 1;
    const shell = document.querySelector<HTMLElement>('.ajm-shell');
    shell?.setAttribute('inert', '');
    return () => {
      openModals -= 1;
      if (openModals <= 0) {
        openModals = 0;
        document.querySelector<HTMLElement>('.ajm-shell')?.removeAttribute('inert');
      }
    };
  }, [open]);
}
