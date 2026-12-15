import { beforeEach, describe, expect, it } from 'vitest';
import {
  SPECTRUM_THEME_KEY,
  THEME_KEY,
  isSpectrumDarkest,
  readThemeOverride,
  resolveInitialTheme,
  writeThemeOverride,
} from '../lib/theme';

describe('isSpectrumDarkest', () => {
  it('recognises the Spectrum keyed-object shape and bare names', () => {
    expect(isSpectrumDarkest(JSON.stringify({ '3782162603': 'darkest' }))).toBe(true);
    expect(isSpectrumDarkest(JSON.stringify({ theme: { value: 'dark' } }))).toBe(true);
    expect(isSpectrumDarkest('darkest')).toBe(true);
    expect(isSpectrumDarkest(JSON.stringify({ '3782162603': 'light' }))).toBe(false);
    expect(isSpectrumDarkest('')).toBe(false);
    expect(isSpectrumDarkest(null)).toBe(false);
    expect(isSpectrumDarkest('not json')).toBe(false);
  });
});

describe('resolveInitialTheme', () => {
  beforeEach(() => {
    window.localStorage.clear();
  });

  it('follows a darkest Spectrum theme when the operator has not chosen a theme', () => {
    window.localStorage.setItem(SPECTRUM_THEME_KEY, JSON.stringify({ '3782162603': 'darkest' }));
    expect(resolveInitialTheme()).toBe('dark');

    window.localStorage.setItem(SPECTRUM_THEME_KEY, JSON.stringify({ '3782162603': 'light' }));
    expect(resolveInitialTheme()).toBe('light');
  });

  it('lets an explicit operator override win over the Spectrum theme', () => {
    window.localStorage.setItem(SPECTRUM_THEME_KEY, JSON.stringify({ '3782162603': 'darkest' }));
    writeThemeOverride('light');
    expect(readThemeOverride()).toBe('light');
    expect(resolveInitialTheme()).toBe('light');
    expect(JSON.parse(window.localStorage.getItem(THEME_KEY) as string)).toEqual({ v: 1, value: 'light' });

    writeThemeOverride('dark');
    window.localStorage.setItem(SPECTRUM_THEME_KEY, JSON.stringify({ '3782162603': 'light' }));
    expect(resolveInitialTheme()).toBe('dark');
  });
});
