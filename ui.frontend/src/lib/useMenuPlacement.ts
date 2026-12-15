import { useEffect, type RefObject } from 'react';

/**
 * Keep a `<details>` popover inside the viewport while it is open.
 *
 * <p>The topbar menus and the job dialog's "More actions" panel are anchored to the trigger's right
 * edge (`right: 0`), which is right until the trigger sits near the left of a narrow viewport: at
 * 360 px the Saved views panel rendered at x = -103, with "Save view" reduced to a 5 px sliver.
 * CSS cannot know how much room a panel needs, so this measures once on open and pins the panel with
 * two custom properties; the stylesheet turns `[data-placed='true']` into a fixed, clamped box.</p>
 *
 * <p>Geometry is the one thing this writes inline, and only as custom properties — no rule is
 * duplicated here, and a panel without the attribute keeps its stylesheet anchoring.</p>
 */
export function useMenuPlacement(ref: RefObject<HTMLDetailsElement | null>): void {
  useEffect(() => {
    const details = ref.current;
    if (!details) return undefined;

    const place = () => {
      if (!details.open) {
        details.removeAttribute('data-placed');
        return;
      }
      const panel = details.querySelector<HTMLElement>('.ajm-menu__body');
      const trigger = details.querySelector<HTMLElement>('summary');
      if (!panel || !trigger) return;

      const margin = 8;
      const triggerBox = trigger.getBoundingClientRect();
      const width = Math.min(panel.offsetWidth || 280, window.innerWidth - margin * 2);
      let left = triggerBox.right - width;
      left = Math.max(margin, Math.min(left, window.innerWidth - margin - width));
      const top = Math.min(triggerBox.bottom + 6, window.innerHeight - margin - 24);

      details.style.setProperty('--ajm-menu-left', `${Math.round(left)}px`);
      details.style.setProperty('--ajm-menu-top', `${Math.round(top)}px`);
      details.setAttribute('data-placed', 'true');
    };

    details.addEventListener('toggle', place);
    window.addEventListener('resize', place);
    // Capture, so a scroll inside the table re-anchors the panel too.
    window.addEventListener('scroll', place, true);
    return () => {
      details.removeEventListener('toggle', place);
      window.removeEventListener('resize', place);
      window.removeEventListener('scroll', place, true);
    };
  }, [ref]);
}
