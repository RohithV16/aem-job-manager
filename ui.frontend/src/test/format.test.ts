import { describe, expect, it } from 'vitest';
import type { Job } from '../api/types';
import { formatDuration, jobDuration, localDateTimeInput, shortId, stateLabel, stateRank } from '../lib/format';

describe('format helpers', () => {
  it('formats durations at each magnitude', () => {
    expect(formatDuration(420)).toBe('420 ms');
    expect(formatDuration(828)).toBe('828 ms');
    expect(formatDuration(1_500)).toBe('1.5 s');
    expect(formatDuration(13_800)).toBe('13.8 s');
    expect(formatDuration(65_000)).toBe('1m 5s');
    expect(formatDuration(828_000)).toBe('13m 48s');
    expect(formatDuration(3_930_000)).toBe('1h 05m');
    // Under an hour reading, the minutes are padded so a column of durations lines up.
    expect(formatDuration(7_440_000)).toBe('2h 04m');
    expect(formatDuration(undefined)).toBe('—');
    expect(formatDuration(Number.NaN)).toBe('—');
  });

  it('prefers the numeric duration over the server’s own string (F7)', () => {
    const base = { id: 'job-1' } as Job;
    // `durationMs` is what sorts and what scans; the raw `"828 s"` stays for the tooltip.
    expect(jobDuration({ ...base, durationMs: 828_000, duration: '828 s' })).toBe('13m 48s');
    expect(jobDuration({ ...base, durationMs: 0, duration: '828 s' })).toBe('0 ms');
    // An older server sends only its own rendering: print it rather than a dash.
    expect(jobDuration({ ...base, duration: '1.2 s' })).toBe('1.2 s');
    expect(jobDuration({ ...base, duration: '  ' })).toBeNull();
    expect(jobDuration(base)).toBeNull();
  });

  it('shortens only long ids', () => {
    expect(shortId('short')).toBe('short');
    expect(shortId('job-12345678-abcdefgh-9999')).toContain('…');
  });

  it('orders states for the default sort', () => {
    expect(stateRank('ACTIVE')).toBeLessThan(stateRank('QUEUED'));
    expect(stateRank('FAILED')).toBeLessThan(stateRank('SUCCEEDED'));
    expect(stateLabel('SUCCEEDED')).toBe('Succeeded');
  });

  it('formats a datetime-local minimum from local date parts, not UTC', () => {
    // Constructed in local time so the expectation is identical in every timezone; with
    // toISOString() an IST operator got a minimum 5.5 hours in the past.
    expect(localDateTimeInput(new Date(2026, 11, 12, 9, 5))).toBe('2026-12-12T09:05');
    expect(localDateTimeInput(new Date(2026, 0, 2, 23, 59))).toBe('2026-01-02T23:59');
    expect(localDateTimeInput(Number.NaN)).toBe('');
  });
});