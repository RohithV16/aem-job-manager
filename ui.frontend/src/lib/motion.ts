import { useEffect, useState } from 'react';

/**
 * Motion grammar (F4.1) — one policy, the operating system's.
 *
 * The console does not ask the operator to choose an animation level: an ops console should not
 * spend topbar space on a preference. `prefers-reduced-motion: reduce` turns decorative motion off
 * and everything else runs the full grammar.
 *
 * `lib/motion.ts` resolves the level; `data-motion` on `.ajm-shell` carries it to CSS, which is the
 * single switch the stylesheet reads (`full` or `off`, never anything else). Nothing below the hook
 * touches the DOM, so the resolvers are pure and tested in `src/test/motion.test.ts`.
 */

export type MotionLevel = 'full' | 'off';

export function isMotionLevel(value: unknown): value is MotionLevel {
  return value === 'full' || value === 'off';
}

/** The console has one motion policy: follow the OS. */
export function resolveEffectiveMotion(osReduce: boolean): MotionLevel {
  return osReduce ? 'off' : 'full';
}

export function useOsReducedMotion(): boolean {
  const [reduce, setReduce] = useState(() =>
    typeof window === 'undefined' ? false : Boolean(window.matchMedia?.('(prefers-reduced-motion: reduce)').matches),
  );

  useEffect(() => {
    // matchMedia returns a fresh object per call, so it must be created inside the effect.
    const query = window.matchMedia?.('(prefers-reduced-motion: reduce)');
    if (!query) return;
    const onChange = () => setReduce(query.matches);
    onChange();
    query.addEventListener('change', onChange);
    return () => query.removeEventListener('change', onChange);
  }, []);

  return reduce;
}

/**
 * The shell's motion level. No storage, no URL parameter, no setter: the only input is the OS.
 */
export function useMotionPreference(): { effective: MotionLevel; osReduce: boolean } {
  const osReduce = useOsReducedMotion();
  return { effective: resolveEffectiveMotion(osReduce), osReduce };
}

/* ── runtime helpers (F4.3–F4.8) ──────────────────────────────────────────── */

/**
 * The motion budget (F4.8). No state transition may declare a longer duration;
 * the only exemptions are the three continuous affordance rhythms, which
 * describe an ongoing state rather than a change (`--ajm-t-spin`,
 * `--ajm-t-shimmer`, `--ajm-t-pulse`). `src/test/motion-budget.test.ts` enforces
 * this against `styles.css`, and `assertMotionBudget` is the dev-time twin for
 * any duration computed in JavaScript.
 */
export const MOTION_BUDGET_MS = 240;

export const AFFORDANCE_TOKENS = ['--ajm-t-spin', '--ajm-t-shimmer', '--ajm-t-pulse'] as const;

/** Throw (in dev) when a hand-written duration exceeds the budget. */
export function assertMotionBudget(durationMs: number, name: string, dev = true): void {
  if (!dev) return;
  if (!Number.isFinite(durationMs) || durationMs < 0) {
    throw new Error(`Motion budget: ${name} has an invalid duration (${durationMs} ms).`);
  }
  if (durationMs > MOTION_BUDGET_MS) {
    throw new Error(
      `Motion budget: ${name} declares ${durationMs} ms, above the ${MOTION_BUDGET_MS} ms ceiling. ` +
      'Shorten it, or name it as an affordance rhythm.',
    );
  }
}

export function osPrefersReducedMotion(win: Window | undefined = typeof window === 'undefined' ? undefined : window): boolean {
  return Boolean(win?.matchMedia?.('(prefers-reduced-motion: reduce)').matches);
}

/** The level the shell actually resolved, read from the DOM rather than from a preference store. */
export function resolvedMotionFromDom(root: ParentNode | null | undefined = typeof document === 'undefined' ? undefined : document): MotionLevel | undefined {
  // The root may itself be the shell (a component passing its own element), or an ancestor.
  const self = root as Element | null | undefined;
  const shell = self?.classList?.contains('ajm-shell')
    ? self
    : self?.querySelector?.('.ajm-shell') ?? self?.closest?.('.ajm-shell') ?? null;
  const value = (shell as HTMLElement | SVGElement | null)?.dataset.motion;
  return isMotionLevel(value) ? value : undefined;
}

/**
 * May a component start a *decorative* animation right now?
 *
 * True only when the resolved level is `full` and the OS has not asked for
 * reduced motion. `off` suppresses everything and therefore answers no. A
 * missing shell (unit tests, a not-yet-mounted tree) counts as `full`.
 */
export function canAnimate(root: ParentNode | null | undefined = typeof document === 'undefined' ? undefined : document): boolean {
  if (osPrefersReducedMotion()) return false;
  const level = resolvedMotionFromDom(root);
  return level === undefined || level === 'full';
}

/* ── budget declarations ─────────────────────────────────────────────────── */

/** JS-side durations, so a WAAPI call cannot invent a fourth rhythm. */
export const MOTION_MS = {
  rowEnter: 160,
  rowExit: 160,
  /** Matches `--ajm-t-flash`; the JS timer clears the marker when the CSS tint ends. */
  statePulse: 240,
  toasts: 160,
  /**
   * The toast's way out. Matches `--ajm-t-base` so the component removes the toast exactly when the
   * CSS exit has finished, instead of cutting it mid-fade.
   */
  toastExit: 160,
  /**
   * The one-shot "this value just changed" tint, and the lifetime of every `data-changed` /
   * `data-fresh` marker. Matches `--ajm-t-flash`, which is what the CSS animates.
   */
  flash: 240,
} as const;

assertMotionBudget(MOTION_MS.rowEnter, 'row enter');
assertMotionBudget(MOTION_MS.rowExit, 'row exit');
assertMotionBudget(MOTION_MS.toasts, 'toast enter');
assertMotionBudget(MOTION_MS.toastExit, 'toast exit');
assertMotionBudget(MOTION_MS.flash, 'changed flash');

/**
 * The one-shot state pulse is an affordance rhythm, not a transition: it is a
 * one-time tint that has to be readable while the operator is looking at fifty
 * rows, so it is named here instead of being asserted against the ceiling.
 */
export const STATE_PULSE_MS = MOTION_MS.statePulse;
