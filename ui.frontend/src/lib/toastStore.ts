import { useSyncExternalStore } from 'react';
import type { ToastMessage, ToastTone } from '../components/Toast';

/**
 * A tiny external store for toasts.
 *
 * Toasts used to live in `App` state, so every auto-dismiss re-rendered the whole console shell
 * (jobs page, topbar, rail). Only the viewport subscribes here; the rest of the shell just calls
 * the stable `notifyToast` function.
 */
const MAX_STORED_TOASTS = 3;

let toasts: ToastMessage[] = [];
let nextId = 0;
const listeners = new Set<() => void>();

function emit(): void {
  listeners.forEach((listener) => listener());
}

export function notifyToast(tone: ToastTone, title: string, detail?: string): void {
  nextId += 1;
  toasts = [...toasts.slice(-(MAX_STORED_TOASTS - 1)), { id: nextId, tone, title, detail }];
  emit();
}

export function dismissToast(id: number): void {
  const next = toasts.filter((toast) => toast.id !== id);
  if (next.length === toasts.length) return;
  toasts = next;
  emit();
}

export function clearToasts(): void {
  if (!toasts.length) return;
  toasts = [];
  emit();
}

export function getToasts(): ToastMessage[] {
  return toasts;
}

export function subscribeToasts(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function useToasts(): ToastMessage[] {
  return useSyncExternalStore(subscribeToasts, getToasts, getToasts);
}
