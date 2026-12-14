import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  AFFORDANCE_TOKENS,
  MOTION_BUDGET_MS,
  MOTION_MS,
  canAnimate,
  assertMotionBudget,
} from '../lib/motion';

// Read from disk rather than importing: `vitest.config.ts` sets `css: false`, so a
// `?raw` import is emptied before the test sees it.
const css = readFileSync(resolve(process.cwd(), 'src/styles.css'), 'utf8');

/** `160ms` / `0.16s` as milliseconds. */
function toMs(value: string, unit: string): number {
  return unit === 's' ? Number(value) * 1000 : Number(value);
}

describe('motion budget (F4.8)', () => {
  it('declares every transition token at or below the ceiling', () => {
    const declarations = [...css.matchAll(/--ajm-t-([a-z-]+):\s*(\d+(?:\.\d+)?)(ms|s)\b/g)];
    expect(declarations.length).toBeGreaterThan(0);

    const rhythmNames = AFFORDANCE_TOKENS.map((token) => token.replace('--ajm-t-', ''));
    const transitions = declarations
      .filter(([, name]) => !rhythmNames.includes(name))
      .map(([, name, value, unit]) => ({ name, ms: toMs(value, unit) }));

    // The three state-change durations must exist; a missing token means a raw value crept in.
    expect(transitions.map((token) => token.name)).toEqual(
      expect.arrayContaining(['fast', 'base', 'slow', 'flash']),
    );
    transitions.forEach((token) => {
      expect(token.ms, `--ajm-t-${token.name}`).toBeLessThanOrEqual(MOTION_BUDGET_MS);
    });
  });

  it('keeps affordance rhythms out of the ceiling, and names them', () => {
    expect(AFFORDANCE_TOKENS).toEqual(['--ajm-t-spin', '--ajm-t-shimmer', '--ajm-t-pulse']);
    AFFORDANCE_TOKENS.forEach((token) => expect(css).toContain(`${token}:`));
  });

  it('never hard-codes a duration in a transition or animation', () => {
    const declarations = [...css.matchAll(/(?:^|\n)\s*((?:transition|animation)(?:-[a-z]+)?:[^;]+);/g)]
      .map((match) => match[1]);

    expect(declarations.length).toBeGreaterThan(10);
    declarations.forEach((declaration) => {
      const raw = declaration.match(/(?<![\w-])(\d*\.?\d+)(ms|s)\b/g) ?? [];
      // `0s` is how the off/reduce rules switch motion off; anything else is a hard-coded rhythm.
      raw.filter((value) => !/^0(\.0+)?(ms|s)$/.test(value)).forEach((value) => {
        expect(
          value,
          `hard-coded duration in: ${declaration.trim().replace(/\s+/g, ' ')}`,
        ).toBeUndefined();
      });
    });
  });

  it('cancels the animation itself at motion off, not only its duration', () => {
    // A zero-duration animation still exists as an animation object; `animation-name: none`
    // is what makes `document.getAnimations()` empty at off.
    expect(css).toMatch(/\[data-motion='off'\][\s\S]{0,220}animation-name:\s*none\s*!important/);
  });

  it('refuses a JavaScript duration above the ceiling', () => {
    expect(() => assertMotionBudget(MOTION_BUDGET_MS, 'edge of budget')).not.toThrow();
    expect(() => assertMotionBudget(MOTION_BUDGET_MS + 1, 'over budget')).toThrow(/240 ms ceiling/);
    expect(() => assertMotionBudget(Number.NaN, 'not a number')).toThrow(/invalid duration/);
    // The declared JS timings obey the same rule, except the one named affordance rhythm: a
    // one-shot state pulse is how a change stays readable in a long list, not a transition.
    Object.entries(MOTION_MS)
      .filter(([name]) => name !== 'statePulse')
      .forEach(([name, ms]) => {
        expect(ms, `MOTION_MS.${name}`).toBeLessThanOrEqual(MOTION_BUDGET_MS);
      });
    // The behaviours that hold an element on screen before removing it are the ones a stale value
    // would keep there: they are named here so a rename cannot quietly drop one.
    expect(MOTION_MS.flash).toBeLessThanOrEqual(MOTION_BUDGET_MS);
    expect(MOTION_MS.toastExit).toBeLessThanOrEqual(MOTION_BUDGET_MS);
    // The tint lifetimes mirror the CSS token they animate, so JS and CSS cannot drift apart.
    expect(css).toMatch(/--ajm-t-flash:\s*240ms/);
    expect(MOTION_MS.flash).toBe(240);
    expect(MOTION_MS.toastExit).toBe(160);
    expect(css).toMatch(/--ajm-t-base:\s*160ms/);
  });
});

describe('canAnimate (F4.2/F4.8)', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    document.body.innerHTML = '';
  });

  function shell(level: string) {
    const element = document.createElement('div');
    element.className = 'ajm-shell';
    element.setAttribute('data-motion', level);
    document.body.appendChild(element);
    return element;
  }

  function osReduce(reduce: boolean) {
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: reduce && query.includes('prefers-reduced-motion: reduce'),
      media: query,
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
      addListener: () => undefined,
      removeListener: () => undefined,
      onchange: null,
      dispatchEvent: () => false,
    }));
  }

  it('animates only at full motion', () => {
    osReduce(false);
    const element = shell('full');
    expect(canAnimate(element)).toBe(true);
    element.setAttribute('data-motion', 'off');
    expect(canAnimate(element)).toBe(false);
  });

  it('never animates when the OS asks for reduced motion', () => {
    osReduce(true);
    const element = shell('full');
    expect(canAnimate(element)).toBe(false);
  });
});
