import type { Job } from '../api/types';

/**
 * Triage lane (F3.2).
 *
 * Four questions an operator asks first, answered from the rows the console has
 * already loaded:
 *
 *   Failed                — the job finished with a failure
 *   Retries exhausted     — a failure with no retry budget left
 *   No progress observed  — ACTIVE across two polls with the same step
 *   Queued too long       — QUEUED past the stall threshold
 *
 * The server exposes no `stuckSince`, so "stuck" is not something this module
 * can claim: a job whose step has not moved across two observations is labelled
 * "no progress observed", exactly as the plan asks.
 *
 * Counts cover the loaded window, not the whole repository. The lane renders
 * the window size next to them so the number is never read as a total.
 */

export type TriageId = 'failed' | 'exhausted' | 'no-progress' | 'stalled-queue';

export interface TriageBucketDef {
  id: TriageId;
  label: string;
  detail: string;
  /** The server-side preset the one-click filter applies. */
  states: Array<'ACTIVE' | 'QUEUED' | 'FAILED'>;
  /**
   * The bucket whose jobs this one narrows. A subset is counted again in its parent, which is why
   * the four cards do not sum to the headline: the lane labels the card instead of leaving the
   * operator to add them up.
   */
  subsetOf?: TriageId;
  /** Sort direction that puts the worst offenders first after filtering. */
  order: 'asc' | 'desc';
  tone: 'danger' | 'warning' | 'info' | 'neutral';
}

export const TRIAGE_BUCKETS: readonly TriageBucketDef[] = [
  {
    id: 'failed',
    label: 'Failed',
    detail: 'Finished with a failure',
    states: ['FAILED'],
    order: 'desc',
    tone: 'danger',
  },
  {
    id: 'exhausted',
    label: 'Retries exhausted',
    detail: 'Failed, and the retry budget is spent',
    states: ['FAILED'],
    order: 'desc',
    tone: 'danger',
    subsetOf: 'failed',
  },
  {
    id: 'no-progress',
    label: 'No progress observed',
    detail: 'Active across two polls with the same step',
    states: ['ACTIVE'],
    order: 'asc',
    tone: 'warning',
  },
  {
    id: 'stalled-queue',
    label: 'Queued too long',
    detail: 'Queued past the stall threshold',
    states: ['QUEUED'],
    order: 'asc',
    tone: 'info',
  },
];

/** How long a queued job may wait before the lane calls it out. */
export const QUEUED_STALL_MS = 15 * 60_000;

/** A progress observation, keyed by job id between polls. */
export interface ProgressSnapshot {
  step: number;
  percent?: number;
  /** When this snapshot was first seen. Used to keep a flash from counting. */
  since: number;
}

export type ProgressMap = Record<string, ProgressSnapshot>;

export function isRetriesExhausted(job: Job): boolean {
  if (job.numberOfRetries <= 0) return false;
  return job.retryCount >= job.numberOfRetries;
}

/**
 * The job is ACTIVE and its step has not changed since the previous poll. The
 * caller passes the snapshot that was recorded at the *previous* poll, so a
 * first sighting never counts.
 */
export function hasNoObservedProgress(job: Job, previous?: ProgressSnapshot): boolean {
  if (job.state !== 'ACTIVE') return false;
  if (!previous) return false;
  return previous.step === job.progressStep && previous.percent === job.progressPercent;
}

export function isQueuedTooLong(job: Job, now: number, thresholdMs = QUEUED_STALL_MS): boolean {
  if (job.state !== 'QUEUED' || !job.created) return false;
  const created = Date.parse(job.created);
  if (Number.isNaN(created)) return false;
  return now - created >= thresholdMs;
}

export function isInTriage(
  id: TriageId,
  job: Job,
  previous: ProgressSnapshot | undefined,
  now: number,
): boolean {
  switch (id) {
    case 'failed':
      return job.state === 'FAILED';
    case 'exhausted':
      return job.state === 'FAILED' && isRetriesExhausted(job);
    case 'no-progress':
      return hasNoObservedProgress(job, previous);
    case 'stalled-queue':
      return isQueuedTooLong(job, now);
    default:
      return false;
  }
}

export interface TriageCount {
  id: TriageId;
  label: string;
  detail: string;
  count: number;
  tone: TriageBucketDef['tone'];
  bucket: TriageBucketDef;
}

export function computeTriageCounts(jobs: readonly Job[], previous: ProgressMap, now: number): TriageCount[] {
  return TRIAGE_BUCKETS.map((bucket) => ({
    id: bucket.id,
    label: bucket.label,
    detail: bucket.detail,
    tone: bucket.tone,
    bucket,
    count: jobs.reduce((total, job) => (isInTriage(bucket.id, job, previous[job.id], now) ? total + 1 : total), 0),
  }));
}

/** The jobs a refinement keeps on screen, in list order. */
export function jobsInTriage(
  id: TriageId,
  jobs: readonly Job[],
  previous: ProgressMap,
  now: number,
): Job[] {
  return jobs.filter((job) => isInTriage(id, job, previous[job.id], now));
}

/**
 * Record this poll's observations. Only ACTIVE jobs are kept — the map must not
 * grow with every finished job, and only an active job can be "no progress".
 * A job whose step moved gets a fresh `since`; an unchanged one keeps the
 * original timestamp so the age of the observation is knowable.
 */
export function recordProgress(previous: ProgressMap, jobs: readonly Job[], now: number): ProgressMap {
  const next: ProgressMap = {};
  for (const job of jobs) {
    if (job.state !== 'ACTIVE') continue;
    const before = previous[job.id];
    const moved = !before || before.step !== job.progressStep || before.percent !== job.progressPercent;
    next[job.id] = {
      step: job.progressStep,
      percent: job.progressPercent,
      since: moved ? now : before!.since,
    };
  }
  return next;
}

/**
 * Distinct jobs that appear in at least one bucket. The lane's headline count uses this, so a
 * failure that is also "retries exhausted" is one job to triage, not two.
 */
export function attentionJobs(jobs: readonly Job[], previous: ProgressMap, now: number): Job[] {
  return jobs.filter((job) =>
    TRIAGE_BUCKETS.some((bucket) => isInTriage(bucket.id, job, previous[job.id], now)));
}
