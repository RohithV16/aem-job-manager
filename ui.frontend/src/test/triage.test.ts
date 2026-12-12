import { describe, expect, it } from 'vitest';
import type { Job } from '../api/types';
import {
  QUEUED_STALL_MS,
  computeTriageCounts,
  hasNoObservedProgress,
  isQueuedTooLong,
  isRetriesExhausted,
  jobsInTriage,
  recordProgress,
} from '../lib/triage';

const NOW = Date.parse('2026-12-11T10:00:00Z');

function makeJob(partial: Partial<Job> & Pick<Job, 'id' | 'state'>): Job {
  return {
    topic: 'com/acme/import',
    topicLabel: 'Import',
    slingState: partial.state,
    progressStep: 0,
    progressSteps: 4,
    retryCount: 0,
    numberOfRetries: 3,
    terminal: partial.state !== 'ACTIVE' && partial.state !== 'QUEUED',
    stoppable: false,
    retryable: false,
    removable: false,
    requeueable: false,
    phases: [],
    ...partial,
  } as Job;
}

const failed = makeJob({ id: 'f1', state: 'FAILED', retryCount: 3, numberOfRetries: 3 });
const failedRetryable = makeJob({ id: 'f2', state: 'FAILED', retryCount: 1, numberOfRetries: 3 });
const activeStuck = makeJob({ id: 'a1', state: 'ACTIVE', progressStep: 2, progressPercent: 50 });
const activeMoving = makeJob({ id: 'a2', state: 'ACTIVE', progressStep: 2, progressPercent: 50 });
const queuedOld = makeJob({ id: 'q1', state: 'QUEUED', created: new Date(NOW - 40 * 60_000).toISOString() });
const queuedFresh = makeJob({ id: 'q2', state: 'QUEUED', created: new Date(NOW - 60_000).toISOString() });
const jobs = [failed, failedRetryable, activeStuck, activeMoving, queuedOld, queuedFresh];

describe('triage predicates', () => {
  it('calls a failure with no retry budget exhausted', () => {
    expect(isRetriesExhausted(failed)).toBe(true);
    expect(isRetriesExhausted(failedRetryable)).toBe(false);
  });

  it('only calls a queue entry stalled once it is past the threshold', () => {
    expect(isQueuedTooLong(queuedOld, NOW)).toBe(true);
    expect(isQueuedTooLong(queuedFresh, NOW)).toBe(false);
    expect(isQueuedTooLong(queuedOld, NOW, QUEUED_STALL_MS * 4)).toBe(false);
  });

  it('never claims "stuck" from a single sighting', () => {
    expect(hasNoObservedProgress(activeStuck, undefined)).toBe(false);
    expect(hasNoObservedProgress(activeStuck, { step: 2, percent: 50, since: NOW - 30_000 })).toBe(true);
    expect(hasNoObservedProgress(activeStuck, { step: 1, percent: 25, since: NOW - 30_000 })).toBe(false);
  });
});

describe('triage counts', () => {
  it('counts each bucket over the loaded window', () => {
    const previous = {
      a1: { step: 2, percent: 50, since: NOW - 30_000 },
      a2: { step: 2, percent: 50, since: NOW - 30_000 },
    };
    const counts = computeTriageCounts(jobs, previous, NOW);
    expect(counts.map((count) => [count.id, count.count])).toEqual([
      ['failed', 2],
      ['exhausted', 1],
      ['no-progress', 2],
      ['stalled-queue', 1],
    ]);
  });

  it('refines to exactly the rows in the bucket', () => {
    const previous = { a1: { step: 2, percent: 50, since: 0 }, a2: { step: 2, percent: 50, since: 0 } };
    expect(jobsInTriage('exhausted', jobs, previous, NOW).map((job) => job.id)).toEqual(['f1']);
    expect(jobsInTriage('stalled-queue', jobs, previous, NOW).map((job) => job.id)).toEqual(['q1']);
  });
});

describe('progress observations', () => {
  it('keeps only active jobs and preserves the age of an unchanged step', () => {
    const first = recordProgress({}, jobs, NOW);
    expect(Object.keys(first).sort()).toEqual(['a1', 'a2']);
    expect(first.a1.since).toBe(NOW);

    const moved = [{ ...activeStuck, progressStep: 3 }, { ...activeMoving, progressStep: 2 }];
    const second = recordProgress(first, moved, NOW + 30_000);
    expect(second.a1.since).toBe(NOW + 30_000); // moved → new observation
    expect(second.a2.since).toBe(NOW); // unchanged → keeps the original timestamp
  });

  it('forgets jobs that finished', () => {
    const first = recordProgress({}, jobs, NOW);
    const later = recordProgress(first, [{ ...activeStuck, state: 'SUCCEEDED' }], NOW + 30_000);
    expect(later).toEqual({});
  });
});
