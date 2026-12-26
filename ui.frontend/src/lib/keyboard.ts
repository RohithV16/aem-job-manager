import { useEffect } from 'react';

/**
 * Keyboard model.
 *
 * The table is a `role="table"` built from divs, so the browser implements no
 * row navigation for it. This module owns the two halves of that contract:
 *
 *   - `nextRowIndex`, the pure arithmetic of Arrow/Home/End/PageUp/PageDown;
 *   - `useShellShortcuts`, the document-level keys (`/`, ⌘K) that must not fire
 *     while the operator is typing or while a dialog owns the screen.
 *
 * Focus itself stays in `JobTable`: one row carries `tabIndex=0` (roving
 * tabindex), and moving the active index also moves DOM focus.
 */

export type RowNavKey = 'ArrowDown' | 'ArrowUp' | 'Home' | 'End' | 'PageDown' | 'PageUp';

export const ROW_NAV_KEYS: readonly RowNavKey[] = [
  'ArrowDown',
  'ArrowUp',
  'Home',
  'End',
  'PageDown',
  'PageUp',
];

export function isRowNavKey(key: string): key is RowNavKey {
  return (ROW_NAV_KEYS as readonly string[]).includes(key);
}

/**
 * The row index a navigation key lands on. Clamped to the list, never wrapped:
 * arrow-up on the first row stays put, like a native list.
 */
export function nextRowIndex(
  key: string,
  current: number,
  count: number,
  pageSize = 10,
): number | null {
  if (!isRowNavKey(key) || count <= 0) return null;
  const last = count - 1;
  const from = Math.min(Math.max(0, current), last);
  switch (key) {
    case 'ArrowDown':
      return Math.min(last, from + 1);
    case 'ArrowUp':
      return Math.max(0, from - 1);
    case 'Home':
      return 0;
    case 'End':
      return last;
    case 'PageDown':
      return Math.min(last, from + Math.max(1, pageSize));
    case 'PageUp':
      return Math.max(0, from - Math.max(1, pageSize));
    default:
      return null;
  }
}

/** How many whole rows fit in a viewport, at least one. */
export function rowsPerPage(viewportHeight: number, rowHeight: number): number {
  if (!Number.isFinite(viewportHeight) || !Number.isFinite(rowHeight) || rowHeight <= 0) return 1;
  return Math.max(1, Math.floor(viewportHeight / rowHeight));
}

const TEXT_INPUT_TYPES = new Set([
  'text', 'search', 'email', 'url', 'tel', 'password', 'number', 'date', 'datetime-local', 'time', 'month', 'week',
]);

/**
 * Escape's first job is the innermost thing that is open. A `<details>` menu inside a surface is
 * one level shallower than the surface itself, so dismissing the menu must not also take the page
 * or the popup with it: closing the popup throws away the job detail the operator was reading just
 * to shut a menu. Closes the last open disclosure under `root` and returns true when it did.
 */
export function closeOpenDisclosure(root: ParentNode | null): boolean {
  if (!root) return false;
  const open = Array.from(root.querySelectorAll<HTMLDetailsElement>('details[open]'));
  const disclosure = open.at(-1);
  if (!disclosure) return false;
  disclosure.open = false;
  disclosure.querySelector<HTMLElement>('summary')?.focus({ preventScroll: true });
  return true;
}

/**
 * True when a key press belongs to a text field: typing `/` in the search box
 * must type a slash, not focus the search box.
 */
export function isTypingTarget(target: EventTarget | null): boolean {
  if (!target || typeof (target as Element).closest !== 'function') return false;
  const element = target as HTMLElement;
  if (element.isContentEditable) return true;
  // jsdom does not implement `isContentEditable`, and nested nodes inside a rich-text
  // region are still the typist's, so check the nearest ancestor that owns it.
  const editable = element.closest?.('[contenteditable]');
  if (editable && editable.getAttribute('contenteditable') !== 'false') return true;
  const tag = element.tagName;
  if (tag === 'TEXTAREA' || tag === 'SELECT') return true;
  if (tag === 'INPUT') {
    const type = (element as HTMLInputElement).type?.toLowerCase() ?? 'text';
    return TEXT_INPUT_TYPES.has(type);
  }
  return false;
}

