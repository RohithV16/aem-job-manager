import type { Job } from '../api/types';

/**
 * The diff behind the row marks (F4.3/F4.4). Pure, so it can be reasoned about
 * and tested without a virtualized DOM.
 *
 * - `entered` is an id that was not in the previous poll. On the first poll
 *   (no previous state) nothing is "new": first paint must not flash.
 * - `changed` is keyed by id **and** state: a row that is still FAILED on the
 *   next poll is not a change, and a row cannot pulse twice for the same state.
 * - More than `cap` changes is a batch transition, not an event. Pulsing fifty
 *   rows at once is a strobe; the caller announces the batch once instead.
 */
export interface RowMarks {
  entered: string[];
  changed: Map<string, Job['state']>;
}

export const PULSE_CAP = 12;

export function diffRowMarks(
  previous: ReadonlyMap<string, Job['state']> | null,
  jobs: readonly Job[],
  cap: number = PULSE_CAP,
): RowMarks {
  if (!previous) return { entered: [], changed: new Map() };

  const entered: string[] = [];
  const changed = new Map<string, Job['state']>();
  jobs.forEach((job) => {
    const before = previous.get(job.id);
    if (before === undefined) {
      entered.push(job.id);
      return;
    }
    if (before !== job.state) changed.set(job.id, job.state);
  });
  if (changed.size > cap) changed.clear();
  return { entered, changed };
}

/** Stable map of id → state, the shape `diffRowMarks` reads on the next poll. */
export function stateMap(jobs: readonly Job[]): Map<string, Job['state']> {
  return new Map<string, Job['state']>(jobs.map((job) => [job.id, job.state]));
}
