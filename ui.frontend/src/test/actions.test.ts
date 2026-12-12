import { describe, expect, it } from 'vitest';
import type { Capabilities, Job } from '../api/types';
import { canAct, reasonFor } from '../lib/actions';

const caps = (over: Partial<Capabilities> = {}): Capabilities => {
  const base: Capabilities = {
    role: 'admin',
    canView: true,
    canStop: true,
    canRetry: true,
    canRemove: true,
    canRequeue: true,
    canViewAudit: true,
    canPurgeAudit: true,
    readOnlyMode: false,
    writable: true,
    ...over,
  };
  // `writable` is the effective mode; unless a case overrides it, it follows read-only mode.
  return { ...base, writable: over.writable ?? !base.readOnlyMode };
};

const job = (over: Partial<Job> = {}): Job =>
  ({
    id: 'job-1',
    topic: 'com/mandg/import',
    topicLabel: 'Import',
    state: 'ACTIVE',
    slingState: 'ACTIVE',
    progressStep: 0,
    progressSteps: 0,
    retryCount: 0,
    numberOfRetries: 3,
    terminal: false,
    stoppable: true,
    retryable: false,
    removable: false,
    requeueable: false,
    phases: [],
    allowedActions: ['STOP'],
    blockedReasons: { RETRY: 'STATE_NOT_STOPPABLE', REQUEUE: 'TERMINAL', REMOVE: 'TERMINAL' },
    ...over,
  }) as Job;

describe('action policy rendering', () => {
  it('renders only what the server allowed', () => {
    const active = job();
    expect(canAct(active, 'STOP', caps())).toBe(true);
    expect(canAct(active, 'RETRY', caps())).toBe(false);
    expect(canAct(active, 'REMOVE', caps())).toBe(false);
  });

  it('keeps the capability check as a second gate', () => {
    const finished = job({
      state: 'STOPPED',
      terminal: true,
      removable: true,
      requeueable: true,
      stoppable: false,
      allowedActions: ['RETRY', 'REQUEUE', 'REMOVE'],
    });
    expect(canAct(finished, 'REMOVE', caps())).toBe(true);
    // Read-only mode: the matrix alone would not stop a viewer-side render.
    expect(canAct(finished, 'REMOVE', caps({ readOnlyMode: true, writable: false, canRemove: false }))).toBe(false);
    expect(reasonFor(finished, 'REMOVE', caps({ readOnlyMode: true, writable: false, canRemove: false }))).toBe('READ_ONLY');
    expect(reasonFor(finished, 'RETRY', caps({ canRetry: false }))).toBe('ROLE_TOO_LOW');
  });

  it('falls back to the legacy booleans only when allowedActions is absent', () => {
    const legacy = job({ allowedActions: undefined, blockedReasons: undefined });
    expect(canAct(legacy, 'STOP', caps())).toBe(true);
    expect(canAct(legacy, 'RETRY', caps())).toBe(false);
  });
});
