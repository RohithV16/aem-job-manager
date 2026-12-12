/**
 * Clipboard writes that cannot throw (M8).
 *
 * `navigator.clipboard` only exists in a secure context. An author instance is routinely served
 * over plain HTTP on a hostname that is not `localhost`, where the API is `undefined` — and the
 * old call site did `navigator.clipboard?.writeText(...).then(...)`, so `undefined.then` threw
 * inside a rAF callback: no toast, no copy, and a dead palette entry.
 *
 * This module feature-detects, falls back to the `execCommand('copy')` textarea path, and resolves
 * a boolean instead of rejecting. The caller decides what to tell the operator.
 */

export interface CopyEnvironment {
  /** The Clipboard API, when the origin is secure enough to have one. */
  clipboard?: Pick<Clipboard, 'writeText'>;
  /** The legacy path. Present in every browser that renders this console. */
  execCommand?: (command: string) => boolean;
  document?: Document;
}

/**
 * Copy `text`. Never throws: resolves true when the text reached the clipboard by either path.
 */
export async function copyText(text: string, environment: CopyEnvironment = {}): Promise<boolean> {
  const clipboard = 'clipboard' in environment
    ? environment.clipboard
    : typeof navigator === 'undefined' ? undefined : navigator.clipboard;
  if (clipboard?.writeText) {
    try {
      await clipboard.writeText(text);
      return true;
    } catch {
      // Permission denied, a document that is not focused, or an insecure origin that still
      // exposes the object. Fall through to the legacy path instead of failing the interaction.
    }
  }
  return legacyCopy(text, environment);
}

/**
 * The `execCommand('copy')` fallback: a temporary, off-screen, read-only textarea, selected and
 * copied. Removed in a `finally` so a refusal cannot leave a stray node behind.
 */
function legacyCopy(text: string, environment: CopyEnvironment): boolean {
  const doc = environment.document ?? (typeof document === 'undefined' ? undefined : document);
  if (!doc?.body) return false;
  const exec = environment.execCommand
    ?? (typeof doc.execCommand === 'function' ? doc.execCommand.bind(doc) : undefined);
  if (!exec) return false;
  const holder = doc.createElement('textarea');
  holder.value = text;
  holder.setAttribute('readonly', '');
  holder.setAttribute('aria-hidden', 'true');
  holder.style.position = 'fixed';
  holder.style.top = '-1000px';
  holder.style.opacity = '0';
  doc.body.appendChild(holder);
  try {
    holder.select();
    holder.setSelectionRange(0, text.length);
    return exec('copy') === true;
  } catch {
    return false;
  } finally {
    holder.remove();
  }
}
