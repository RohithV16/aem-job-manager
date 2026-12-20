import { useEffect } from 'react';
import { clearToasts, dismissToast, useToasts } from '../lib/toastStore';
import { ToastViewport } from './Toast';

/**
 * The mounted subscriber for the toast store. Keeping the subscription here means a toast
 * appearing or timing out never re-renders the jobs page or the shell chrome.
 */
export function ToastHost() {
  const toasts = useToasts();
  useEffect(() => () => clearToasts(), []);
  return <ToastViewport toasts={toasts} onDismiss={dismissToast} />;
}
