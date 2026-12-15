import { useSyncExternalStore } from 'react';

/**
 * "Is this view live?" — the refresh state the topbar's refresh button shows.
 *
 * `JobsPage` reports it after every poll; it used to live in `App` state, which meant each poll
 * re-rendered `App` and every child below it (the shell re-render measured twice per tick in the
 * trace) to change one icon's title. A tiny external store lets the one component that shows the
 * value subscribe without lifting the whole tree.
 */
export interface ConsoleStatus {
  lastUpdated?: string;
  busy: number;
  refreshing: boolean;
}

let snapshot: ConsoleStatus = { busy: 0, refreshing: false };
const listeners = new Set<() => void>();

export function publishStatus(next: ConsoleStatus): void {
  const same =
    snapshot.lastUpdated === next.lastUpdated && snapshot.busy === next.busy && snapshot.refreshing === next.refreshing;
  if (same) return;
  snapshot = next;
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/** The current refresh state; re-renders only the component that asks for it. */
export function useStatus(): ConsoleStatus {
  return useSyncExternalStore(subscribe, () => snapshot, () => snapshot);
}
