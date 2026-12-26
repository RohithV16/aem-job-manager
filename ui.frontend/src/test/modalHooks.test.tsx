import { fireEvent, render, renderHook, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useDismissDetails } from '../lib/useDismissDetails';
import { useInertBackground } from '../lib/useInertBackground';
import { useMenuPlacement } from '../lib/useMenuPlacement';

afterEach(() => {
  document.body.innerHTML = '';
});

function detailsFixture() {
  const ref = { current: null as HTMLDetailsElement | null };
  const node = document.createElement('details');
  node.innerHTML = '<summary>Menu</summary><div class="ajm-menu__body">Body</div>';
  document.body.appendChild(node);
  ref.current = node;
  return { ref, node };
}

describe('useDismissDetails', () => {
  it('closes on an outside press and on Escape, returning focus to the summary', () => {
    const { ref, node } = detailsFixture();
    renderHook(() => useDismissDetails(ref));
    node.open = true;

    // Inside presses keep it open.
    fireEvent.mouseDown(node.querySelector('.ajm-menu__body') as Element);
    expect(node.open).toBe(true);

    fireEvent.mouseDown(document.body);
    expect(node.open).toBe(false);

    node.open = true;
    fireEvent.keyDown(node, { key: 'Escape' });
    expect(node.open).toBe(false);
    expect(node.querySelector('summary')).toHaveFocus();
  });

  it('ignores Escape while closed and other keys while open', () => {
    const { ref, node } = detailsFixture();
    renderHook(() => useDismissDetails(ref));

    fireEvent.keyDown(node, { key: 'Escape' });
    expect(node.open).toBe(false);

    node.open = true;
    fireEvent.keyDown(node, { key: 'Enter' });
    expect(node.open).toBe(true);
  });

  it('stops listening after unmount', () => {
    const { ref, node } = detailsFixture();
    const { unmount } = renderHook(() => useDismissDetails(ref));
    unmount();
    node.open = true;
    fireEvent.mouseDown(document.body);
    expect(node.open).toBe(true);
  });

 it('lets a views form handle Escape and ignores presses inside a modal overlay', () => {
    const { ref, node } = detailsFixture();
    const form = document.createElement('div');
    form.className = 'ajm-views__form';
    const input = document.createElement('input');
    form.appendChild(input);
    node.appendChild(form);
    const overlay = document.createElement('div');
    overlay.className = 'ajm-portal';
    overlay.setAttribute('aria-modal', 'true');
    document.body.appendChild(overlay);
    renderHook(() => useDismissDetails(ref));
    node.open = true;

    fireEvent.keyDown(input, { key: 'Escape' });
    expect(node.open).toBe(true);

    fireEvent.mouseDown(overlay);
    expect(node.open).toBe(true);

    fireEvent.mouseDown(document.body);
    expect(node.open).toBe(false);
  });

  it('does nothing without an element', () => {
    const ref = { current: null as HTMLDetailsElement | null };
    expect(() => renderHook(() => useDismissDetails(ref))).not.toThrow();
  });
});

describe('useMenuPlacement', () => {
  function stubGeometry(node: HTMLDetailsElement, triggerRight: number, triggerBottom: number, panelWidth: number) {
    const summary = node.querySelector<HTMLElement>('summary') as HTMLElement;
    const panel = node.querySelector<HTMLElement>('.ajm-menu__body') as HTMLElement;
    vi.spyOn(summary, 'getBoundingClientRect').mockReturnValue({
      x: 0, y: 0, width: 40, height: 20, top: 0, left: triggerRight - 40, bottom: triggerBottom, right: triggerRight,
      toJSON: () => ({}),
    } as DOMRect);
    Object.defineProperty(panel, 'offsetWidth', { configurable: true, get: () => panelWidth });
  }

  it('pins an open panel inside the viewport and unpins it when closed', () => {
    const { ref, node } = detailsFixture();
    stubGeometry(node, 900, 100, 280);
    renderHook(() => useMenuPlacement(ref));

    node.open = true;
    node.dispatchEvent(new Event('toggle'));
    expect(node.dataset.placed).toBe('true');
    // Right-anchored to the trigger, clamped to the 8px margin.
    expect(node.style.getPropertyValue('--ajm-menu-left')).toBe('620px');
    expect(node.style.getPropertyValue('--ajm-menu-top')).toBe('106px');

    node.open = false;
    node.dispatchEvent(new Event('toggle'));
    expect(node.dataset.placed).toBeUndefined();
  });

 it('clamps top by the measured panel height and --ajm-console-top', () => {
    const { ref, node } = detailsFixture();
    stubGeometry(node, 400, 700, 280);
    const panel = node.querySelector<HTMLElement>('.ajm-menu__body') as HTMLElement;
    Object.defineProperty(panel, 'offsetHeight', { configurable: true, get: () => 400 });
    document.documentElement.style.setProperty('--ajm-console-top', '48px');
    try {
      renderHook(() => useMenuPlacement(ref));
      node.open = true;
      node.dispatchEvent(new Event('toggle'));
      const top = Number.parseFloat(node.style.getPropertyValue('--ajm-menu-top'));
      const height = Number.parseFloat(node.style.getPropertyValue('--ajm-menu-height'));
      expect(height).toBe(400);
      expect(top + height).toBeLessThanOrEqual(window.innerHeight - 8);
      expect(top).toBeGreaterThanOrEqual(56);
    } finally {
      document.documentElement.style.removeProperty('--ajm-console-top');
    }
  });

  it('clamps a panel that would overflow the left edge', () => {
    const { ref, node } = detailsFixture();
    stubGeometry(node, 120, 40, 280);
    renderHook(() => useMenuPlacement(ref));
    node.open = true;
    node.dispatchEvent(new Event('toggle'));
    expect(node.style.getPropertyValue('--ajm-menu-left')).toBe('8px');
  });

  it('re-places on resize and scroll, and stops after unmount', () => {
    const { ref, node } = detailsFixture();
    stubGeometry(node, 900, 100, 280);
    const { unmount } = renderHook(() => useMenuPlacement(ref));
    node.open = true;

    fireEvent(window, new Event('resize'));
    expect(node.dataset.placed).toBe('true');
    node.dataset.placed = '';
    fireEvent(window, new Event('scroll'));
    expect(node.dataset.placed).toBe('true');

    unmount();
    delete node.dataset.placed;
    fireEvent(window, new Event('resize'));
    expect(node.dataset.placed).toBeUndefined();
  });

  it('does nothing without an element or without a panel/trigger', () => {
    const empty = { current: null as HTMLDetailsElement | null };
    expect(() => renderHook(() => useMenuPlacement(empty))).not.toThrow();

    const bare = document.createElement('details');
    bare.open = true;
    document.body.appendChild(bare);
    const ref = { current: bare };
    renderHook(() => useMenuPlacement(ref));
    bare.dispatchEvent(new Event('toggle'));
    expect(bare.dataset.placed).toBeUndefined();
  });
});

