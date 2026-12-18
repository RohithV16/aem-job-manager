import type { Job, JobState } from '../api/types';
import { getTimezonePreference, onTimezoneChange } from './timezone';

/**
 * Formatters are built per preference (local vs UTC, #5) and rebuilt when the preference flips:
 * `Intl.DateTimeFormat` captures its zone at construction, so a module singleton could never
 * honour the toggle. Display only — relative times and durations are zone-free by construction.
 */
interface ZoneFormatters {
  pref: 'local' | 'utc';
  dateTime: Intl.DateTimeFormat;
  timeOnly: Intl.DateTimeFormat;
}

let cached: ZoneFormatters | null = null;
let cachedZoned: { pref: 'local' | 'utc'; format: Intl.DateTimeFormat } | null = null;

function formatters(): ZoneFormatters {
  const pref = getTimezonePreference();
  if (cached && cached.pref === pref) return cached;
  // No `timeZone` key at all for local: some ICU builds reject an explicitly-undefined zone
  // when combined with other options (observed under vitest/jsdom).
  const zone = pref === 'utc' ? { timeZone: 'UTC' } : {};
  cached = {
    pref,
    dateTime: new Intl.DateTimeFormat(undefined, {
      dateStyle: 'medium',
      timeStyle: 'medium',
      ...zone,
    }),
    timeOnly: new Intl.DateTimeFormat(undefined, {
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      ...zone,
    }),
  };
  return cached;
}

function zonedFormatter(): Intl.DateTimeFormat {
  const pref = getTimezonePreference();
  if (cachedZoned && cachedZoned.pref === pref) return cachedZoned.format;
  const zone = pref === 'utc' ? { timeZone: 'UTC' } : {};
  // Explicit parts, not dateStyle/timeStyle: Intl rejects timeZoneName when a style shortcut
  // is present ("Invalid option : option").
  const format = new Intl.DateTimeFormat(undefined, {
    year: 'numeric',
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    timeZoneName: 'short',
    ...zone,
  });
  cachedZoned = { pref, format };
  return format;
}

// A flip in another tab (storage event -> App writes the preference) rebuilds on next read:
// getTimezonePreference() already changed underneath, and the pref check above catches it.
onTimezoneChange(() => {
  cached = null;
  cachedZoned = null;
});

/** Absolute stamp with the zone named — for tooltips, so a screenshot says which zone it was in. */
export function formatDateZoned(value?: string | number | null): string {
  if (value === undefined || value === null) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  return zonedFormatter().format(date);
}

export function formatDate(value?: string | number | null): string {
  if (value === undefined || value === null) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  return formatters().dateTime.format(date);
}

export function formatTime(value?: string | number): string {
  if (value === undefined || value === null) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  return formatters().timeOnly.format(date);
}

/**
 * The value a `datetime-local` input expects (`YYYY-MM-DDTHH:mm`), built from **local** date parts.
 * `toISOString()` is UTC and the input reads its value as local time, so an IST operator saw a
 * minimum 5.5 hours in the past.
 */
export function localDateTimeInput(value: number | Date): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  const pad = (part: number) => String(part).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
    + `T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function relativeTime(value?: string | number): string {
  if (value === undefined || value === null) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  const diff = date.getTime() - Date.now();
  const abs = Math.abs(diff);
  const formatter = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' });
  if (abs < 60_000) return formatter.format(Math.round(diff / 1000), 'second');
  if (abs < 3_600_000) return formatter.format(Math.round(diff / 60_000), 'minute');
  if (abs < 86_400_000) return formatter.format(Math.round(diff / 3_600_000), 'hour');
  if (abs < 2_592_000_000) return formatter.format(Math.round(diff / 86_400_000), 'day');
  return formatters().dateTime.format(date);
}

/**
 * A compact duration: `828 ms`, `13.8 s`, `13m 48s`, `2h 04m`.
 *
 * Kept short enough for a table cell, and consistent in width at each magnitude — the minutes are
 * zero-padded under an hour reading, so a column of durations compares by eye instead of by
 * character count. The caller keeps the server's exact string for the tooltip (F7).
 */
export function formatDuration(milliseconds?: number): string {
  if (milliseconds === undefined || milliseconds === null || Number.isNaN(milliseconds)) return '—';
  if (milliseconds < 1000) return `${milliseconds} ms`;
  if (milliseconds < 60_000) return `${(milliseconds / 1000).toFixed(1)} s`;
  const minutes = Math.floor(milliseconds / 60_000);
  const seconds = Math.floor((milliseconds % 60_000) / 1000);
  if (minutes < 60) return `${minutes}m ${seconds}s`;
  const hours = Math.floor(minutes / 60);
  return `${hours}h ${String(minutes % 60).padStart(2, '0')}m`;
}

/**
 * F7: the duration a table cell should print, or `null` when nothing was reported.
 *
 * The server sends two things: `durationMs`, the number it sorts by, and `duration`, its own
 * rendering (`"828 s"`) — a unit glued to a number, which neither scans nor compares in a column.
 * The numeric field wins; the server's string is only the fallback for a payload that carries no
 * milliseconds, because a fallback that prints *something* beats a dash.
 */
export function jobDuration(job: Pick<Job, 'durationMs' | 'duration'>): string | null {
  if (Number.isFinite(job.durationMs)) return formatDuration(job.durationMs);
  return job.duration?.trim() || null;
}

export function shortId(id: string): string {
  if (!id) return '—';
  return id.length <= 18 ? id : `${id.slice(0, 8)}…${id.slice(-6)}`;
}

export function stateLabel(state: JobState | string): string {
  switch (state) {
    case 'ACTIVE':
      return 'Active';
    case 'QUEUED':
      return 'Queued';
    case 'SUCCEEDED':
      return 'Succeeded';
    case 'FAILED':
      return 'Failed';
    case 'STOPPED':
      return 'Stopped';
    case 'GIVEN_UP':
      return 'Given up';
    case 'DROPPED':
      return 'Dropped';
    case 'ERROR':
      return 'Error';
    case 'UNKNOWN':
      return 'Unknown';
    default:
      return state;
  }
}

export function stateRank(state: JobState | string): number {
  switch (state) {
    case 'ACTIVE':
      return 0;
    case 'QUEUED':
      return 1;
    case 'FAILED':
      return 2;
    case 'STOPPED':
      return 3;
    default:
      return 4;
  }
}

export function clamp(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, value));
}

export function classNames(...values: Array<string | false | null | undefined>): string {
  return values.filter(Boolean).join(' ');
}

export function plural(count: number, singular: string, pluralForm = `${singular}s`): string {
  return count === 1 ? singular : pluralForm;
}

/** One clock per poll (M7): derived values must not get a fresh `Date.now()` on every render. */
export const CLOCK_BUCKET_MS = 30_000;

/**
 * A `now` that only moves when the server's response does, bucketed so a re-render at 12:00:01
 * and one at 12:00:02 inside the same response cannot invalidate every memo. Falls back to
 * `fallback` when the payload carries no usable `generatedAt`.
 */
export function bucketNow(iso: string | undefined, bucketMs = CLOCK_BUCKET_MS, fallback?: number): number {
  const parsed = iso ? Date.parse(iso) : Number.NaN;
  const base = Number.isFinite(parsed) ? parsed : (fallback ?? Date.now());
  return Math.floor(base / bucketMs) * bucketMs;
}
