import { describe, expect, it } from 'vitest';
import { formatDuration, shortId, stateLabel, stateRank } from '../lib/format';

describe('format helpers', () => {
  it('formats durations at each magnitude', () => {
    expect(formatDuration(420)).toBe('420 ms');
    expect(formatDuration(1_500)).toBe('1.5 s');
    expect(formatDuration(65_000)).toBe('1m 5s');
    expect(formatDuration(3_930_000)).toBe('1h 5m');
    expect(formatDuration(undefined)).toBe('—');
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
});
