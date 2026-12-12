import type { JobState } from '../api/types';

const dateTime = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'medium',
});

const timeOnly = new Intl.DateTimeFormat(undefined, {
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
});

export function formatDate(value?: string | number | null): string {
  if (value === undefined || value === null) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  return dateTime.format(date);
}

export function formatTime(value?: string | number): string {
  if (value === undefined || value === null) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  return timeOnly.format(date);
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
  return dateTime.format(date);
}

export function formatDuration(milliseconds?: number): string {
  if (milliseconds === undefined || milliseconds === null || Number.isNaN(milliseconds)) return '—';
  if (milliseconds < 1000) return `${milliseconds} ms`;
  if (milliseconds < 60_000) return `${(milliseconds / 1000).toFixed(1)} s`;
  const minutes = Math.floor(milliseconds / 60_000);
  const seconds = Math.floor((milliseconds % 60_000) / 1000);
  if (minutes < 60) return `${minutes}m ${seconds}s`;
  const hours = Math.floor(minutes / 60);
  return `${hours}h ${minutes % 60}m`;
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