/** Every overlay that owns the keyboard: console dialogs, the job popup, the palette and Coral. */
export const MODAL_SELECTOR = [
  '.ajm-modal:is(dialog[open], [role="dialog"])[aria-modal="true"]',
  '.ajm-dialog__panel:is(dialog[open], [role="dialog"])[aria-modal="true"]',
  ':is(dialog[open], [role="dialog"])[aria-modal="true"][data-ajm-palette]',
  'coral-dialog[open]',
].join(', ');

/**
 * A modal that owns the keyboard: one of the console's own dialogs, the job popup, the command
 * palette or an AEM Coral dialog. `except` lets the job popup ignore itself while still yielding
 * to a confirm dialog or the palette above it.
 */
export function dialogIsOpen(root: ParentNode = document, except?: Element | null): boolean {
  const dialogs = Array.from(root.querySelectorAll(MODAL_SELECTOR));
  if (!except) return dialogs.length > 0;
  return dialogs.some((element) => element !== except && !except.contains(element));
}

/**
 * Modals that block the command-palette shortcut. The job popup is deliberately not one of them:
 * ⌘K opens the palette over the popup, as the overlay stack documents.
 */
export function paletteBlockingDialogIsOpen(root: ParentNode = document): boolean {
  return Boolean(root.querySelector([
    '.ajm-modal:is(dialog[open], [role="dialog"])[aria-modal="true"]',
    ':is(dialog[open], [role="dialog"])[aria-modal="true"][data-ajm-palette]',
    'coral-dialog[open]',
  ].join(', ')));
}

/** Modifier check that works on macOS (⌘) and everywhere else (Ctrl). */
export function isCommandKey(event: Pick<KeyboardEvent, 'metaKey' | 'ctrlKey'>): boolean {
  return event.metaKey || event.ctrlKey;
}

/**
 * Does this event belong to the console? True for anything inside `.ajm-shell`
 * **and** for the document body — a keyboard shortcut must work when nothing is
 * focused, which is exactly when body is the target. Portalled console overlays
 * (the job popup, palette and dialogs) live in `.ajm-portal` on `body`, so their
 * keys belong here too; modal predicates decide which shortcuts may pass.
 */
export function shellOwnsEvent(target: EventTarget | null): boolean {
  if (!target || typeof (target as Element).closest !== 'function') return false;
  const element = target as Element;
  if (element === document.body || element === document.documentElement) return true;
  return Boolean(element.closest('.ajm-shell, .ajm-portal'));
}

export interface ShellShortcuts {
  /** ⌘K / Ctrl-K, or the palette's own trigger. */
  onPalette?: () => void;
  /** `/` — focus the job search box. */
  onSearch?: () => void;
  enabled?: boolean;
}

/**
 * Document-level shortcuts, scoped by behaviour rather than by element: they
 * fire only from inside `.ajm-shell`, never while typing, and never while a
 * dialog is open. Bindings are checked against `event.key` strings, not `eval`.
 */
export function useShellShortcuts({ onPalette, onSearch, enabled = true }: ShellShortcuts): void {
  useEffect(() => {
    if (!enabled) return undefined;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.defaultPrevented) return;
      if (!shellOwnsEvent(event.target)) return;

      if (isCommandKey(event) && !event.altKey && !event.shiftKey && event.key.toLowerCase() === 'k') {
        if (!onPalette) return;
        if (paletteBlockingDialogIsOpen()) return;
        event.preventDefault();
        // AEM's shell binds its own shortcuts on document; capture + stopPropagation keeps this
        // one from racing the omnisearch handler for the same key.
        event.stopPropagation();
        onPalette();
        return;
      }
      if (event.key === '/' && !isCommandKey(event) && !event.altKey && !isTypingTarget(event.target)) {
        if (!onSearch) return;
        if (dialogIsOpen()) return;
        event.preventDefault();
        event.stopPropagation();
        onSearch();
      }
    };
    document.addEventListener('keydown', onKeyDown, true);
    return () => document.removeEventListener('keydown', onKeyDown, true);
  }, [enabled, onPalette, onSearch]);
}

/** Focus the job search box, wherever the filter bar rendered it. */
export function focusJobSearch(): boolean {
  const input = document.querySelector<HTMLInputElement>('.ajm-field--search input');
  if (!input) return false;
  input.focus();
  input.select?.();
  return true;
}
