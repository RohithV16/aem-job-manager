import { beforeEach, describe, expect, it } from 'vitest';
import type { Job } from '../api/types';
import {
  CHANGE_ANNOUNCE_MS,
  announceStorageKey,
  diffJobStates,
  readAnnounceEnabled,
  shouldAnnounce,
  summarizeChanges,
  writeAnnounceEnabled,
} from '../lib/announce';

function job(id: string, state: Job['state'], label = id): Job {
  return {
    id,
    topic: 'com/acme/import',
    topicLabel: label,
    state,
    slingState: state,
    progressStep: 0,
    progressSteps: 0,
    retryCount: 0,
    numberOfRetries: 0,
    terminal: state !== 'ACTIVE' && state !== 'QUEUED',
    stoppable: false,
    retryable: false,
    removable: false,
    requeueable: false,
    phases: [],
  } as Job;
}

describe('diffing the job map', () => {
  it('reports only jobs that were seen before and changed state', () => {
    const previous = new Map([['a', 'ACTIVE'], ['b', 'QUEUED'], ['gone', 'ACTIVE']]);
    const changes = diffJobStates(previous, [job('a', 'SUCCEEDED'), job('b', 'QUEUED'), job('new', 'FAILED')]);
    expect(changes).toEqual([{ id: 'a', label: 'a', from: 'ACTIVE', to: 'SUCCEEDED' }]);
  });

  it('says nothing when nothing moved', () => {
    const previous = new Map([['a', 'ACTIVE']]);
    expect(diffJobStates(previous, [job('a', 'ACTIVE')])).toEqual([]);
  });
});

describe('summarising changes', () => {
  it('counts by the state it landed in, worst first', () => {
    const changes = [
      { id: 'a', label: 'Replication', from: 'ACTIVE', to: 'FAILED' },
      { id: 'b', label: 'Import', from: 'ACTIVE', to: 'FAILED' },
      { id: 'c', label: 'Sweep', from: 'ACTIVE', to: 'SUCCEEDED' },
    ];
    expect(summarizeChanges(changes)).toBe('3 job changes: 2 failed, 1 succeeded. Replication, Import, Sweep.');
  });

  it('names at most three rows and counts the rest', () => {
    const changes = Array.from({ length: 5 }, (_, index) => ({
      id: `job-${index}`,
      label: `Job ${index}`,
      from: 'QUEUED',
      to: 'ACTIVE',
    }));
    const text = summarizeChanges(changes);
    expect(text).toContain('5 job changes: 5 active.');
    expect(text).toContain('Job 0, Job 1, Job 2 and 2 more.');
  });

  it('uses the singular for one change', () => {
    expect(summarizeChanges([{ id: 'a', label: 'A', from: 'QUEUED', to: 'FAILED' }]))
      .toBe('1 job change: 1 failed. A.');
  });

  it('returns an empty string for no changes', () => {
    expect(summarizeChanges([])).toBe('');
  });
});

describe('throttling', () => {
  it('lets the first announcement through and then waits thirty seconds', () => {
    expect(shouldAnnounce(0, 1_000)).toBe(true);
    expect(shouldAnnounce(10_000, 10_000 + CHANGE_ANNOUNCE_MS - 1)).toBe(false);
    expect(shouldAnnounce(10_000, 10_000 + CHANGE_ANNOUNCE_MS)).toBe(true);
  });
});

describe('the opt-out preference', () => {
  beforeEach(() => {
    window.localStorage.clear();
  });

  it('defaults to on and persists per instance', () => {
    expect(readAnnounceEnabled('inst-a')).toBe(true);
    writeAnnounceEnabled('inst-a', false);
    expect(readAnnounceEnabled('inst-a')).toBe(false);
    expect(readAnnounceEnabled('inst-b')).toBe(true);
    expect(announceStorageKey('inst-a')).toBe('ajm.inst-a.announce');
  });

  it('survives storage being unavailable', () => {
    const original = window.localStorage.getItem;
    window.localStorage.getItem = (() => {
      throw new Error('denied');
    }) as typeof window.localStorage.getItem;
    expect(readAnnounceEnabled('inst')).toBe(true);
    writeAnnounceEnabled('inst', false);
    window.localStorage.getItem = original;
  });
});
