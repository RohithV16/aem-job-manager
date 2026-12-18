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
    <div className="ajm-empty" role="status" aria-live="polite">
      {icon ? <div className="ajm-empty__icon">{icon}</div> : null}
      <h3>{title}</h3>
      {message ? <p>{message}</p> : null}
      {action ? <div className="ajm-empty__action">{action}</div> : null}
    </div>
  );
}