describe('useInertBackground', () => {
  function shellWithDialog() {
    const shell = document.createElement('div');
    shell.className = 'ajm-shell';
    shell.innerHTML = '<main>Console</main>';
    document.body.appendChild(shell);
    const dialog = document.createElement('div');
    dialog.setAttribute('role', 'dialog');
    dialog.setAttribute('aria-modal', 'true');
    document.body.appendChild(dialog);
    return { shell, dialog };
  }

  it('inerts the shell while a portalled dialog is open and restores it on close', () => {
    const { shell } = shellWithDialog();
    const { rerender, unmount } = renderHook(({ open }) => useInertBackground(open), {
      initialProps: { open: false },
    });
    expect(shell.hasAttribute('inert')).toBe(false);

    rerender({ open: true });
    expect(shell.hasAttribute('inert')).toBe(true);

    rerender({ open: false });
    expect(shell.hasAttribute('inert')).toBe(false);
    unmount();
  });

  it('keeps the shell inert while any stacked dialog remains open', () => {
    const { shell, dialog } = shellWithDialog();
    const first = renderHook(() => useInertBackground(true));
    expect(shell.hasAttribute('inert')).toBe(true);

    const secondDialog = document.createElement('div');
    secondDialog.setAttribute('role', 'dialog');
    secondDialog.setAttribute('aria-modal', 'true');
    document.body.appendChild(secondDialog);
    const second = renderHook(() => useInertBackground(true));
    expect(shell.hasAttribute('inert')).toBe(true);

    // Closing the top dialog must not reactivate the shell under the first one.
    second.unmount();
    expect(shell.hasAttribute('inert')).toBe(true);

    first.unmount();
    expect(shell.hasAttribute('inert')).toBe(false);
    dialog.remove();
    secondDialog.remove();
  });

  it('inerts only the sibling subtrees when the dialog lives inside the shell', () => {
    const shell = document.createElement('div');
    shell.className = 'ajm-shell';
    shell.innerHTML = '<main>Console</main><section><div class="ajm-modal-backdrop"><div role="dialog" aria-modal="true">Purge?</div></div></section>';
    document.body.appendChild(shell);
    const dialog = shell.querySelector('[role="dialog"]') as HTMLElement;

    const { unmount } = renderHook(() => useInertBackground(true));
    // The dialog's own subtree stays interactive; its siblings along the path do not.
    expect(dialog.closest('.ajm-modal-backdrop')?.hasAttribute('inert')).toBe(false);
    expect(shell.querySelector('main')?.hasAttribute('inert')).toBe(true);

    unmount();
    expect(shell.querySelector('main')?.hasAttribute('inert')).toBe(false);
  });

  it('inerts the shell when the claimed dialog has left the DOM', () => {
    const { shell, dialog } = shellWithDialog();
    const { unmount } = renderHook(() => useInertBackground(true));
    expect(shell.hasAttribute('inert')).toBe(true);

    dialog.remove();
    // A second hook syncs against the now-disconnected first entry.
    const second = renderHook(() => useInertBackground(true));
    expect(shell.hasAttribute('inert')).toBe(true);

    second.unmount();
    unmount();
    expect(shell.hasAttribute('inert')).toBe(false);
  });

  it('does nothing while closed', () => {
    const { shell } = shellWithDialog();
    const { unmount } = renderHook(() => useInertBackground(false));
    expect(shell.hasAttribute('inert')).toBe(false);
    unmount();
  });

  it('works through a real component tree', () => {
    const { shell } = shellWithDialog();
    function Probe({ open }: { open: boolean }) {
      useInertBackground(open);
      return null;
    }
    const { rerender } = render(<Probe open />);
    expect(shell.hasAttribute('inert')).toBe(true);
    rerender(<Probe open={false} />);
    expect(shell.hasAttribute('inert')).toBe(false);
    expect(screen.queryByRole('dialog')).not.toBeNull();
  });

});
