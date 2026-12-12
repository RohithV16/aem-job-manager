import { describe, expect, it } from 'vitest';
import type { Job, JobState } from '../api/types';
import { PULSE_CAP, diffRowMarks, stateMap } from '../lib/rowmarks';

function job(id: string, state: JobState): Job {
  return {
    id,
    topic: 'com/acme/import',
    topicLabel: `Import ${id}`,
    state,
    slingState: state === 'FAILED' ? 'ERROR' : 'NONE',
    progressStep: 0,
    progressSteps: 0,
    retryCount: 0,
    numberOfRetries: 3,
    terminal: state === 'FAILED' || state === 'SUCCEEDED' || state === 'STOPPED',
    stoppable: false,
    retryable: false,
    removable: false,
    requeueable: false,
    phases: [],
  } as Job;
}

describe('row marks (F4.3/F4.4)', () => {
  it('marks nothing on the first poll', () => {
    const marks = diffRowMarks(null, [job('a', 'ACTIVE'), job('b', 'FAILED')]);
    expect(marks.entered).toEqual([]);
    expect(marks.changed.size).toBe(0);
  });

  it('marks a new id as entered, not as changed', () => {
    const previous = stateMap([job('a', 'ACTIVE')]);
    const marks = diffRowMarks(previous, [job('a', 'ACTIVE'), job('b', 'QUEUED')]);
    expect(marks.entered).toEqual(['b']);
    expect(marks.changed.size).toBe(0);
  });

  it('pulses exactly the rows whose state changed, keyed by id and state', () => {
    const previous = stateMap([job('a', 'ACTIVE'), job('b', 'ACTIVE'), job('c', 'FAILED')]);
    const marks = diffRowMarks(previous, [job('a', 'FAILED'), job('b', 'ACTIVE'), job('c', 'FAILED')]);
    expect([...marks.changed.entries()]).toEqual([['a', 'FAILED']]);
    expect(marks.entered).toEqual([]);

    // The same failure on the next poll is not a second event.
    const again = diffRowMarks(stateMap([job('a', 'FAILED')]), [job('a', 'FAILED')]);
    expect(again.changed.size).toBe(0);
  });

  it('caps a batch so fifty changed rows do not strobe', () => {
    const before = stateMap(Array.from({ length: 50 }, (_, index) => job(`j${index}`, 'ACTIVE')));
    const after = Array.from({ length: 50 }, (_, index) => job(`j${index}`, 'FAILED'));
    const marks = diffRowMarks(before, after);
    expect(marks.changed.size).toBe(0);

    // One row below the cap still pulses: a single failure is an event.
    const small = diffRowMarks(
      stateMap(Array.from({ length: PULSE_CAP }, (_, index) => job(`s${index}`, 'ACTIVE'))),
      Array.from({ length: PULSE_CAP }, (_, index) => job(`s${index}`, 'FAILED')),
    );
    expect(small.changed.size).toBe(PULSE_CAP);
  });
});
