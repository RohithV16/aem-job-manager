import type { Job } from '../api/types';
import { stateLabel } from './format';

/**
 * The change announcer (F3.7).
 *
 * A screen-reader user hears that jobs changed state at most once per thirty-second window: a
 * burst of changes becomes one sentence, and a change observed *inside* a closed window is not
 * folded into the baseline and lost — it is queued and announced with the next batch (L1).
 *
 * Pure functions here; the DOM half is `components/LiveRegion.tsx`.
 */

export interface JobChange {
  id: string;
  label: string;
  from: string;
  to: string;
}

/** At most one announcement per window. Polls fire faster than this by design. */
export const CHANGE_ANNOUNCE_MS = 30_000;

/** Rows named in one announcement; the rest are counted. */
export const MAX_NAMED_CHANGES = 3;

export function diffJobStates(previous: ReadonlyMap<string, string>, jobs: readonly Job[]): JobChange[] {
  const changes: JobChange[] = [];
  for (const job of jobs) {
    const before = previous.get(job.id);
    // A row that is new to the list is an arrival, not a state change: the "new since you
    // started" pill owns that story.
    if (!before || before === job.state) continue;
    changes.push({ id: job.id, label: job.topicLabel, from: before, to: job.state });
  }
  return changes;
}

/** "2 failed, 1 succeeded" — ordered by how much the operator should care. */
export function summarizeChanges(changes: readonly JobChange[]): string {
  if (!changes.length) return '';
  const counts = new Map<string, number>();
  for (const change of changes) {
    counts.set(change.to, (counts.get(change.to) ?? 0) + 1);
  }
  const order = ['FAILED', 'STOPPED', 'ACTIVE', 'QUEUED', 'SUCCEEDED'];
  const parts = [...counts.entries()]
    .sort((a, b) => {
      const left = order.indexOf(a[0]);
      const right = order.indexOf(b[0]);
      return (left < 0 ? 99 : left) - (right < 0 ? 99 : right);
    })
    .map(([state, count]) => `${count} ${stateLabel(state).toLowerCase()}`);

  const named = changes.slice(0, MAX_NAMED_CHANGES).map((change) => change.label);
  const more = changes.length > MAX_NAMED_CHANGES ? ` and ${changes.length - MAX_NAMED_CHANGES} more` : '';
  return `${changes.length} job ${changes.length === 1 ? 'change' : 'changes'}: ${parts.join(', ')}. ${named.join(', ')}${more}.`;
}

/** True when enough time has passed since the last announcement. */
export function shouldAnnounce(lastAt: number, now: number, minMs = CHANGE_ANNOUNCE_MS): boolean {
  if (lastAt <= 0) return true;
  return now - lastAt >= minMs;
}

export function announceStorageKey(instanceId: string | undefined): string {
  return `ajm.${instanceId?.trim() || 'unknown'}.announce`;
}

/** The announcer is on unless the operator turned it off on this instance. */
export function readAnnounceEnabled(instanceId: string | undefined): boolean {
  try {
    return window.localStorage.getItem(announceStorageKey(instanceId)) !== 'off';
  } catch {
    return true;
  }
}

export function writeAnnounceEnabled(instanceId: string | undefined, enabled: boolean): void {
  try {
    window.localStorage.setItem(announceStorageKey(instanceId), enabled ? 'on' : 'off');
  } catch {
    // A preference that cannot be persisted is not worth breaking the console over.
  }
}
