import { useEffect, useRef } from 'react';

/**
 * Take the console shell out of the accessibility tree while a modal is open.
 *
 * `aria-modal` says "content outside is inert", but browsers do not act on it: without this the
 * rail, the topbar and the whole table stayed in the AX tree behind an open dialog, so a screen
 * reader could tab into controls the scrim was covering. The dialogs are portalled to `<body>`, so
 * the inert shell never contains the dialog itself — except a dialog rendered in-tree (the audit
 * purge confirm), which is why the active dialog (and its ancestor path) is deliberately left out.
 *
 * Modals stack (a confirm or the command palette over a job popup): every open dialog is tracked,
 * and only the topmost one stays interactive while the shell and earlier portal dialogs become
 * inert. Teardown restores only the nodes this module marked, so a nested close cannot reactivate
 * a layer that still has a modal above it.
 */
interface ModalEntry {
  token: object;
  element: HTMLElement | null;
}

let stack: ModalEntry[] = [];
const inerted = new Set<HTMLElement>();

function openDialogs(): HTMLElement[] {
  if (typeof document === 'undefined') return [];
  return Array.from(document.querySelectorAll<HTMLElement>(':is(dialog[open], [role="dialog"])[aria-modal="true"]'));
}

function modalRoot(element: HTMLElement): HTMLElement {
  return element.closest<HTMLElement>(
    '.ajm-dialog, .ajm-modal-backdrop, .ajm-palette-backdrop, .ajm-portal',
  ) ?? element;
}

function markInert(element: HTMLElement): void {
  if (element.hasAttribute('inert')) return;
  element.setAttribute('inert', '');
  inerted.add(element);
}

function resetInert(): void {
  inerted.forEach((element) => element.removeAttribute('inert'));
  inerted.clear();
}

function inertEarlierModals(stack: readonly ModalEntry[], active: HTMLElement | null, activeRoot: HTMLElement | null): void {
  for (const entry of stack) {
    const element = entry.element;
    if (!element || !element.isConnected || element === active) continue;
    const root = modalRoot(element);
    if (root !== activeRoot) markInert(root);
  }
}

function inertInShellPath(active: HTMLElement, shell: HTMLElement): void {
  let node: HTMLElement | null = active;
  while (node && node !== shell) {
    const parent: HTMLElement | null = node.parentElement;
    if (!parent) break;
    for (const child of Array.from(parent.children)) {
      if (child instanceof HTMLElement && child !== node) markInert(child);
    }
    node = parent;
  }
}

function syncInert(): void {
  resetInert();
  if (stack.length === 0) return;
  const shell = document.querySelector<HTMLElement>('.ajm-shell');
  const activeEntry = stack.at(-1);
  const active = activeEntry?.element?.isConnected ? activeEntry.element : null;
  const activeRoot = active ? modalRoot(active) : null;

  // Earlier stacked modals are background too: a confirm opened from the job popup must not leave
  // the popup's controls exposed behind its scrim.
  inertEarlierModals(stack, active, activeRoot);

  if (!active) {
    if (shell) markInert(shell);
    return;
  }

  if (shell?.contains(active)) {
    // The active dialog lives inside the shell (AuditView's purge confirm). Inerting the whole
    // shell would inert the dialog itself, so mark only the sibling subtrees along the path.
    inertInShellPath(active, shell);
    return;
  }

  if (shell) markInert(shell);
}

export function useInertBackground(open: boolean): void {
  const token = useRef<object>({});

  useEffect(() => {
    if (!open) return undefined;
    const entry: ModalEntry = { token: token.current, element: null };
    const claimed = new Set(stack.map((item) => item.element).filter(Boolean));
    const candidates = openDialogs().filter((element) => !claimed.has(element));
    entry.element = candidates.at(-1) ?? null;
    stack.push(entry);
    syncInert();
    return () => {
      const index = stack.indexOf(entry);
      if (index >= 0) stack.splice(index, 1);
      syncInert();
    };
  }, [open]);
}
