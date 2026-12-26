import * as fc from 'fast-check';
import { describe, expect, it } from 'vitest';
import type { StateFilter } from '../api/types';
import { toggleState } from '../lib/filters';
import { bucketNow, clamp, formatDuration, plural, shortId } from '../lib/format';

/**
 * Property-based checks for the console's pure helpers. They complement the example-based
 * Vitest suites by exercising edge-case inputs (huge numbers, arbitrary strings, duplicate-free
 * state selections) while keeping the assertions fast and deterministic.
 */
describe('property-based helpers', () => {
  it('clamp stays inside the interval and is idempotent', () => {
    fc.assert(
      fc.property(fc.integer(), fc.integer(), fc.integer(), (value, left, right) => {
        const min = Math.min(left, right);
        const max = Math.max(left, right);
        const clamped = clamp(value, min, max);
        expect(clamped).toBeGreaterThanOrEqual(min);
        expect(clamped).toBeLessThanOrEqual(max);
        expect(clamp(clamped, min, max)).toBe(clamped);
      }),
    );
  });

  it('shortId preserves short ids and bounds long ids with both ends intact', () => {
    fc.assert(
      fc.property(fc.string({ maxLength: 18 }), (id) => {
        expect(shortId(id)).toBe(id || '—');
      }),
    );
    fc.assert(
      fc.property(fc.string({ minLength: 19, maxLength: 120 }), (id) => {
        const shortened = shortId(id);
        expect(shortened).toBe(`${id.slice(0, 8)}…${id.slice(-6)}`);
      }),
    );
  });

  it('toggleState is involutive and flips exactly one membership', () => {
    const states = [
      'ACTIVE',
      'QUEUED',
      'FAILED',
      'STOPPED',
      'SUCCEEDED',
    ] as const satisfies readonly StateFilter[];

    fc.assert(
      fc.property(
        fc.uniqueArray(fc.constantFrom(...states), { maxLength: states.length }),
        fc.constantFrom(...states),
        (selection, state) => {
          const next = toggleState(selection, state);
          expect(next.includes(state)).toBe(!selection.includes(state));
          const restored = toggleState(next, state);
          expect([...restored].sort()).toEqual([...selection].sort());
        },
      ),
    );
  });

  it('formatDuration matches the expected unit for each magnitude', () => {
    fc.assert(
      fc.property(fc.integer({ min: 0, max: 999 }), (milliseconds) => {
        expect(formatDuration(milliseconds)).toBe(`${milliseconds} ms`);
      }),
    );
    fc.assert(
      fc.property(fc.integer({ min: 1_000, max: 59_999 }), (milliseconds) => {
        expect(formatDuration(milliseconds)).toMatch(/^\d+\.\d s$/);
      }),
    );
    fc.assert(
      fc.property(fc.integer({ min: 60_000, max: 3_599_999 }), (milliseconds) => {
        expect(formatDuration(milliseconds)).toMatch(/^\d+m \d{1,2}s$/);
      }),
    );
    fc.assert(
      fc.property(fc.integer({ min: 3_600_000, max: 360_000_000 }), (milliseconds) => {
        expect(formatDuration(milliseconds)).toMatch(/^\d+h \d{2}m$/);
      }),
    );
  });

  it('bucketNow floors a timestamp to a complete bucket', () => {
    fc.assert(
      fc.property(
        fc.integer({
          min: Date.parse('2020-01-01T00:00:00Z'),
          max: Date.parse('2030-01-01T00:00:00Z'),
        }),
        fc.integer({ min: 1_000, max: 60_000 }),
        (base, bucket) => {
          const bucketed = bucketNow(new Date(base).toISOString(), bucket);
          expect(bucketed).toBeLessThanOrEqual(base);
          expect(base - bucketed).toBeLessThan(bucket);
          expect(bucketed % bucket).toBe(0);
        },
      ),
    );
  });

  it('plural selects the singular form only for one', () => {
    fc.assert(
      fc.property(fc.integer({ min: -1_000, max: 1_000 }), (count) => {
        expect(plural(count, 'job')).toBe(count === 1 ? 'job' : 'jobs');
        expect(plural(count, 'entry', 'entries')).toBe(count === 1 ? 'entry' : 'entries');
      }),
    );
  });
});
