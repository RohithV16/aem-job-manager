import { describe, expect, it } from 'vitest';
import type { Capabilities, Job } from '../api/types';
import {
  EMPTY_SELECTION,
  SUBMIT_CHUNK,
  actionMessage,
  announceSelection,
  capabilityFor,
  chunkIds,
  readiness,
  summarizeSelection,
  toggleId,
} from '../lib/selection';

const writable: Capabilities = {
  role: 'operator', canView: true, canStop: true, canRetry: true, canRemove: true, canRequeue: true,
  canViewAudit: false, canPurgeAudit: false, readOnlyMode: false, writable: true,
};

const readOnly: Capabilities = { ...writable, readOnlyMode: true, writable: false, canStop: false, canRetry: false };

function job(id: string, state: Job['state'], allowed: Job['allowedActions'], blocked: Job['blockedReasons'] = {}): Job {
  return {
    id,
    topic: 'com/acme/import',
    topicLabel: id,
    state,
    slingState: state,
    created: '2026-12-11T09:00:00Z',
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
    allowedActions: allowed,
    blockedReasons: blocked,
  } as Job;
}

describe('toggling and chunking', () => {
  it('adds and removes without duplicating', () => {
    expect(toggleId([], 'a', true)).toEqual(['a']);
    expect(toggleId(['a'], 'a', true)).toEqual(['a']);
    expect(toggleId(['a', 'b'], 'a', false)).toEqual(['b']);
  });

  it('splits a large selection into 100-id requests', () => {
    const ids = Array.from({ length: 250 }, (_, index) => `job-${index}`);
    const chunks = chunkIds(ids);
    expect(chunks.map((chunk) => chunk.length)).toEqual([SUBMIT_CHUNK, SUBMIT_CHUNK, 50]);
    expect(chunks.flat()).toEqual(ids);
    expect(chunkIds([])).toEqual([]);
  });
});

describe('summarising a selection', () => {
  it('counts retained ids that are no longer visible as orphaned', () => {
    const summary = summarizeSelection({ mode: 'explicit', ids: ['a', 'b', 'gone'] }, ['a', 'b'], 9);
    expect(summary.selected).toBe(3);
    expect(summary.visible).toBe(2);
    expect(summary.orphaned).toBe(1);
  });

  it('reports matching rows the server has not loaded instead of implying them', () => {
    const summary = summarizeSelection({ mode: 'allMatching', ids: [] }, ['a', 'b'], 9);
    expect(summary.selected).toBe(2);
    expect(summary.notLoaded).toBe(7);
  });

  it('M2: measures notLoaded against the total the caller passes, so a refined view can pass its own', () => {
    // A triage refinement can only reach the loaded window; the unrefined server total would
    // claim rows the view can never select.
    const summary = summarizeSelection({ mode: 'allMatching', ids: [] }, ['a', 'b'], 2);
    expect(summary.notLoaded).toBe(0);
  });
});

describe('per-action readiness', () => {
  const active = job('a', 'ACTIVE', ['STOP'], { RETRY: 'TERMINAL', REQUEUE: 'TERMINAL', REMOVE: 'TERMINAL' });
  const failed = job('f', 'FAILED', ['RETRY', 'REQUEUE', 'REMOVE'], { STOP: 'STATE_NOT_STOPPABLE' });

  it('counts what the endpoint would accept and names why the rest is skipped', () => {
    const result = readiness('STOP', [active, failed], [], writable);
    expect(result.eligible.map((item) => item.id)).toEqual(['a']);
    expect(result.skipped).toHaveLength(1);
    expect(result.firstReason).toBe('STATE_NOT_STOPPABLE');
    expect(actionMessage(result)).toBe('1 actionable · 1 will be skipped: The job state does not allow this action');
  });

  it('keeps an orphaned id in the skipped list with no per-job verdict', () => {
    const result = readiness('RETRY', [failed], ['gone'], writable);
    expect(result.eligible).toHaveLength(1);
    expect(result.skipped).toEqual([{ jobId: 'gone', visible: false }]);
    expect(actionMessage(result)).toContain('1 no longer visible');
  });

  it('separates the request-level gate from the per-job matrix', () => {
    expect(readiness('STOP', [active], [], readOnly).requestBlocked).toBe(true);
    expect(capabilityFor('STOP', readOnly)).toBe(false);
    expect(capabilityFor('REQUEUE', writable)).toBe(true);
  });

  it('says so when nothing is selected', () => {
    expect(announceSelection(summarizeSelection(EMPTY_SELECTION, [], 0))).toBe('Selection cleared');
  });
});
