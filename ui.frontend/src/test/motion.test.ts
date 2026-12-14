import { describe, expect, it } from 'vitest';
import { MOTION_MS, isMotionLevel, resolveEffectiveMotion } from '../lib/motion';

/**
 * The console has exactly one motion policy: the operating-system query.
 *
 * There is no stored preference, no URL parameter and no topbar control, so the only thing to pin
 * down is the mapping — and the fact that "subtle" is no longer part of the vocabulary.
 */
describe('motion policy (OS only)', () => {
  it('runs the full grammar when the OS has no preference', () => {
    expect(resolveEffectiveMotion(false)).toBe('full');
  });

  it('turns motion off when the OS asks for reduced motion', () => {
    expect(resolveEffectiveMotion(true)).toBe('off');
  });

  it('has exactly two levels — the three-way preference is gone', () => {
    expect(isMotionLevel('full')).toBe(true);
    expect(isMotionLevel('off')).toBe(true);
    expect(isMotionLevel('subtle')).toBe(false);
    expect(isMotionLevel('')).toBe(false);
    expect(isMotionLevel(undefined)).toBe(false);
  });
});

/**
 * The JS-side vocabulary is closed for the same reason the CSS one is: a component that needs to
 * wait for a decoration reads a named rhythm here, it does not invent a number. The behaviour hooks
 * (`data-changed`, `data-fresh`, the toast exit) all wait on entries in this table.
 */
describe('the JS timing table', () => {
  it('names every rhythm a component may wait for, and nothing past the ceiling', () => {
    expect(Object.keys(MOTION_MS).sort()).toEqual([
      'flash', 'rowEnter', 'rowExit', 'statePulse', 'toastExit', 'toasts',
    ]);
    Object.values(MOTION_MS).forEach((ms) => expect(ms).toBeGreaterThan(0));
  });
});
