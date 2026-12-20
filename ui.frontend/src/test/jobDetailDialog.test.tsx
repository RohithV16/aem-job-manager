import { fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { JobDetailDialog } from '../components/JobDetailDialog';

afterEach(() => {
  // React Testing Library unmounts on cleanup and removes the portal itself; wiping
  // document.body here would fight that teardown (NotFoundError on the portal node).
  document.body.style.overflow = '';
});

function renderDialog(over: Partial<Parameters<typeof JobDetailDialog>[0]> = {}) {
  const onClose = vi.fn();
  const onOpenFullPage = vi.fn();
  const { children, ...rest } = over;
  const utils = render(
    <JobDetailDialog onClose={onClose} onOpenFullPage={onOpenFullPage} {...rest}>
      {children ?? <p>Job body</p>}
    </JobDetailDialog>,
  );
  return { onClose, onOpenFullPage, ...utils };
}

describe('the job popup', () => {
  it('portals a modal panel to the body and focuses the panel itself', () => {
    const { container } = renderDialog();
    // Portalled: the backdrop is a direct child of <body>, never inside the render container.
    const panel = screen.getByRole('dialog', { name: 'Job detail' });
    expect(panel).toHaveAttribute('aria-modal', 'true');
    expect(panel.parentElement?.parentElement).toBe(document.body);
    expect(container.contains(panel)).toBe(false);
    expect(panel).toHaveFocus();
    expect(screen.getByText('Job body')).toBeInTheDocument();
    // The page behind the popup must not scroll.
    expect(document.body.style.overflow).toBe('hidden');
  });

  it('announces which job it shows when given a label', () => {
    renderDialog({ label: 'Job detail: Payments Import · job-1' });
    expect(screen.getByRole('dialog', { name: 'Job detail: Payments Import · job-1' })).toBeInTheDocument();
  });

  it('restores body scrolling and focus to the opener on close', () => {
    const opener = document.createElement('button');
    opener.textContent = 'Open job';
    document.body.appendChild(opener);
    opener.focus();

    const { unmount } = renderDialog();
    expect(screen.getByRole('dialog')).toHaveFocus();
    unmount();

    expect(document.body.style.overflow).toBe('');
    expect(opener).toHaveFocus();
    opener.remove();
  });

  it('closes on Escape, on the backdrop, and on the close button — but not from inside the panel', () => {
    const { onClose, unmount } = renderDialog();
    const panel = screen.getByRole('dialog');

    fireEvent.mouseDown(panel);
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.mouseDown(screen.getByRole('button', { name: 'Close job detail' }));
    expect(onClose).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('button', { name: 'Close' }));
    expect(onClose).toHaveBeenCalledTimes(2);

    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(3);
    unmount();
  });

  it('hands the job to the full page only when that affordance is offered', () => {
    const { onOpenFullPage } = renderDialog();
    fireEvent.click(screen.getByRole('button', { name: /Open full page/ }));
    expect(onOpenFullPage).toHaveBeenCalledTimes(1);
  });

  it('omits the full-page button when no handler is passed', () => {
    renderDialog({ onOpenFullPage: undefined });
    expect(screen.queryByRole('button', { name: /Open full page/ })).toBeNull();
    expect(screen.getByRole('button', { name: 'Close' })).toBeInTheDocument();
  });

  it('closes an open disclosure inside the popup on Escape instead of the popup itself', () => {
    const { onClose } = renderDialog({
      children: (
        <details open>
          <summary>More actions</summary>
          <p>Menu body</p>
        </details>
      ),
    });
    const details = document.querySelector<HTMLDetailsElement>('details');
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(details?.open).toBe(false);
    expect(onClose).not.toHaveBeenCalled();
  });

  it('leaves Escape to a dialog stacked above the popup', () => {
    const { onClose } = renderDialog();
    const above = document.createElement('div');
    above.className = 'ajm-modal';
    above.setAttribute('role', 'dialog');
    above.setAttribute('aria-modal', 'true');
    document.body.appendChild(above);

    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onClose).not.toHaveBeenCalled();
    above.remove();
  });

  it('leaves an already-handled Escape alone', () => {
    const { onClose } = renderDialog();
    const event = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true });
    event.preventDefault();
    document.dispatchEvent(event);
    expect(onClose).not.toHaveBeenCalled();
  });

  it('traps Tab inside the panel, wrapping at both ends', () => {
    renderDialog({
      children: (
        <>
          <button type="button">First inside</button>
          <button type="button">Last inside</button>
        </>
      ),
    });
    // The panel's own bar comes first in DOM order: Open full page, then Close, then the body.
    const first = screen.getByRole('button', { name: /Open full page/ });
    const last = screen.getByRole('button', { name: 'Last inside' });

    last.focus();
    fireEvent.keyDown(document, { key: 'Tab' });
    expect(first).toHaveFocus();

    fireEvent.keyDown(document, { key: 'Tab', shiftKey: true });
    expect(last).toHaveFocus();
  });

  it('pulls Tab back into the panel when focus is on the panel itself', () => {
    renderDialog({
      children: <button type="button">Only action</button>,
    });
    const panel = screen.getByRole('dialog');
    const only = screen.getByRole('button', { name: 'Only action' });
    const first = screen.getByRole('button', { name: /Open full page/ });

    panel.focus();
    fireEvent.keyDown(document, { key: 'Tab' });
    expect(first).toHaveFocus();

    panel.focus();
    fireEvent.keyDown(document, { key: 'Tab', shiftKey: true });
    expect(only).toHaveFocus();
  });

  it('skips hidden and collapsed-disclosure controls when trapping Tab', () => {
    renderDialog({
      children: (
        <>
          <button type="button" hidden>Hidden action</button>
          <details>
            <summary>Collapsed</summary>
            <button type="button">Inside collapsed</button>
          </details>
          <button type="button">Visible action</button>
        </>
      ),
    });
    const visible = screen.getByRole('button', { name: 'Visible action' });
    const first = screen.getByRole('button', { name: /Open full page/ });

    visible.focus();
    fireEvent.keyDown(document, { key: 'Tab' });
    // The hidden button and the one inside the closed disclosure are not tab stops.
    expect(first).toHaveFocus();
  });

  it('ignores unrelated keys', () => {
    const { onClose } = renderDialog();
    fireEvent.keyDown(document, { key: 'Enter' });
    fireEvent.keyDown(document, { key: 'a' });
    expect(onClose).not.toHaveBeenCalled();
  });
});
