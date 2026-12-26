import { renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  ROW_NAV_KEYS,
  closeOpenDisclosure,
  dialogIsOpen,
  isCommandKey,
  isRowNavKey,
  isTypingTarget,
  nextRowIndex,
  paletteBlockingDialogIsOpen,
  rowsPerPage,
  shellOwnsEvent,
  useShellShortcuts,
} from '../lib/keyboard';

describe('row navigation arithmetic', () => {
  it('moves one row and clamps at both ends', () => {
    expect(nextRowIndex('ArrowDown', 0, 3)).toBe(1);
    expect(nextRowIndex('ArrowUp', 0, 3)).toBe(0);
    expect(nextRowIndex('ArrowDown', 2, 3)).toBe(2);
    expect(nextRowIndex('ArrowUp', 2, 3)).toBe(1);
  });

  it('jumps to the ends with Home and End', () => {
    expect(nextRowIndex('Home', 5, 12)).toBe(0);
    expect(nextRowIndex('End', 5, 12)).toBe(11);
  });

  it('pages by the viewport and never overshoots', () => {
    expect(nextRowIndex('PageDown', 0, 100, 10)).toBe(10);
    expect(nextRowIndex('PageUp', 40, 100, 10)).toBe(30);
    expect(nextRowIndex('PageDown', 95, 100, 10)).toBe(99);
    expect(nextRowIndex('PageUp', 4, 100, 10)).toBe(0);
    expect(nextRowIndex('PageDown', 0, 100, 0)).toBe(1);
  });

  it('ignores keys it does not own and an empty list', () => {
    expect(nextRowIndex('a', 0, 3)).toBeNull();
    expect(nextRowIndex('Escape', 0, 3)).toBeNull();
    expect(nextRowIndex('ArrowDown', 0, 0)).toBeNull();
    expect(isRowNavKey('ArrowDown')).toBe(true);
    expect(ROW_NAV_KEYS).toHaveLength(6);
  });

  it('derives a page size from the viewport', () => {
    expect(rowsPerPage(480, 56)).toBe(8);
    expect(rowsPerPage(0, 56)).toBe(1);
    expect(rowsPerPage(480, 0)).toBe(1);
  });
});

describe('shortcut guards', () => {
  const element = (html: string) => {
    document.body.innerHTML = html;
    return document.body.firstElementChild as HTMLElement;
  };

  it('treats text fields as owned by the typist', () => {
    expect(isTypingTarget(element('<input type="search" />'))).toBe(true);
    expect(isTypingTarget(element('<input type="text" />'))).toBe(true);
    expect(isTypingTarget(element('<textarea></textarea>'))).toBe(true);
    expect(isTypingTarget(element('<select></select>'))).toBe(true);
    expect(isTypingTarget(element('<div contenteditable="true"></div>'))).toBe(true);
  });

  it('lets a checkbox or a button keep its own keys', () => {
    expect(isTypingTarget(element('<input type="checkbox" />'))).toBe(false);
    expect(isTypingTarget(element('<button>go</button>'))).toBe(false);
    expect(isTypingTarget(null)).toBe(false);
  });

  it('recognises the command modifier on both platforms', () => {
    expect(isCommandKey({ metaKey: true, ctrlKey: false })).toBe(true);
    expect(isCommandKey({ metaKey: false, ctrlKey: true })).toBe(true);
    expect(isCommandKey({ metaKey: false, ctrlKey: false })).toBe(false);
  });

  it('treats portalled console overlays as part of the console', () => {
    document.body.innerHTML = '<div class="ajm-portal"><button id="portal-button">x</button></div>'
      + '<div id="outside"></div>';
    expect(shellOwnsEvent(document.getElementById('portal-button'))).toBe(true);
    expect(shellOwnsEvent(document.getElementById('outside'))).toBe(false);
  });

  it('treats the document body as the console, but not a widget outside it', () => {
    // Nothing focused: the shortcut must still work, and `body` is the target.
    expect(shellOwnsEvent(document.body)).toBe(true);
    document.body.innerHTML = '<div class="ajm-shell"><input id="in" /></div><div id="outside"></div>';
    expect(shellOwnsEvent(document.getElementById('in'))).toBe(true);
    expect(shellOwnsEvent(document.getElementById('outside'))).toBe(false);
    expect(shellOwnsEvent(null)).toBe(false);
  });
});

describe('Escape closes the innermost thing that is open', () => {
  it('closes an open disclosure and gives focus back to its summary', () => {
    document.body.innerHTML = '<div id="root"><details id="menu"><summary>More</summary><button>x</button></details></div>';
    const root = document.getElementById('root');
    const details = document.querySelector('details') as HTMLDetailsElement;
    details.open = true;

    expect(closeOpenDisclosure(root)).toBe(true);
    expect(details.open).toBe(false);
    expect(document.activeElement).toBe(details.querySelector('summary'));
  });

  it('reports nothing to close when no menu is open', () => {
    document.body.innerHTML = '<div id="root"><details><summary>More</summary></details></div>';
    expect(closeOpenDisclosure(document.getElementById('root'))).toBe(false);
    expect(closeOpenDisclosure(null)).toBe(false);
  });
});

describe('the shared modal predicate', () => {
  afterEach(() => {
    document.body.innerHTML = '';
  });

  it('covers the confirm modal, the job popup panel, the palette and Coral', () => {
    document.body.innerHTML = [
      '<div class="ajm-modal" role="dialog" aria-modal="true"></div>',
      '<div class="ajm-dialog__panel" role="dialog" aria-modal="true"></div>',
      '<div role="dialog" aria-modal="true" data-ajm-palette=""></div>',
      '<coral-dialog open></coral-dialog>',
    ].join('');
    expect(dialogIsOpen()).toBe(true);
    // The job popup is excluded when it asks about dialogs above itself.
    const panel = document.querySelector('.ajm-dialog__panel') as Element;
    expect(dialogIsOpen(document, panel)).toBe(true);
    document.querySelectorAll('.ajm-modal, [data-ajm-palette], coral-dialog').forEach((node) => node.remove());
    expect(dialogIsOpen()).toBe(true);
    expect(dialogIsOpen(document, panel)).toBe(false);
    expect(paletteBlockingDialogIsOpen()).toBe(false);

    document.body.innerHTML = '<div class="ajm-dialog__panel" role="dialog" aria-modal="true"></div>'
      + '<div role="dialog" aria-modal="true" data-ajm-palette=""></div>';
    expect(paletteBlockingDialogIsOpen()).toBe(true);
  });

  it('lets the palette shortcut open over the job popup but not over a confirm dialog', () => {
    const onPalette = vi.fn();
    const onSearch = vi.fn();
    document.body.innerHTML = '<div class="ajm-dialog__panel" role="dialog" aria-modal="true">'
      + '<input id="behind" /></div>';
    renderHook(() => useShellShortcuts({ onPalette, onSearch }));

    // `/` must not reach the search input behind the popup.
    document.body.dispatchEvent(new KeyboardEvent('keydown', { key: '/', bubbles: true, cancelable: true }));
    expect(onSearch).not.toHaveBeenCalled();

    // ⌘K still opens the palette over the popup.
    document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true, bubbles: true, cancelable: true }));
    expect(onPalette).toHaveBeenCalledTimes(1);

    const confirm = document.createElement('div');
    confirm.className = 'ajm-modal';
    confirm.setAttribute('role', 'dialog');
    confirm.setAttribute('aria-modal', 'true');
    document.body.appendChild(confirm);
    document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true, bubbles: true, cancelable: true }));
    expect(onPalette).toHaveBeenCalledTimes(1);
  });
});
