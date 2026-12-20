import { fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ErrorBoundary } from '../components/ErrorBoundary';

/**
 * The console's last line of defence. Without it a thrown component unmounts the whole tree and
 * leaves a white page; these tests pin the fallback, the two ways out, and the fact that the page
 * behind the error is not torn down with it.
 */

let shouldThrow = true;

function Bomb() {
  if (shouldThrow) {
    throw new Error('render exploded');
  }
  return <p>recovered</p>;
}

describe('ErrorBoundary', () => {
  const reload = vi.fn();
  let consoleError: ReturnType<typeof vi.spyOn>;

  beforeEach(() => {
    shouldThrow = true;
    reload.mockClear();
    // jsdom's Location.reload is not spy-able in place; replace the object for the test only.
    Object.defineProperty(window, 'location', {
      configurable: true,
      value: { ...window.location, reload },
    });
    // React and the boundary both log; assert the fallback, not the noise.
    consoleError = vi.spyOn(console, 'error').mockImplementation(() => undefined);
  });

  afterEach(() => {
    consoleError.mockRestore();
  });

  it('renders its children when nothing throws', () => {
    render(
      <ErrorBoundary>
        <p>all good</p>
      </ErrorBoundary>,
    );
    expect(screen.getByText('all good')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('replaces a render exception with a readable failure and a way out', () => {
    render(
      <ErrorBoundary>
        <Bomb />
      </ErrorBoundary>,
    );

    expect(screen.getByRole('main')).toBeInTheDocument();
    const alert = screen.getByRole('alert');
    expect(alert).toBeInTheDocument();
    const heading = screen.getByRole('heading', { name: /unexpected error/i });
    expect(heading).toBeInTheDocument();
    expect(heading).toHaveFocus();
    expect(screen.getByText('render exploded')).toBeInTheDocument();
    expect(alert).toHaveTextContent(/nothing was stopped, retried or removed/i);
    // The recovery buttons are siblings of the alert, not part of the crash announcement.
    expect(alert.querySelector('button')).toBeNull();
    expect(screen.getByRole('button', { name: /try again/i })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /reload the console/i }));
    expect(reload).toHaveBeenCalledTimes(1);
  });

  it('retries the render without a page reload', () => {
    render(
      <ErrorBoundary>
        <Bomb />
      </ErrorBoundary>,
    );
    expect(screen.getByRole('alert')).toBeInTheDocument();

    shouldThrow = false;
    fireEvent.click(screen.getByRole('button', { name: /try again/i }));

    expect(screen.getByText('recovered')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
  });
});
