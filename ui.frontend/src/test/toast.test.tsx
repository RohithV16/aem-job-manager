import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { TOAST_LIMIT, ToastViewport, type ToastMessage } from '../components/Toast';
import { MOTION_MS } from '../lib/motion';

function toast(id: number, title = `Saved ${id}`): ToastMessage {
  return { id, tone: 'success', title };
}

describe('toast stack (F4.7)', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('shows at most three, newest on top', () => {
    const many = [toast(1), toast(2), toast(3), toast(4), toast(5)];
    render(<ToastViewport toasts={many} onDismiss={() => undefined} />);
    const stack = screen.getByRole('region', { name: 'Notifications' });
    expect(stack).toHaveAttribute('data-toast-count', String(TOAST_LIMIT));
    const titles = [...stack.querySelectorAll('.ajm-toast__body strong')].map((node) => node.textContent);
    expect(titles).toEqual(['Saved 5', 'Saved 4', 'Saved 3']);
  });

  it('dismisses on the button, not on the whole surface', () => {
    const onDismiss = vi.fn();
    render(<ToastViewport toasts={[toast(1, 'One')]} onDismiss={onDismiss} />);
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss: One' }));
    // The press starts the exit; removal follows it one `toastExit` later.
    expect(document.querySelector('.ajm-toast')).toHaveAttribute('data-leaving', 'true');
    expect(onDismiss).not.toHaveBeenCalled();
    act(() => {
      vi.advanceTimersByTime(MOTION_MS.toastExit);
    });
    expect(onDismiss).toHaveBeenCalledWith(1);
  });

  it('keeps an error toast until dismissed and keeps its control outside the live region', () => {
    const onDismiss = vi.fn();
    render(
      <ToastViewport
        toasts={[{ id: 1, tone: 'error', title: 'Stop refused', detail: 'The queue is suspended.' }]}
        onDismiss={onDismiss}
      />,
    );
    const alert = screen.getByRole('alert');
    expect(alert).toHaveTextContent('Stop refused');
    expect(within(alert).queryByRole('button')).toBeNull();
    act(() => {
      vi.advanceTimersByTime(120_000);
    });
    expect(onDismiss).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Dismiss: Stop refused' })).toBeInTheDocument();
  });

  it('pauses auto-dismiss while hovered and resumes with the time that was left', () => {
    const onDismiss = vi.fn();
    const { container } = render(<ToastViewport toasts={[toast(1)]} onDismiss={onDismiss} />);
    const stack = container.querySelector<HTMLElement>('.ajm-toasts')!;

    act(() => {
      vi.advanceTimersByTime(3000);
    });
    fireEvent.mouseEnter(stack);
    expect(stack).toHaveAttribute('data-toast-paused', 'true');
    act(() => {
      vi.advanceTimersByTime(10_000);
    });
    expect(onDismiss).not.toHaveBeenCalled();

    fireEvent.mouseLeave(stack);
    act(() => {
      // 3000 ms of the 5000 ms budget were spent before the pause: 1900 left is not enough.
      vi.advanceTimersByTime(1900);
    });
    expect(onDismiss).not.toHaveBeenCalled();
    act(() => {
      // The TTL lands, the toast starts leaving, and removal is one exit later.
      vi.advanceTimersByTime(300);
    });
    expect(stack.querySelector('.ajm-toast')).toHaveAttribute('data-leaving', 'true');
    expect(onDismiss).not.toHaveBeenCalled();
    act(() => {
      vi.advanceTimersByTime(MOTION_MS.toastExit);
    });
    expect(onDismiss).toHaveBeenCalledWith(1);
  });
});
