import { readRaw, readStored, writeStored } from './storage';

export type ConsoleTheme = 'light' | 'dark';

/** The operator's explicit light/dark override, stored in the console's versioned envelope. */
export const THEME_KEY = 'aem.jobmanager.theme';

/** AEM / Spectrum stores the shell appearance here (`{ "<theme id>": "darkest" }`). */
export const SPECTRUM_THEME_KEY = 'spectrumTheme';

/**
 * True when Spectrum's persisted theme carries a dark appearance. Spectrum serialises it as an
 * object keyed by a theme id, but accept a bare string too so hand-written values still work.
 */
export function isSpectrumDarkest(raw: string | null | undefined): boolean {
  if (!raw) return false;
  const trimmed = raw.trim();
  if (!trimmed) return false;
  if (trimmed === 'darkest' || trimmed === 'dark') return true;
  try {
    const parsed = JSON.parse(trimmed) as unknown;
    const stack: unknown[] = [parsed];
    while (stack.length > 0) {
      const current = stack.pop();
      if (typeof current === 'string') {
        if (current === 'darkest' || current === 'dark') return true;
      } else if (Array.isArray(current)) {
        stack.push(...current);
      } else if (current && typeof current === 'object') {
        stack.push(...Object.values(current as Record<string, unknown>));
      }
    }
  } catch {
    // Not JSON: a plain theme name was already handled above.
  }
  return false;
}

/** The operator's explicit choice, or null when the console is still following the environment. */
export function readThemeOverride(): ConsoleTheme | null {
  const stored = readStored<unknown>(THEME_KEY);
  return stored === 'dark' || stored === 'light' ? stored : null;
}

/**
 * Explicit operator choice wins. Without one, a Spectrum `darkest` shell means the console adopts
 * the dark theme automatically; anything else defaults to light. The OS appearance is not
 * consulted.
 */
export function resolveInitialTheme(spectrumRaw: string | null = readRaw(SPECTRUM_THEME_KEY)): ConsoleTheme {
  const explicit = readThemeOverride();
  if (explicit) return explicit;
  return isSpectrumDarkest(spectrumRaw) ? 'dark' : 'light';
}

/** Persist an explicit toggle so it overrides the Spectrum theme on later visits. */
export function writeThemeOverride(theme: ConsoleTheme): void {
  writeStored(THEME_KEY, theme);
}
