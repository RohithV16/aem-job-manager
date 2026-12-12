import { describe, expect, it } from 'vitest';
import { formatDrainEta, formatDuration, formatRate, formatRatio, healthTone, sloLabel } from '../lib/observability';

describe('observability presentation (F6.3/F6.4)', () => {
  it('only PASS is green: unknown and no-data are neutral', () => {
    expect(healthTone('PASS')).toBe('ok');
    expect(healthTone('WARN')).toBe('warn');
    expect(healthTone('FAIL')).toBe('bad');
    expect(healthTone('UNKNOWN')).toBe('unknown');
    expect(healthTone(undefined)).toBe('unknown');
  });

  it('an empty queue never reads as a passing SLO', () => {
    expect(sloLabel('NO_DATA')).toBe('no data');
    expect(sloLabel('NO_DATA')).not.toBe('within SLO');
    expect(sloLabel('BREACH')).toBe('over SLO');
    expect(sloLabel('PASS')).toBe('within SLO');
  });

  it('formats missing measurements as an em dash, not as zero', () => {
    expect(formatDuration(null)).toBe('—');
    expect(formatDuration(undefined)).toBe('—');
    expect(formatDuration(450)).toBe('450 ms');
    expect(formatDuration(45_000)).toBe('45 s');
    expect(formatDuration(12 * 60_000)).toBe('12 min');
    expect(formatRate(null)).toBe('—');
    expect(formatRate(60)).toBe('60/min');
    expect(formatRatio(0.427)).toBe('43%');
  });

  // Step-0(c): the server clamps drainEtaSeconds at 30 d and sets drainEtaCapped. The panel used to
  // render the clamp as an ordinary "720.0 h", which read as a real prediction.
  it('renders a capped drain ETA with the > 30 d marker', () => {
    expect(formatDrainEta(30 * 24 * 3600, true)).toBe('> 30 d');
    expect(formatDrainEta(30 * 24 * 3600, false)).toBe('720.0 h');
    expect(formatDrainEta(null, true)).toBe('—');
    expect(formatDrainEta(3_600, false)).toBe('1.0 h');
  });
});
