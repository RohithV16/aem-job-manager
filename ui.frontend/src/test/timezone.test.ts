import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  TIMEZONE_KEY, getTimezonePreference, initTimezonePreference, onTimezoneChange,
  readTimezonePreference, writeTimezonePreference, type TimeZonePref,
} from '../lib/timezone';

describe('time-zone display preference (#5)', () => {
  beforeEach(() => {
    window.localStorage.clear();
    initTimezonePreference();
  });

  afterEach(() => {
    writeTimezonePreference('local');
  });

  it('reads local by default and utc only from the stored envelope', () => {
    expect(readTimezonePreference()).toBe('local');
    expect(getTimezonePreference()).toBe('local');

    writeTimezonePreference('utc');
    expect(getTimezonePreference()).toBe('utc');
    expect(readTimezonePreference()).toBe('utc');
  });

  it('falls back to local for unreadable or unknown stored values', () => {
    window.localStorage.setItem(TIMEZONE_KEY, JSON.stringify({ v: 1, value: 'mars' }));
    expect(readTimezonePreference()).toBe('local');
    window.localStorage.setItem(TIMEZONE_KEY, '{broken');
    expect(readTimezonePreference()).toBe('local');
  });

  it('init picks the stored preference into module state', () => {
    window.localStorage.setItem(TIMEZONE_KEY, JSON.stringify({ v: 1, value: 'utc' }));
    expect(initTimezonePreference()).toBe('utc');
    expect(getTimezonePreference()).toBe('utc');
  });

  it('notes the preference and notifies and unsubscribes listeners', () => {
    const heard: TimeZonePref[] = [];
    const off = onTimezoneChange((pref) => heard.push(pref));

    writeTimezonePreference('utc');
    expect(heard).toEqual(['utc']);
    expect(window.localStorage.getItem(TIMEZONE_KEY)).toContain('utc');

    off();
    writeTimezonePreference('local');
    expect(heard).toEqual(['utc']);
  });

  it('write is the one place that persists; storage failure is tolerated', () => {
    const spy = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('full');
    });
    expect(() => writeTimezonePreference('utc')).not.toThrow();
    expect(getTimezonePreference()).toBe('utc');
    spy.mockRestore();
  });
});
