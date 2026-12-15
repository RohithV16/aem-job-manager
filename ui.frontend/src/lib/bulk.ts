import type { BulkStatus } from '../api/types';

/**
 * T10.6 — the rules the background batch's polling obeys, kept out of the component so each one can
 * be stated and tested on its own.
 *
 * The page used to answer all three questions inline in one interval callback: any rejection was
 * "the batch failed", the ticks could overlap, and an answer that resolved after a cancel was
 * written straight over it.
 */

/** Finished batches: nothing more will be reported, and the table is out of date. */
const TERMINAL: ReadonlySet<BulkStatus['status']> = new Set(['DONE', 'CANCELLED', 'FAILED', 'ABANDONED']);

export function isTerminalBulk(status: BulkStatus['status']): boolean {
  return TERMINAL.has(status);
}

/**
 * Is this failed poll the end of the batch?
 *
 * Only a `404` is: the record is gone, so asking again every two seconds would ask forever. A 5xx
 * or a dropped connection is transient — a pod is recycling, the edge timed out — while the batch
 * keeps running on the server, so the console keeps polling instead of inventing a failure.
 */
export function bulkPollIsTerminal(error: unknown): boolean {
  if (!error || typeof error !== 'object') return false;
  return (error as { status?: unknown }).status === 404;
}

/**
 * Apply a polled answer, or refuse it.
 *
 * `requestEpoch` is the local clock when the request was sent and `currentEpoch` the one in force
 * when it came back. A cancel (or a new batch) advances the clock, so an answer that was already in
 * flight can no longer put a cancelled batch back to `RUNNING`. An answer about a different batch is
 * dropped for the same reason: it describes something the operator is not looking at.
 */
export function mergeBulkStatus(
  current: BulkStatus | null,
  next: BulkStatus,
  requestEpoch: number,
  currentEpoch: number,
): BulkStatus | null {
  if (requestEpoch !== currentEpoch) return current;
  if (current && current.id !== next.id) return current;
  return next;
}
