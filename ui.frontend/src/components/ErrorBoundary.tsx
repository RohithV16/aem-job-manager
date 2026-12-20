import { Component, useEffect, useRef, type ErrorInfo, type ReactNode } from 'react';
import { readThemeOverride, resolveInitialTheme } from '../lib/theme';

/**
 * The last line of defence for a render exception.
 *
 * <p>Without it, one thrown component unmounts the whole React tree and the operator is left with a
 * white page and no way back: no shell, no header, no route. The fallback keeps the failure visible
 * and gives two ways out — reload the console, or copy the error so it can be reported.</p>
 *
 * <p>Deliberately no `componentDidCatch` reporting call: the console has no client telemetry sink,
 * and inventing one here would send a stack trace somewhere nobody configured.</p>
 */
export class ErrorBoundary extends Component<{ children: ReactNode }, { error: Error | null }> {

  state: { error: Error | null } = { error: null };

  static getDerivedStateFromError(error: Error): { error: Error } {
    return { error };
  }

  componentDidCatch(error: Error, info: ErrorInfo): void {
    // The fallback shows the message; avoid dumping full component stacks in production builds.
    if (import.meta.env.DEV) {
      // eslint-disable-next-line no-console
      console.error('AEM Job Manager render failed', error, info.componentStack);
    }
  }

  render(): ReactNode {
    const { error } = this.state;
    if (!error) {
      return this.props.children;
    }
    return <CrashFallback error={error} onRetry={() => this.setState({ error: null })} />;
  }
}

function CrashFallback({ error, onRetry }: Readonly<{ error: Error; onRetry: () => void }>) {
  const headingRef = useRef<HTMLHeadingElement>(null);
  // A render crash unmounts whatever had focus; move focus to the crash heading so keyboard and
  // screen-reader users land on the explanation instead of <body>.
  useEffect(() => {
    headingRef.current?.focus({ preventScroll: true });
  }, [error]);
  // Read the same stored/versioned preference App uses; a crash in dark mode must not hand the
  // operator a white page, and the versioned envelope must not be bypassed with a raw string.
  const override = readThemeOverride();
  const dark = override !== null ? override === 'dark' : resolveInitialTheme() === 'dark';
  return (
    <div className={`ajm-shell${dark ? ' ajm-shell--dark' : ''}`} data-render-error="">
      <main className="ajm-crash">
        <h1 ref={headingRef} tabIndex={-1}>The console hit an unexpected error</h1>
        <p className="ajm-crash__message" role="alert">
          The page could not finish rendering. Job data is unaffected; nothing was stopped,
          retried or removed by this.
        </p>
        <pre className="ajm-crash__detail">{error.message}</pre>
        <div className="ajm-crash__actions">
          <button type="button" className="ajm-button ajm-button--primary" onClick={() => window.location.reload()}>
            Reload the console
          </button>
          <button
            type="button"
            className="ajm-button ajm-button--ghost"
            onClick={onRetry}
          >
            Try again
          </button>
        </div>
      </main>
    </div>
  );
}
