/**
 * F6.3/F6.4 presentation rules.
 *
 * The important one is `healthTone`: PASS is the only tone that resolves to `ok`. A check that
 * could not decide (UNKNOWN) and an SLO with nothing to measure (NO_DATA) are shown as neutral
 * grey, never green. That mirrors the server, which maps UNKNOWN to WARN for the platform and never
 * reports NO_DATA as a passing SLO.
 */
export type HealthTone = 'ok' | 'warn' | 'bad' | 'unknown';

export function healthTone(status: string | null | undefined): HealthTone {
  switch ((status ?? '').toUpperCase()) {
    case 'PASS':
    case 'OK':
      return 'ok';
    case 'WARN':
    case 'BREACH':
      return 'warn';
    case 'FAIL':
    case 'CRITICAL':
      return 'bad';
    default:
      return 'unknown';
  }
}

/** The label an SLO state gets in the board. NO_DATA says what it is, it does not say "OK". */
export function sloLabel(state: string | null | undefined): string {
  switch ((state ?? '').toUpperCase()) {
    case 'PASS':
      return 'within SLO';
    case 'BREACH':
      return 'over SLO';
    case 'NO_DATA':
      return 'no data';
    case 'UNKNOWN':
      return 'unknown';
    default:
      return 'no data';
  }
}

/** Durations are only rendered when a value exists; `—` is honest about "unknown". */
export function formatDuration(ms: number | null | undefined): string {
  if (ms === null || ms === undefined || Number.isNaN(ms)) return '—';
  if (ms < 1_000) return `${Math.round(ms)} ms`;
  if (ms < 60_000) return `${Math.round(ms / 1_000)} s`;
  if (ms < 3_600_000) return `${Math.round(ms / 60_000)} min`;
  return `${(ms / 3_600_000).toFixed(1)} h`;
}

export function formatRate(perMinute: number | null | undefined): string {
  if (perMinute === null || perMinute === undefined || Number.isNaN(perMinute)) return '—';
  return `${perMinute.toFixed(perMinute >= 10 ? 0 : 1)}/min`;
}

/**
 * Step-0(c): a clamped drain ETA must not round-trip as an ordinary duration. The server reports
 * {@code drainEtaCapped} when it hit the 30-day ceiling; render the marker ("> 30 d") rather than
 * pretending the queue will finish in exactly 30 days.
 */
export function formatDrainEta(seconds: number | null | undefined, capped?: boolean): string {
  if (seconds === null || seconds === undefined || Number.isNaN(seconds)) return '—';
  if (capped) {
    const days = Math.round(seconds / 86_400);
    return `> ${days} d`;
  }
  return formatDuration(seconds * 1_000);
}

/** 0.42 -> "42%" */
export function formatRatio(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  return `${Math.round(value * 100)}%`;
}
