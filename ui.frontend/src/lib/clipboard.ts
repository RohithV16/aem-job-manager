/**
 * Clipboard writes that cannot throw (M8).
 *
 * `navigator.clipboard` only exists in a secure context. The caller gets a boolean instead of a
 * rejection so it can show the URL as selectable text when copy is unavailable.
 */

export interface CopyEnvironment {
  /** The Clipboard API, when the origin is secure enough to have one. */
  clipboard?: Pick<Clipboard, 'writeText'>;
}

/** Copy `text`. Never throws: resolves true when the text reached the clipboard. */
export async function copyText(text: string, environment: CopyEnvironment = {}): Promise<boolean> {
  const clipboard = 'clipboard' in environment
    ? environment.clipboard
    : typeof navigator === 'undefined' ? undefined : navigator.clipboard;
  if (!clipboard?.writeText) return false;
  try {
    await clipboard.writeText(text);
    return true;
  } catch {
    return false;
  }
}
