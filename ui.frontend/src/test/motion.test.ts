import { beforeEach, describe, expect, it } from 'vitest';
import {
  DEFAULT_MOTION,
  isMotionLevel,
  motionStorageKey,
  readMotionParam,
  readStoredMotion,
  resolveEffectiveMotion,
  resolveRequestedMotion,
  writeMotionParam,
  writeStoredMotion,
} from '../lib/motion';

const PAGE = '/apps/aem-job-manager/content/dashboard.html';

describe('motion preference', () => {
  beforeEach(() => {
    window.history.replaceState(null, '', PAGE);
    window.localStorage.clear();
  });

  it('defaults to full when neither the URL nor storage says anything', () => {
    expect(resolveRequestedMotion(readMotionParam(), readStoredMotion('inst-a'))).toEqual({
      level: DEFAULT_MOTION,
      source: 'default',
    });
  });

  it('prefers the URL over the stored value so a link can carry the choice', () => {
    window.history.replaceState(null, '', `${PAGE}?motion=off`);
    writeStoredMotion('inst-a', 'subtle');
    expect(resolveRequestedMotion(readMotionParam(), readStoredMotion('inst-a'))).toEqual({
      level: 'off',
      source: 'url',
    });
  });

  it('falls back to the stored value when the URL has no motion parameter', () => {
    writeStoredMotion('inst-a', 'subtle');
    expect(resolveRequestedMotion(readMotionParam(), readStoredMotion('inst-a'))).toEqual({
      level: 'subtle',
      source: 'stored',
    });
  });

  it('ignores values that are not a motion level', () => {
    window.history.replaceState(null, '', `${PAGE}?motion=slow`);
    writeStoredMotion('inst-a', 'subtle');
    expect(readMotionParam()).toBeUndefined();
    expect(isMotionLevel('slow')).toBe(false);
    expect(resolveRequestedMotion(readMotionParam(), readStoredMotion('inst-a')).level).toBe('subtle');
  });

  it('scopes storage per instance', () => {
    writeStoredMotion('inst-a', 'off');
    writeStoredMotion('inst-b', 'subtle');
    expect(motionStorageKey('inst-a')).toBe('ajm.inst-a.motion');
    expect(readStoredMotion('inst-a')).toBe('off');
    expect(readStoredMotion('inst-b')).toBe('subtle');
    expect(readStoredMotion('inst-c')).toBeUndefined();
  });

  it('lets the OS reduce setting win over a stored "full"', () => {
    // The user asked for full, the operating system says reduce.
    expect(resolveEffectiveMotion('full', true)).toBe('subtle');
    expect(resolveEffectiveMotion('full', false)).toBe('full');
    expect(resolveEffectiveMotion('subtle', true)).toBe('subtle');
    // "off" is already below "subtle", so the cap leaves it alone.
    expect(resolveEffectiveMotion('off', true)).toBe('off');
    expect(resolveEffectiveMotion('subtle', false)).toBe('subtle');
    expect(resolveEffectiveMotion('off', false)).toBe('off');
  });

  it('round-trips the preference through the URL without dropping other parameters', () => {
    window.history.replaceState(null, '', `${PAGE}?mock=1#/audit`);
    writeMotionParam('off');
    expect(readMotionParam()).toBe('off');
    expect(window.location.search).toContain('mock=1');
    expect(window.location.hash).toBe('#/audit');

    writeMotionParam('full');
    expect(readMotionParam()).toBeUndefined();
    expect(window.location.search).toContain('mock=1');
  });
});
