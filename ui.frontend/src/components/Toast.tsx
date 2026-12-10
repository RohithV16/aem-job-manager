import { useEffect, useRef } from 'react';
import { AlertTriangle, CheckCircle2, Info, X, XCircle } from 'lucide-react';

export type ToastTone = 'success' | 'error' | 'info' | 'warning';

export interface ToastMessage {
  id: number;
  tone: ToastTone;
  title: string;
  detail?: string;
}

const icons = {
  success: CheckCircle2,
  error: XCircle,
  warning: AlertTriangle,
  info: Info,
};

export function ToastViewport({ toasts, onDismiss }: { toasts: ToastMessage[]; onDismiss: (id: number) => void }) {
  return (
    <div className="ajm-toasts" aria-live="polite" aria-atomic="false">
      {toasts.map((toast) => (
        <Toast key={toast.id} toast={toast} onDismiss={onDismiss} />
      ))}
    </div>
  );
}

function Toast({ toast, onDismiss }: { toast: ToastMessage; onDismiss: (id: number) => void }) {
  const Icon = icons[toast.tone];
  const timer = useRef<number | undefined>(undefined);

  useEffect(() => {
    timer.current = window.setTimeout(() => onDismiss(toast.id), toast.tone === 'error' ? 9000 : 5000);
    return () => window.clearTimeout(timer.current);
  }, [toast.id, toast.tone, onDismiss]);

  return (
    <div className={`ajm-toast ajm-toast--${toast.tone}`} role="status">
      <Icon size={18} aria-hidden="true" />
      <div className="ajm-toast__body">
        <strong>{toast.title}</strong>
        {toast.detail ? <span>{toast.detail}</span> : null}
      </div>
      <button type="button" className="ajm-icon-button" aria-label="Dismiss" onClick={() => onDismiss(toast.id)}>
        <X size={15} />
      </button>
    </div>
  );
}
