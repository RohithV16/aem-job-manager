import { useCallback, useEffect, useRef, useState } from 'react';
import { MOTION_KEY, writeStored } from './storage';

/**
 * Motion grammar (F4.1).
 *
 * A user picks one of three levels; the OS preference caps whatever they pick.
 * Nothing here talks to the DOM except localStorage, the URL and matchMedia, so
 * the resolvers below are pure and tested in `src/test/motion.test.ts`.
 *
 * Resolved precedence (highest first):
 *   1. `?motion=` in the URL — a link can carry the choice
 *   2. the instance-scoped localStorage entry `ajm.<instanceId>.motion`
 *   3. `full`
 * …then the effective level is clamped by `prefers-reduced-motion: reduce`
 * to at most `subtle`.
 */

export type MotionLevel = 'full' | 'subtle' | 'off';

export const MOTION_LEVELS: readonly MotionLevel[] = ['full', 'subtle', 'off'];
export const DEFAULT_MOTION: MotionLevel = 'full';
export const MOTION_PARAM = 'motion';

/** Where the requested level came from. */
export type MotionSource = 'url' | 'stored' | 'default' | 'user';

export interface RequestedMotion {
  level: MotionLevel;
  source: MotionSource;
}

export function isMotionLevel(value: unknown): value is MotionLevel {
  return value === 'full' || value === 'subtle' || value === 'off';
}

/** Instance-scoped, so two dashboards on the same origin do not share a setting. */
export function motionStorageKey(instanceId: string | undefined): string {
  const id = instanceId?.trim() || 'unknown';
  return `ajm.${id}.motion`;
}

export function readMotionParam(search: string = window.location.search): MotionLevel | undefined {
  const value = new URLSearchParams(search).get(MOTION_PARAM);
  return isMotionLevel(value) ? value : undefined;
}

export function readStoredMotion(instanceId: string | undefined): MotionLevel | undefined {
  const global = readGlobalMotion();
  if (global) {
    return global;
  }
  try {
    const value = window.localStorage.getItem(motionStorageKey(instanceId));
    return isMotionLevel(value) ? value : undefined;
  } catch {
    // Private mode / disabled storage: fall through to the default.
    return undefined;
  }
}

/** The instance-independent preference, which is what a fresh session reads first. */
export function readGlobalMotion(): MotionLevel | undefined {
  try {
    const raw = window.localStorage.getItem(MOTION_KEY);
    if (!raw) {
      return undefined;
    }
    const parsed = JSON.parse(raw) as { v?: number; value?: unknown } | null;
    if (!parsed || parsed.v !== 1 || !isMotionLevel(parsed.value)) {
      return undefined;
    }
    return parsed.value;
  } catch {
    return undefined;
  }
}

/** Persists the choice for this browser. The address bar is not touched: it carries the open job. */
export function writeGlobalMotion(level: MotionLevel): void {
  writeStored(MOTION_KEY, level);
}

export function writeStoredMotion(instanceId: string | undefined, level: MotionLevel): void {
  try {
    window.localStorage.setItem(motionStorageKey(instanceId), level);
  } catch {
    // A preference that cannot be persisted is not worth breaking the console over.
  }
}

/** Store the choice in the URL too, so the address bar is a shareable link. */
export function writeMotionParam(level: MotionLevel): void {
  const params = new URLSearchParams(window.location.search);
  if (level === DEFAULT_MOTION) params.delete(MOTION_PARAM);
  else params.set(MOTION_PARAM, level);
  const query = params.toString();
  const url = `${window.location.pathname}${query ? `?${query}` : ''}${window.location.hash}`;
  window.history.replaceState(null, '', url);
}

/** URL beats storage beats the default. Pure: pass the raw values in. */
export function resolveRequestedMotion(
  urlValue: string | null | undefined,
  storedValue: string | null | undefined,
): RequestedMotion {
  if (isMotionLevel(urlValue)) return { level: urlValue, source: 'url' };
  if (isMotionLevel(storedValue)) return { level: storedValue, source: 'stored' };
  return { level: DEFAULT_MOTION, source: 'default' };
}

/**
 * The OS wins over the user: reduced motion caps every level at `subtle`.
 * `off` is below `subtle`, so it stays `off` (and still gets the loading pulse).
 */
export function resolveEffectiveMotion(requested: MotionLevel, osReduce: boolean): MotionLevel {
  if (!osReduce) return requested;
  return requested === 'off' ? 'off' : 'subtle';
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

/** The level the shell actually resolved, read from the DOM rather than storage. */
export function resolvedMotionFromDom(root: ParentNode | null | undefined = typeof document === 'undefined' ? undefined : document): MotionLevel | undefined {
  // The root may itself be the shell (a component passing its own element), or an ancestor.
  const self = root as Element | null | undefined;
  const shell = self?.classList?.contains('ajm-shell')
    ? self
    : self?.querySelector?.('.ajm-shell') ?? self?.closest?.('.ajm-shell') ?? null;
  const value = shell?.getAttribute('data-motion');
  return isMotionLevel(value) ? value : undefined;
}

/**
 * May a component start a *decorative* animation right now?
 *
 * True only when the resolved level is `full` and the OS has not asked for
 * reduced motion. `subtle` suppresses entrance/exit motion by definition, and
 * `off` suppresses everything; both therefore answer no. A missing shell (unit
 * tests, a not-yet-mounted tree) counts as `full`.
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
  statePulse: 900,
  toasts: 160,
} as const;

assertMotionBudget(MOTION_MS.rowEnter, 'row enter');
assertMotionBudget(MOTION_MS.rowExit, 'row exit');
assertMotionBudget(MOTION_MS.toasts, 'toast enter');

/**
 * The one-shot state pulse is an affordance rhythm, not a transition: it is a
 * one-time tint that has to be readable while the operator is looking at fifty
 * rows, so it is named here instead of being asserted against the ceiling.
 */
export const STATE_PULSE_MS = MOTION_MS.statePulse;

export interface MotionPreference {
  /** What the user asked for (what the control shows pressed). */
  requested: MotionLevel;
  /** What is actually applied to `.ajm-shell[data-motion]`. */
  effective: MotionLevel;
  /** True when the OS cap changed the outcome. */
  osOverride: boolean;
  source: MotionSource;
  set: (level: MotionLevel) => void;
}

/**
 * Reads the preference once, then adopts the stored value when meta (and with it
 * the instance id) arrives. `set()` persists and takes effect immediately.
 */
export function useMotionPreference(instanceId: string | undefined): MotionPreference {
  const osReduce = useOsReducedMotion();
  const [requested, setRequested] = useState<MotionLevel>(
    () => resolveRequestedMotion(undefined, readGlobalMotion()).level);
  const [source, setSource] = useState<MotionSource>(
    () => (readGlobalMotion() ? 'stored' : 'default'));
  const instance = useRef(instanceId);

  useEffect(() => {
    instance.current = instanceId;
    if (!instanceId) return;
    if (source !== 'default') return;
    const stored = readStoredMotion(instanceId);
    if (stored && stored !== requested) {
      setRequested(stored);
      setSource('stored');
    }
  }, [instanceId, requested, source]);

  const set = useCallback((level: MotionLevel) => {
    setRequested(level);
    setSource('user');
    // Persisted, not put in the address bar: the URL carries the open job only.
    writeGlobalMotion(level);
    if (instance.current) writeStoredMotion(instance.current, level);
  }, []);

  const effective = resolveEffectiveMotion(requested, osReduce);

  return { requested, effective, osOverride: effective !== requested, source, set };
}
