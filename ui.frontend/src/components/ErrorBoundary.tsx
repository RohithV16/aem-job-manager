import { Component, type ErrorInfo, type ReactNode } from 'react';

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
    // The boundary renders outside App, so it reads the same stored preference directly: a crash
    // in dark mode must not hand the operator a white page.
    const dark = (() => {
      try {
        return window.localStorage.getItem('aem.jobmanager.theme') === 'dark';
      } catch {
        return false;
      }
    })();
    return (
      <div className={`ajm-shell${dark ? ' ajm-shell--dark' : ''}`} role="alert" data-render-error="">
        <div className="ajm-crash">
          <h1>The console hit an unexpected error</h1>
          <p>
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
              onClick={() => { this.setState({ error: null }); }}
            >
              Try again
            </button>
          </div>
        </div>
      </div>
    );
  }
}
