import type { ReactNode } from 'react';

export function EmptyState({
  title,
  message,
  action,
  icon,
}: Readonly<{
  title: string;
  message?: string;
  action?: ReactNode;
  icon?: ReactNode;
}>) {
  return (
    <div className="ajm-empty">
      {/* The live region carries the status copy only: action controls are siblings, so a
          button is never re-announced as part of the message that explains the empty state. */}
      <div className="ajm-empty__status" role="status" aria-live="polite">
        {icon ? <div className="ajm-empty__icon">{icon}</div> : null}
        <h3>{title}</h3>
        {message ? <p>{message}</p> : null}
      </div>
      {action ? <div className="ajm-empty__action">{action}</div> : null}
    </div>
  );
}
