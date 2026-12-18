import { readStored, writeStored } from './storage';

/**
 * Display time-zone preference (#5): 'local' (the browser zone, the historical behaviour) or
 * 'utc' (the zone server logs and tickets are usually written in). Display only — filter and
 * schedule inputs keep their local interpretation, so no query semantics change with this pref.
 */
export type TimeZonePref = 'local' | 'utc';

export const TIMEZONE_KEY = 'aem.jobmanager.timezone';

let current: TimeZonePref = 'local';
const listeners = new Set<(pref: TimeZonePref) => void>();

export function readTimezonePreference(): TimeZonePref {
  const stored = readStored<unknown>(TIMEZONE_KEY);
  return stored === 'utc' ? 'utc' : 'local';
}

export function getTimezonePreference(): TimeZonePref {
  return current;
}

/** Set the session preference and persist it. Formatters and listeners hear about the change. */
export function writeTimezonePreference(pref: TimeZonePref): void {
  current = pref;
  writeStored(TIMEZONE_KEY, pref);
  listeners.forEach((listener) => listener(pref));
}

/** Called once at startup (App) so the module state matches storage before first render. */
export function initTimezonePreference(): TimeZonePref {
  current = readTimezonePreference();
  return current;
}

export function onTimezoneChange(listener: (pref: TimeZonePref) => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}
