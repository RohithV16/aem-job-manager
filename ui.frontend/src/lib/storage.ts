/**
 * Namespaced, failure-tolerant `localStorage` for console state.
 *
 * Two rules, both learned from what browsers actually do:
 *
 * 1. **Never throw.** Safari private mode, a full disk and a hand-edited value all throw from
 *    `localStorage`, and none of them is a reason for the console to stop loading. Every read
 *    returns `null` and every write is best-effort.
 * 2. **Version the envelope.** A stored value outlives several releases of this app, so it is
 *    written as `{ v, value }`. A value from an unknown version is ignored rather than half-read:
 *    starting from defaults is always safe, interpreting a stale shape is not.
 */

export const STORAGE_PREFIX = 'aem.jobmanager.';

/** The filter dimensions (`Filters`), stored as one object. */
export const FILTERS_KEY = `${STORAGE_PREFIX}filters`;

/** The selected triage view id, or absent for none. */
export const VIEW_KEY = `${STORAGE_PREFIX}view`;

/** The tab the operator was last on (`jobs`, `audit`, `about`, `admin`). */
export const TAB_KEY = `${STORAGE_PREFIX}tab`;

/** One-time marker for the default sort moving from newest-first to status order. */
export const SORT_DEFAULT_KEY = `${STORAGE_PREFIX}sort-default`;

export const STORAGE_VERSION = 1;

interface Envelope<T> {
  v: number;
  value: T;
}

export function readStored<T>(key: string): T | null {
  try {
    const raw = window.localStorage.getItem(key);
    if (!raw) {
      return null;
    }
    const parsed = JSON.parse(raw) as Envelope<T> | null;
    if (!parsed || typeof parsed !== 'object' || parsed.v !== STORAGE_VERSION) {
      return null;
    }
    return parsed.value ?? null;
  } catch {
    // Disabled storage or unreadable JSON: behave as if nothing was stored.
    return null;
  }
}

export function writeStored<T>(key: string, value: T): void {
  try {
    window.localStorage.setItem(key, JSON.stringify({ v: STORAGE_VERSION, value } satisfies Envelope<T>));
  } catch {
    // A preference that cannot be persisted must not break the console.
  }
}

export function removeStored(key: string): void {
  try {
    window.localStorage.removeItem(key);
  } catch {
    // Same reasoning as writeStored.
  }
}

/**
 * Bare-value accessors for preferences that have no shape to version (theme, refresh cadence).
 * Still guarded: Safari private mode, a full disk and disabled storage throw from localStorage.
 */
export function readRaw(key: string): string | null {
  try {
    return window.localStorage.getItem(key);
  } catch {
    return null;
  }
}

export function writeRaw(key: string, value: string): void {
  try {
    window.localStorage.setItem(key, value);
  } catch {
    // A preference that cannot be persisted must not break the console.
  }
}
