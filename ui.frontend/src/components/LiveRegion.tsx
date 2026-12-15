import { useCallback, useRef, useState } from 'react';
import { createPortal } from 'react-dom';

/**
 * One polite region and one assertive region, mounted once for the whole shell
 * (F3.7). Every message goes through these two nodes rather than through a
 * fresh element per event: assistive technology only reliably announces text
 * that changes inside a live region it already watches.
 *
 * Identical consecutive messages are made distinct with a zero-width space, so
 * "2 jobs failed" said twice in a row is not swallowed the second time.
 */
export function useLiveRegion(): {
  polite: string;
  assertive: string;
  announce: (message: string) => void;
  assert: (message: string) => void;
} {
  const [polite, setPolite] = useState('');
  const [assertive, setAssertive] = useState('');
  const politeFlip = useRef(false);
  const assertiveFlip = useRef(false);

  const announce = useCallback((message: string) => {
    if (!message) {
      setPolite('');
      return;
    }
    politeFlip.current = !politeFlip.current;
    setPolite(politeFlip.current ? `${message}\u200b` : message);
  }, []);

  const assert = useCallback((message: string) => {
    if (!message) {
      setAssertive('');
      return;
    }
    assertiveFlip.current = !assertiveFlip.current;
    setAssertive(assertiveFlip.current ? `${message}\u200b` : message);
  }, []);

  return { polite, assertive, announce, assert };
}

export function LiveRegions({ polite, assertive }: { polite: string; assertive: string }) {
  const regions = (
    <>
      <div className="ajm-sr-only" role="status" aria-live="polite" aria-atomic="true" data-live="polite">
        {polite}
      </div>
      <div className="ajm-sr-only" role="alert" aria-live="assertive" aria-atomic="true" data-live="assertive">
        {assertive}
      </div>
    </>
  );
  // Portalled to <body>: `useInertBackground` marks `.ajm-shell` inert while a dialog is open,
  // and a live region inside it would stop announcing the dialog's own status messages.
  return typeof document === 'undefined' ? regions : createPortal(
    <div className="ajm-portal ajm-portal--bare">{regions}</div>,
    document.body,
  );
}
